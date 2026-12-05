package net.coolhome.companion;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Minimal MQTT3.1.1 JSON subscription over the OEM's authenticated TLS WebSocket v2. Implements
 * CONNECT/SUBSCRIBE/PING/PUBLISH(read attributes only)/PUBACK/DISCONNECT. No writes, firmware
 * operations or wildcard subscriptions. Callback thread is owned by this client.
 */
public final class QuecMqttStream implements Closeable {
  private static final String ENDPOINT = "wss://iot-mqtt.elboni.net:8443/ws/v2";
  private static final int MAX_PACKET = 1024 * 1024;
  private static final int MAX_TOKEN_REJECTIONS = 1; // Official app: REFRESH_TOKEN_MAX = 1
  private final String uid, pk, dk, deviceTopic;
  private TokenSource tokens;
  private int tokenRejections;
  private final QuecEventStream.Listener listener;
  private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
  private final OkHttpClient http =
      new OkHttpClient.Builder()
          .connectTimeout(15, TimeUnit.SECONDS)
          .readTimeout(0, TimeUnit.MILLISECONDS)
          .followRedirects(false)
          .followSslRedirects(false)
          .build();
  private volatile WebSocket socket;
  private volatile boolean closed, authenticated, subscribed;
  /** Set only when there is no session token at all: retrying can't help, signing in can. */
  private volatile boolean terminal;
  private boolean started;
  private long generation;
  private int failures;
  private ScheduledFuture<?> deadline, retry, ping;
  private byte[] pending = new byte[0];
  private boolean awaitingPong;
  private volatile String sentToken;

  public QuecMqttStream(
      String token, String uid, String pk, String dk, QuecEventStream.Listener listener) {
    this(valid(token, 16384) ? TokenSource.fixed(token) : null, uid, pk, dk, listener);
  }

  public QuecMqttStream(
      TokenSource tokens, String uid, String pk, String dk, QuecEventStream.Listener listener) {
    if (tokens == null
        || !valid(uid, 256)
        || !valid(pk, 128)
        || !valid(dk, 128)
        || listener == null)
      throw new IllegalArgumentException("Valid session, account and device identifiers required");
    if (pk.indexOf('/') >= 0
        || dk.indexOf('/') >= 0
        || pk.indexOf('#') >= 0
        || dk.indexOf('#') >= 0
        || pk.indexOf('+') >= 0
        || dk.indexOf('+') >= 0)
      throw new IllegalArgumentException("Invalid MQTT device identifier");
    this.tokens = tokens;
    this.uid = uid;
    this.pk = pk;
    this.dk = dk;
    this.listener = listener;
    deviceTopic = "qd" + pk + dk;
  }

  private static boolean valid(String value, int max) {
    return value != null
        && !value.isEmpty()
        && value.length() <= max
        && value.indexOf('\n') < 0
        && value.indexOf('\r') < 0
        && value.indexOf('\0') < 0;
  }

  /** Logged in and subscribed to the AC's topic. */
  public boolean isConnected() {
    return !closed && authenticated && subscribed;
  }

  /** True when the stream has stopped for good (no session); the owner should rebuild it. */
  public boolean isTerminal() {
    return terminal;
  }

  /**
   * Skips any backoff wait and reconnects now (foreground, network change, user refresh). Does
   * nothing while the stream is connected.
   */
  public void reconnectNow() {
    queue(
        () -> {
          synchronized (this) {
            if (closed || terminal || (authenticated && subscribed)) return;
            ++generation;
            cancel(retry);
            cancel(deadline);
            cancel(ping);
            if (socket != null) {
              socket.cancel();
              socket = null;
            }
            failures = 0;
            connect();
          }
        });
  }

  public synchronized void start() {
    if (started || closed) return;
    started = true;
    queue(this::connect);
  }

  private void queue(Runnable r) {
    if (closed) return;
    try {
      worker.execute(
          () -> {
            if (!closed) r.run();
          });
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
    }
  }

  private boolean current(long g) {
    return !closed && g == generation;
  }

