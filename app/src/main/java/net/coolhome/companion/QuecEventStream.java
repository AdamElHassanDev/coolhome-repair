package net.coolhome.companion;

import java.io.Closeable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Read-only authenticated vendor event subscription. Does not send AC settings. Callbacks run on
 * one owned worker thread; callers dispatch UI work to Android's main thread. A cloud callback
 * describes authentication of the socket, never the physical AC's connectivity.
 */
public final class QuecEventStream implements Closeable {
  public interface Listener {
    void onCloud(boolean connected);

    /** Original JSON envelope, retaining vendor timestamps and acknowledgement types. */
    void onMessage(JSONObject message);

    void onError(String message);
  }

  private static final String URL = "wss://iot-mqtt.elboni.net/ws/v1";
  private static final int MAX_TEXT = 1024 * 1024;
  private final String pk, dk;
  private String token;
  private final Listener listener;
  private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
  private final OkHttpClient client =
      new OkHttpClient.Builder()
          .connectTimeout(15, TimeUnit.SECONDS)
          .readTimeout(0, TimeUnit.MILLISECONDS)
          .pingInterval(30, TimeUnit.SECONDS)
          .followRedirects(false)
          .followSslRedirects(false)
          .build();
  private volatile boolean closed;
  private boolean started;
  private volatile boolean authenticated, subscribed;
  private long generation;
  private int failures;
  private volatile WebSocket socket;
  private ScheduledFuture<?> deadline, retry;

  public QuecEventStream(String token, String pk, String dk, Listener listener) {
    if (token == null
        || token.isEmpty()
        || token.length() > 16384
        || token.indexOf('\n') >= 0
        || token.indexOf('\r') >= 0)
      throw new IllegalArgumentException("Valid account session required");
    if (!validId(pk) || !validId(dk) || listener == null)
      throw new IllegalArgumentException("Valid device and listener required");
    this.token = token;
    this.pk = pk;
    this.dk = dk;
    this.listener = listener;
  }

  private static boolean validId(String value) {
    return value != null
        && !value.isEmpty()
        && value.length() <= 256
        && value.indexOf('\n') < 0
        && value.indexOf('\r') < 0;
  }

  public synchronized void start() {
    if (closed || started) return;
    started = true;
    queue(this::connect);
  }

  private void queue(Runnable action) {
    if (closed) return;
    try {
      worker.execute(
          () -> {
            if (!closed) action.run();
          });
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
    }
  }

  private boolean current(long attempt) {
    return !closed && generation == attempt;
  }

