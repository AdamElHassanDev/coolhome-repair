package net.coolhome.companion;

import android.test.AndroidTestCase;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Synthetic MQTT packets only. Never opens a socket or contacts the vendor. */
@SuppressWarnings("deprecation")
public final class QuecMqttStreamTest extends AndroidTestCase {
  static final class Events implements QuecEventStream.Listener {
    List<Boolean> cloud = new ArrayList<>();
    List<JSONObject> messages = new ArrayList<>();
    List<String> errors = new ArrayList<>();

    public void onCloud(boolean c) {
      cloud.add(c);
    }

    public void onMessage(JSONObject m) {
      messages.add(m);
    }

    public void onError(String e) {
      errors.add(e);
    }
  }

  static final class FakeSocket implements okhttp3.WebSocket {
    List<byte[]> sent = new ArrayList<>();
    boolean cancelled;

    public okhttp3.Request request() {
      return new okhttp3.Request.Builder().url("https://example.invalid").build();
    }

    public long queueSize() {
      return 0;
    }

    public boolean send(String s) {
      throw new AssertionError("MQTT must use binary frames");
    }

    public boolean send(okio.ByteString s) {
      sent.add(s.toByteArray());
      return true;
    }

    public boolean close(int c, String r) {
      return true;
    }

    public void cancel() {
      cancelled = true;
    }
  }

  private QuecMqttStream client(Events e, FakeSocket ws) throws Exception {
    QuecMqttStream c = new QuecMqttStream("synthetic", "u", "product", "device", e);
    Field f = QuecMqttStream.class.getDeclaredField("socket");
    f.setAccessible(true);
    f.set(c, ws);
    return c;
  }

  private void receive(QuecMqttStream c, long generation, byte... bytes) throws Exception {
    Method m = QuecMqttStream.class.getDeclaredMethod("receive", long.class, byte[].class);
    m.setAccessible(true);
    m.invoke(c, generation, bytes);
  }

  private void subscribe(QuecMqttStream c) throws Exception {
    receive(c, 0, (byte) 0x20, (byte) 2, (byte) 0, (byte) 0);
    receive(
        c,
        0,
        (byte) 0x90,
        (byte) 9,
        (byte) 0,
        (byte) 1,
        (byte) 0,
        (byte) 0,
        (byte) 0,
        (byte) 0,
        (byte) 0,
        (byte) 0,
        (byte) 0);
  }

  public void testConnectWireFormatMatchesObservedPahoFlags() throws Exception {
    byte[] p = QuecMqttStream.connectPacket("qu_u_1", "token");
    assertEquals(0x10, p[0] & 255);
    assertEquals(p.length - 2, p[1] & 255);
    assertEquals("MQTT", new String(p, 4, 4, java.nio.charset.StandardCharsets.UTF_8));
    assertEquals(4, p[8]);
    assertEquals(0x42, p[9] & 255);
    assertEquals(40, p[11]);
    assertFalse(new String(p, java.nio.charset.StandardCharsets.UTF_8).contains("Bearer"));
  }

  public void testFragmentedConnackDoesNotClaimCloudUntilAccepted() throws Exception {
    Events e = new Events();
    FakeSocket ws = new FakeSocket();
    try (QuecMqttStream c = client(e, ws)) {
      receive(c, 0, (byte) 0x20);
      assertTrue(e.cloud.isEmpty());
      assertTrue(ws.sent.isEmpty());
      receive(c, 0, (byte) 2, (byte) 0, (byte) 0);
      assertEquals(Boolean.TRUE, e.cloud.get(0));
      assertEquals(0x82, ws.sent.get(0)[0] & 255);
    }
  }

  public void testRejectedLoginDoesNotSubscribeOrPublish() throws Exception {
    Events e = new Events();
    FakeSocket ws = new FakeSocket();
    try (QuecMqttStream c = client(e, ws)) {
      receive(c, 0, (byte) 0x20, (byte) 2, (byte) 0, (byte) 5);
      assertEquals(Boolean.FALSE, e.cloud.get(0));
      assertTrue(ws.sent.isEmpty());
      assertTrue(ws.cancelled);
    }
  }

  public void testRetainedMessagePreservesDeviceTimeAndRetainedFlag() throws Exception {
    Events e = new Events();
    FakeSocket ws = new FakeSocket();
    try (QuecMqttStream c = client(e, ws)) {
      subscribe(c);
      e.messages.clear();
      byte[] event =
          QuecMqttStream.publishPacket(
              "q/2/d/qdproductdevice/bus_",
              "{\"type\":\"MATTR\",\"subtype\":\"REPORT\",\"createdAt\":1234,\"data\":{\"kv\":[{\"id\":3,\"value\":22}]}}");
      event[0] = 0x31;
      receive(c, 0, event);
      assertEquals(1, e.messages.size());
      JSONObject wrapped = e.messages.get(0);
      assertTrue(wrapped.getBoolean("_mqttRetained"));
      assertEquals(1234, wrapped.getJSONObject("data").getLong("createdAt"));
      assertEquals("MATTR", wrapped.getJSONObject("data").getString("type"));
      assertEquals(1, ws.sent.size()); // subscription only, no setting write
    }
  }

  public void testWrongDeviceAndStaleConnectionEventsAreIgnored() throws Exception {
    Events e = new Events();
    FakeSocket ws = new FakeSocket();
    try (QuecMqttStream c = client(e, ws)) {
      subscribe(c);
      e.messages.clear();
      receive(
          c,
          0,
          QuecMqttStream.publishPacket(
              "q/2/d/qdproductdevice/bus_", "{\"productKey\":\"other\",\"type\":\"MATTR\"}"));
      receive(
          c,
          99,
          QuecMqttStream.publishPacket("q/2/d/qdproductdevice/bus_", "{\"type\":\"MATTR\"}"));
      assertTrue(e.messages.isEmpty());
    }
  }

  public void testClosedStreamAndUnsubscribedStreamCannotRequestReads() throws Exception {
    Events e = new Events();
    FakeSocket ws = new FakeSocket();
    QuecMqttStream c = client(e, ws);
    assertFalse(c.requestRead(new String[] {"room_temp"}, 123));
    c.close();
    c.close();
    assertFalse(c.requestRead(new String[] {"room_temp"}, 124));
    assertTrue(ws.sent.isEmpty());
  }
}