  private synchronized void connect() {
    if (closed) return;
    final long g = ++generation;
    authenticated = false;
    subscribed = false;
    awaitingPong = false;
    pending = new byte[0];
    deadline =
        worker.schedule(
            () -> fail(g, "Cloud MQTT connection timed out", true), 20, TimeUnit.SECONDS);
    socket =
        http.newWebSocket(
            new Request.Builder().url(ENDPOINT).header("Sec-WebSocket-Protocol", "mqtt").build(),
            new WebSocketListener() {
              @Override
              public void onOpen(WebSocket ws, Response response) {
                queue(
                    () -> {
                      if (!current(g)) {
                        ws.cancel();
                        return;
                      }
                      String token;
                      try {
                        TokenSource source = tokens;
                        token = source == null ? null : source.current();
                        if (!valid(token, 16384)) {
                          terminal = true;
                          fail(g, "Session expired. Sign in again.", false);
                          return;
                        }
                      } catch (IOException e) {
                        fail(g, "Cloud MQTT session unavailable", true);
                        return;
                      }
                      sentToken = token;
                      try {
                        if (!ws.send(
                            ByteString.of(
                                connectPacket(
                                    "qu_" + uid + "_" + System.currentTimeMillis() + java.util.concurrent.ThreadLocalRandom.current().nextInt(1000), token))))
                          fail(g, "Cloud MQTT login could not be sent", true);
                      } catch (IOException e) {
                        fail(g, "Cloud MQTT login could not be encoded", true);
                      }
                    });
              }

              @Override
              public void onMessage(WebSocket ws, ByteString bytes) {
                if (bytes.size() > MAX_PACKET) {
                  queue(() -> fail(g, "Cloud MQTT message exceeds limit", true));
                  return;
                }
                byte[] copy = bytes.toByteArray();
                queue(() -> receive(g, copy));
              }

              @Override
              public void onMessage(WebSocket ws, String text) {
                queue(() -> fail(g, "Unexpected text on MQTT channel", true));
              }

              @Override
              public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(code, null);
              }

              @Override
              public void onClosed(WebSocket ws, int code, String reason) {
                queue(() -> fail(g, "Cloud MQTT connection closed", true));
              }

              @Override
              public void onFailure(WebSocket ws, Throwable error, Response response) {
                queue(() -> fail(g, "Cloud MQTT connection unavailable", true));
              }
            });
  }

  private void receive(long g, byte[] bytes) {
    if (!current(g)) return;
    if (pending.length + bytes.length > MAX_PACKET + 5) {
      fail(g, "Cloud MQTT message exceeds limit", true);
      return;
    }
    byte[] joined = Arrays.copyOf(pending, pending.length + bytes.length);
    System.arraycopy(bytes, 0, joined, pending.length, bytes.length);
    int offset = 0;
    while (offset < joined.length) {
      int remaining = 0, multiplier = 1, cursor = offset + 1, count = 0;
      boolean complete = false;
      while (cursor < joined.length) {
        int b = joined[cursor++] & 255;
        remaining += (b & 127) * multiplier;
        count++;
        if ((b & 128) == 0) {
          complete = true;
          break;
        }
        if (count == 4) {
          fail(g, "Malformed MQTT packet length", true);
          return;
        }
        multiplier *= 128;
      }
      if (!complete) break;
      if (remaining > MAX_PACKET) {
        fail(g, "Cloud MQTT packet exceeds limit", true);
        return;
      }
      if (joined.length - cursor < remaining) break;
      process(g, joined[offset] & 255, Arrays.copyOfRange(joined, cursor, cursor + remaining));
      if (!current(g)) return;
      offset = cursor + remaining;
    }
    pending = Arrays.copyOfRange(joined, offset, joined.length);
  }

  private void process(long g, int header, byte[] body) {
    int type = header >>> 4;
    try {
      if (type == 2) {
        if (header != 0x20 || body.length != 2) {
          fail(g, "Malformed MQTT login response", true);
          return;
        }
        int code = body[1] & 255;
        if (code == 5) {
          tokenRejected(g);
          return;
        }
        if (code != 0) {
          fail(g, "Cloud MQTT login rejected (code " + code + ")", true);
          return;
        }
        if (authenticated) return;
        authenticated = true;
        tokenRejections = 0;
        cloud(true);
        cancel(deadline);
        if (!send(subscribePacket(deviceTopic))) {
          fail(g, "Device MQTT subscription could not be sent", true);
          return;
        }
        deadline =
            worker.schedule(
                () -> fail(g, "Device MQTT subscription timed out", true), 15, TimeUnit.SECONDS);
        ping =
            worker.scheduleAtFixedRate(
                () -> {
                  if (!current(g) || !authenticated) return;
                  if (awaitingPong) {
                    fail(g, "Cloud MQTT heartbeat timed out", true);
                    return;
                  }
                  awaitingPong = true;
                  if (!send(new byte[] {(byte) 0xc0, 0}))
                    fail(g, "Cloud MQTT heartbeat unavailable", true);
                },
                20,
                20,
                TimeUnit.SECONDS);
      } else if (type == 9) {
        if (body.length < 3 || u16(body, 0) != 1) {
          fail(g, "Invalid MQTT subscription response", true);
          return;
        }
        for (int i = 2; i < body.length; i++)
          if ((body[i] & 255) > 2) {
            fail(g, "Device MQTT subscription rejected", true);
            return;
          }
        if (body.length != 9) {
          fail(g, "Incomplete MQTT subscription response", true);
          return;
        }
        subscribed = true;
        // Backoff resets only once the stream is fully usable (login and subscription).
        failures = 0;
        cancel(deadline);
        JSONObject d = new JSONObject().put("productKey", pk).put("deviceKey", dk).put("code", 1);
        message(new JSONObject().put("cmd", "subscribe_resp").put("data", new JSONArray().put(d)));
      } else if (type == 13) {
        if (body.length != 0) {
          fail(g, "Invalid MQTT heartbeat response", true);
          return;
        }
        awaitingPong = false;
      } else if (type == 3) {
        if (!authenticated || body.length < 2) return;
        int length = u16(body, 0);
        int cursor = 2 + length;
        if (length == 0 || cursor > body.length) {
          fail(g, "Malformed MQTT event topic", true);
          return;
        }
        String topic = new String(body, 2, length, StandardCharsets.UTF_8);
        int qos = (header >>> 1) & 3;
        int packetId = 0;
        if (qos == 1) {
          if (cursor + 2 > body.length) {
            fail(g, "Malformed MQTT event ID", true);
            return;
          }
          packetId = u16(body, cursor);
          cursor += 2;
        } else if (qos != 0) {
          fail(g, "Unsupported MQTT event QoS", true);
          return;
        }
        if (!isSubscribedTopic(topic)) return;
        String json = new String(body, cursor, body.length - cursor, StandardCharsets.UTF_8);
        JSONObject data = new JSONObject(json);
        // Topic authorization is not enough: do not route a mismatching payload to this AC.
        if (data.has("productKey") && !pk.equals(data.optString("productKey"))) return;
        if (data.has("deviceKey") && !dk.equals(data.optString("deviceKey"))) return;
        if (qos == 1) send(new byte[] {0x40, 2, (byte) (packetId >>> 8), (byte) packetId});
        message(
            new JSONObject()
                .put("cmd", "message")
                .put("data", data)
                .put("mqttTopic", topic)
                .put("_topic", topic)
                .put("_mqttRetained", (header & 1) != 0)
                .put("_mqttDup", (header & 8) != 0)
                .put("_mqttQos", qos));
      } else if (type == 14) {
        fail(g, "Cloud MQTT disconnected the session", true);
      }
    } catch (Exception e) {
      error("Malformed MQTT event ignored");
    }
  }

  private boolean isSubscribedTopic(String topic) {
    for (String suffix : new String[] {"ack_", "bid_", "loc_", "onl_", "ota_", "bus_", "inf_"})
      if (topic.equals("q/2/d/" + deviceTopic + "/" + suffix)) return true;
    return false;
  }

  public boolean requestRead(String[] codes, long msgId) {
    if (codes == null
        || codes.length == 0
        || codes.length > 128
        || msgId <= 0
        || msgId > 9007199254740991L)
      throw new IllegalArgumentException("Valid property codes and read ID required");
    final String[] copy = codes.clone();
    for (String code : copy)
      if (code == null || !code.matches("[A-Za-z0-9_]{1,128}"))
        throw new IllegalArgumentException("Invalid property code");
    if (closed || !authenticated || !subscribed) return false;
    queue(
        () -> {
          if (!authenticated || !subscribed) return;
          try {
            JSONArray names = new JSONArray();
            for (String code : copy) names.put(code);
            JSONObject read =
                new JSONObject()
                    .put("productKey", pk)
                    .put("deviceKey", dk)
                    .put("type", "READ-ATTR")
                    .put("kv", names.toString())
                    .put("msgId", msgId)
                    .put("cacheTime", 0)
                    .put("isCache", false)
                    .put("isCover", false);
            if (!send(publishPacket("q/1/d/" + deviceTopic + "/bus_", read.toString())))
              error("Device state read could not be sent");
          } catch (Exception ex) {
            error("Device state read could not be prepared");
          }
        });
    return true;
  }

  private boolean send(byte[] packet) {
    WebSocket ws = socket;
    return !closed && ws != null && ws.send(ByteString.of(packet));
  }

  /**
   * CONNACK 5 (not authorized). Like the official app: make one ordinary HTTP call so an expired
   * token gets renewed, then reconnect once with the current token.
   */
  private void tokenRejected(long g) {
    if (!current(g)) return;
    final String rejected = sentToken;
    if (++tokenRejections > MAX_TOKEN_REJECTIONS) {
      fail(g, "Cloud MQTT login rejected (code 5) · retrying", true);
      return;
    }
    fail(g, "Cloud MQTT session expired · renewing", false);
    final int attempt = tokenRejections;
    try {
      retry =
          worker.schedule(
              () -> {
                if (closed) return;
                TokenSource source = tokens;
                try {
                  if (source != null) source.revalidate(rejected);
                } catch (IOException ignored) {
                  /* The reconnect reports whatever is still wrong. */
                }
                connect();
              },
              attempt * 3000L,
              TimeUnit.MILLISECONDS);
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
    }
  }

  private void fail(long g, String reason, boolean reconnect) {
    if (!current(g)) return;
    ++generation;
    authenticated = false;
    subscribed = false;
    cancel(deadline);
    cancel(ping);
    if (socket != null) {
      socket.cancel();
      socket = null;
    }
    cloud(false);
    error(reason);
    if (reconnect && !closed) {
      failures = Math.min(failures + 1, 6);
      long delay = Math.min(30000L, 1000L << (failures - 1));
      try {
        retry =
            worker.schedule(
                this::connect,
                delay + java.util.concurrent.ThreadLocalRandom.current().nextLong(251),
                TimeUnit.MILLISECONDS);
      } catch (java.util.concurrent.RejectedExecutionException ignored) {
      }
    }
  }

  private static void cancel(ScheduledFuture<?> f) {
    if (f != null) f.cancel(false);
  }

  private void cloud(boolean c) {
    if (!closed)
      try {
        listener.onCloud(c);
      } catch (RuntimeException ignored) {
      }
  }

  private void error(String e) {
    if (!closed)
      try {
        listener.onError(e);
      } catch (RuntimeException ignored) {
      }
  }

  private void message(JSONObject m) {
    if (!closed)
      try {
        listener.onMessage(m);
      } catch (RuntimeException ignored) {
      }
  }

  @Override
  public synchronized void close() {
    if (closed) return;
    if (socket != null && authenticated) send(new byte[] {(byte) 0xe0, 0});
    closed = true;
    tokens = null;
    sentToken = null;
    cancel(deadline);
    cancel(retry);
    cancel(ping);
    if (socket != null) socket.cancel();
    worker.shutdownNow();
    http.dispatcher().cancelAll();
    http.connectionPool().evictAll();
    http.dispatcher().executorService().shutdown();
  }

  static byte[] connectPacket(String clientId, String token) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    text(b, "MQTT");
    b.write(4);
    b.write(0x42);
    number(b, 40);
    text(b, clientId);
    text(b, token);
    return frame(0x10, b.toByteArray());
  }

  static byte[] subscribePacket(String device) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    number(b, 1);
    for (String suffix : new String[] {"ack_", "bid_", "loc_", "onl_", "ota_", "bus_", "inf_"}) {
      text(b, "q/2/d/" + device + "/" + suffix);
      b.write(0);
    }
    return frame(0x82, b.toByteArray());
  }

  static byte[] publishPacket(String topic, String json) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    text(b, topic);
    b.write(json.getBytes(StandardCharsets.UTF_8));
    return frame(0x30, b.toByteArray());
  }

  private static byte[] frame(int header, byte[] body) throws IOException {
    if (body.length > MAX_PACKET) throw new IOException("MQTT packet exceeds limit");
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    b.write(header);
    int n = body.length;
    do {
      int digit = n % 128;
      n /= 128;
      if (n > 0) digit |= 128;
      b.write(digit);
    } while (n > 0);
    b.write(body);
    return b.toByteArray();
  }

  private static void text(ByteArrayOutputStream b, String s) throws IOException {
    byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > 65535) throw new IOException("MQTT string too long");
    number(b, bytes.length);
    b.write(bytes);
  }

  private static void number(ByteArrayOutputStream b, int n) {
    b.write((n >>> 8) & 255);
    b.write(n & 255);
  }

  private static int u16(byte[] b, int p) {
    return ((b[p] & 255) << 8) | (b[p + 1] & 255);
  }
}