  private synchronized void connect() {
    if (closed) return;
    final long attempt = ++generation;
    authenticated = false;
    subscribed = false;
    deadline =
        worker.schedule(
            () -> failed(attempt, "Cloud event connection timed out", true), 20, TimeUnit.SECONDS);
    socket =
        client.newWebSocket(
            new Request.Builder().url(URL).build(),
            new WebSocketListener() {
              @Override
              public void onOpen(WebSocket ws, Response response) {
                queue(
                    () -> {
                      if (!current(attempt)) {
                        ws.cancel();
                        return;
                      }
                      try {
                        JSONObject data = new JSONObject().put("token", token);
                        if (!ws.send(
                            new JSONObject().put("cmd", "login").put("data", data).toString()))
                          failed(attempt, "Cloud event login could not be sent", true);
                      } catch (Exception ex) {
                        failed(attempt, "Cloud event login could not be prepared", false);
                      }
                    });
              }

              @Override
              public void onMessage(WebSocket ws, String text) {
                if (text.length() > MAX_TEXT) {
                  queue(() -> failed(attempt, "Cloud event exceeded the size limit", true));
                  return;
                }
                queue(() -> received(attempt, text));
              }

              @Override
              public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(code, null);
              }

              @Override
              public void onClosed(WebSocket ws, int code, String reason) {
                queue(() -> failed(attempt, "Cloud event connection closed", true));
              }

              @Override
              public void onFailure(WebSocket ws, Throwable error, Response response) {
                queue(() -> failed(attempt, "Cloud event connection unavailable", true));
              }
            });
  }

  private void received(long attempt, String text) {
    if (!current(attempt)) return;
    try {
      JSONObject event = new JSONObject(text);
      String cmd = event.optString("cmd", "");
      if ("login_resp".equals(cmd)) {
        JSONObject data = object(event.opt("data"));
        int code = data == null ? -1 : data.optInt("code", -1);
        if (code != 1) {
          failed(attempt, "Cloud event authentication rejected (code " + code + ")", false);
          return;
        }
        if (authenticated) return;
        authenticated = true;
        failures = 0;
        if (deadline != null) deadline.cancel(false);
        cloud(true);
        JSONArray kinds = new JSONArray();
        for (String kind :
            new String[] {
              "ONLINE",
              "STATUS",
              "MATTR-REPORT",
              "MATTR-READRESP",
              "MEVENT-INFO",
              "MEVENT-WARN",
              "MEVENT-ERROR",
              "MSERV-OUTPUT"
            }) kinds.put(kind);
        JSONObject device =
            new JSONObject().put("productKey", pk).put("deviceKey", dk).put("messageType", kinds);
        if (!socket.send(
            new JSONObject()
                .put("cmd", "subscribe")
                .put("data", new JSONArray().put(device))
                .toString())) {
          failed(attempt, "Device event subscription could not be sent", true);
          return;
        }
        deadline =
            worker.schedule(
                () -> failed(attempt, "Device event subscription timed out", true),
                15,
                TimeUnit.SECONDS);
      } else if ("subscribe_resp".equals(cmd)) {
        Object data = event.opt("data");
        if (data instanceof String) data = new JSONArray((String) data);
        if (!(data instanceof JSONArray)) {
          failed(attempt, "Invalid device event subscription response", false);
          return;
        }
        JSONArray results = (JSONArray) data;
        boolean found = false;
        for (int i = 0; i < results.length(); i++) {
          JSONObject d = results.optJSONObject(i);
          if (d == null) continue;
          if (pk.equals(d.optString("productKey")) && dk.equals(d.optString("deviceKey"))) {
            int code = d.optInt("code", -1);
            if (code != 1) {
              failed(attempt, "Device event subscription rejected (code " + code + ")", false);
              return;
            }
            found = true;
          }
        }
        if (!found) {
          failed(attempt, "Device event subscription did not identify this AC", false);
          return;
        }
        subscribed = true;
        if (deadline != null) deadline.cancel(false);
        message(event);
      } else if ("error".equals(cmd)) {
        JSONObject data = object(event.opt("data"));
        int code = data == null ? -1 : data.optInt("code", -1);
        failed(
            attempt,
            "Cloud event error (code " + code + ")",
            code != 4008 && code != 4010 && code != 4011);
      } else if (authenticated) {
        message(event);
      }
    } catch (Exception ex) {
      error("Malformed cloud event ignored");
    }
  }

  /**
   * Requests actual device feedback without changing any property. True means locally queued only.
   * Codes must come from the authenticated model schema. Wait for MATTR/READRESP, not send_ack.
   */
  public boolean requestRead(String[] codes, long msgId) {
    if (codes == null
        || codes.length == 0
        || codes.length > 128
        || msgId <= 0
        || msgId > 9007199254740991L)
      throw new IllegalArgumentException("Valid read codes and message ID required");
    final String[] copy = codes.clone();
    for (String code : copy)
      if (code == null || !code.matches("[A-Za-z0-9_]{1,128}"))
        throw new IllegalArgumentException("Invalid property read code");
    if (closed || !authenticated || !subscribed || socket == null) return false;
    queue(
        () -> {
          if (!authenticated || !subscribed || socket == null) return;
          try {
            JSONArray names = new JSONArray();
            for (String code : copy) names.put(code);
            JSONObject data =
                new JSONObject()
                    .put("productKey", pk)
                    .put("deviceKey", dk)
                    .put("type", "READ-ATTR")
                    .put("kv", names.toString())
                    .put("msgId", msgId)
                    .put("cacheTime", 0);
            if (!socket.send(new JSONObject().put("cmd", "send").put("data", data).toString()))
              error("Device state read could not be sent");
          } catch (Exception ex) {
            error("Device state read could not be prepared");
          }
        });
    return true;
  }

  private static JSONObject object(Object value) throws Exception {
    return value instanceof JSONObject
        ? (JSONObject) value
        : value instanceof String ? new JSONObject((String) value) : null;
  }

  private void failed(long attempt, String reason, boolean reconnect) {
    if (!current(attempt)) return;
    ++generation;
    if (deadline != null) deadline.cancel(false);
    if (socket != null) {
      socket.cancel();
      socket = null;
    }
    authenticated = false;
    subscribed = false;
    cloud(false);
    error(reason);
    if (reconnect && !closed) {
      failures = Math.min(failures + 1, 6);
      long delay = Math.min(30000L, 1000L << (failures - 1));
      retry =
          worker.schedule(
              this::connect,
              delay + java.util.concurrent.ThreadLocalRandom.current().nextLong(251),
              TimeUnit.MILLISECONDS);
    }
  }

  private void cloud(boolean connected) {
    if (!closed)
      try {
        listener.onCloud(connected);
      } catch (RuntimeException ignored) {
      }
  }

  private void error(String message) {
    if (!closed)
      try {
        listener.onError(message);
      } catch (RuntimeException ignored) {
      }
  }

  private void message(JSONObject message) {
    if (!closed)
      try {
        listener.onMessage(message);
      } catch (RuntimeException ignored) {
      }
  }

  @Override
  public synchronized void close() {
    if (closed) return;
    closed = true;
    token = null;
    if (deadline != null) deadline.cancel(false);
    if (retry != null) retry.cancel(false);
    if (socket != null) socket.cancel();
    worker.shutdownNow();
    client.dispatcher().cancelAll();
    client.connectionPool().evictAll();
    client.dispatcher().executorService().shutdown();
  }
}
