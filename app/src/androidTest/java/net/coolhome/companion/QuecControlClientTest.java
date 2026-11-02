package net.coolhome.companion;

import android.test.AndroidTestCase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/** Synthetic only: no AC commands or vendor network calls. */
@SuppressWarnings("deprecation")
public final class QuecControlClientTest extends AndroidTestCase {
  public void testNativePayloadHasNoOfflineCacheAndNoExtraSettings() throws Exception {
    JSONObject p = QuecControlClient.payload("product", "device", "switch", true);
    assertEquals(2, p.getInt("type"));
    assertEquals(2, p.getInt("isCache"));
    assertFalse(p.has("cacheTime"));
    JSONArray values = new JSONArray(p.getString("data"));
    assertEquals(1, values.length());
    assertEquals(Boolean.TRUE, values.getJSONObject(0).get("switch"));
    assertEquals(1, values.getJSONObject(0).length());
    assertEquals("device", p.getJSONArray("deviceList").getJSONObject(0).getString("deviceKey"));
    JSONObject t = QuecControlClient.payload("product", "device", "temp_set", 23.5);
    assertEquals(23.5, new JSONArray(t.getString("data")).getJSONObject(0).getDouble("temp_set"));
  }

  public void testCompoundEcoGroupUsesOneTypedPayloadAndRejectsUnsafeCollateral() throws Exception {
    java.util.Map<String, Object> group = new java.util.LinkedHashMap<>();
    group.put("eco", true);
    group.put("temp_set", 27.0);
    group.put("fan_speed", 0);
    group.put("strong_wind_switch", false);
    group.put("silent_wind_switch", false);
    group.put("sleep", false);
    JSONObject payload = QuecControlClient.compoundPayload("product", "device", group);
    JSONArray settings = new JSONArray(payload.getString("data"));
    assertEquals(6, settings.length());
    assertEquals(Boolean.TRUE, settings.getJSONObject(0).get("eco"));
    assertEquals(27.0, settings.getJSONObject(1).getDouble("temp_set"));
    assertEquals(0, settings.getJSONObject(2).getInt("fan_speed"));
    assertEquals(2, payload.getInt("isCache"));
    group.put("examination_mode", true);
    try {
      QuecControlClient.compoundPayload("product", "device", group);
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  public void testUnsafeAndMalformedControlsFailBeforeNetwork() throws Exception {
    String[] denied = {
      "cleaning", "sterilize", "examination_mode", "voice_switch", "temp_unit", "gear", "room_temp"
    };
    for (String code : denied) {
      try {
        QuecControlClient.payload("product", "device", code, true);
        fail(code);
      } catch (IllegalArgumentException expected) {
      }
    }
    for (Object value :
        new Object[] {Double.NaN, Double.POSITIVE_INFINITY, 15, 31.5, 88, 22.25, "23"}) {
      try {
        QuecControlClient.payload("product", "device", "temp_set", value);
        fail();
      } catch (IllegalArgumentException expected) {
      }
    }
    try {
      QuecControlClient.payload("product", "device", "switch", "true");
      fail();
    } catch (IllegalArgumentException expected) {
    }
    try {
      QuecControlClient.payload("product", "device", "fan_speed", 2);
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  static class Fake extends javax.net.ssl.HttpsURLConnection {
    String body =
        "{\"code\":200,\"data\":{\"successList\":[{\"data\":{\"productKey\":\"product\",\"deviceKey\":\"device\",\"gatewayProductKey\":\"\",\"gatewayDeviceKey\":\"\"},\"ticket\":\"synthetic-ticket\"}],\"failureList\":[]}}";
    int status = 200;
    boolean disconnected;
    Runnable onRead;
    java.io.ByteArrayOutputStream sent = new java.io.ByteArrayOutputStream();

    Fake(java.net.URL url) {
      super(url);
    }

    @Override
    public java.io.OutputStream getOutputStream() {
      return sent;
    }

    @Override
    public int getResponseCode() {
      return status;
    }

    @Override
    public java.io.InputStream getInputStream() {
      if (onRead != null) onRead.run();
      return new java.io.ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void disconnect() {
      disconnected = true;
    }

    @Override
    public boolean usingProxy() {
      return false;
    }

    @Override
    public void connect() {}

    @Override
    public String getCipherSuite() {
      return "test";
    }

    @Override
    public java.security.cert.Certificate[] getLocalCertificates() {
      return null;
    }

    @Override
    public java.security.cert.Certificate[] getServerCertificates() {
      return null;
    }
  }

  public void testSubmissionReturnsServerAckWithoutCreatingConfirmedState() throws Exception {
    final Fake[] opened = new Fake[1];
    try (QuecControlClient c =
        new QuecControlClient(
            "synthetic-token",
            u -> {
              opened[0] = new Fake(u);
              return opened[0];
            })) {
      JSONObject ack = c.submit("product", "device", "switch", true);
      assertEquals(200, ack.getInt("code"));
      assertEquals("application/json; charset=utf-8", opened[0].getRequestProperty("Content-Type"));
      assertEquals("synthetic-token", opened[0].getRequestProperty("Authorization"));
      assertFalse(opened[0].getInstanceFollowRedirects());
      assertEquals("POST", opened[0].getRequestMethod());
      assertTrue(opened[0].disconnected);
    }
  }

  public void testOuterSuccessWithPerDeviceFailureIsRejected() throws Exception {
    try (QuecControlClient c =
        new QuecControlClient(
            "synthetic",
            u -> {
              Fake f = new Fake(u);
              f.body =
                  "{\"code\":200,\"data\":{\"successList\":[],\"failureList\":[{\"data\":{\"productKey\":\"product\",\"deviceKey\":\"device\"},\"code\":4021}]}}";
              return f;
            })) {
      try {
        c.submit("product", "device", "switch", true);
        fail("Per-device rejection must not be accepted");
      } catch (IOException expected) {
        assertTrue(expected.getMessage().contains("rejected"));
      }
    }
  }

  public void testMalformedMismatchedAndDuplicateAcknowledgementsRemainUnknown() throws Exception {
    String[] bodies = {
      "{\"code\":200,\"data\":{}}",
      "{\"code\":200,\"data\":{\"successList\":[],\"failureList\":[]}}",
      "{\"code\":200,\"data\":{\"successList\":[{\"data\":{\"productKey\":\"product\",\"deviceKey\":\"other\"}}],\"failureList\":[]}}",
      "{\"code\":200,\"data\":{\"successList\":[{\"data\":{\"productKey\":\"product\",\"deviceKey\":\"device\"}},{\"data\":{\"productKey\":\"product\",\"deviceKey\":\"device\"}}],\"failureList\":[]}}"
    };
    for (String body : bodies) {
      try (QuecControlClient c =
          new QuecControlClient(
              "synthetic",
              u -> {
                Fake f = new Fake(u);
                f.body = body;
                return f;
              })) {
        try {
          c.submit("product", "device", "switch", true);
          fail("Ambiguous acknowledgement must not be accepted");
        } catch (IOException expected) {
          assertTrue(expected.getMessage().contains("outcome unknown"));
        }
      }
    }
  }

  public void testRejectedSubmissionAndCancellationNeverReturnSuccess() throws Exception {
    try (QuecControlClient c =
        new QuecControlClient(
            "synthetic",
            u -> {
              Fake f = new Fake(u);
              f.body = "{\"code\":4021}";
              return f;
            })) {
      try {
        c.submit("product", "device", "switch", true);
        fail();
      } catch (IOException expected) {
        assertTrue(expected.getMessage().contains("4021"));
      }
    }
    final QuecControlClient[] c = new QuecControlClient[1];
    c[0] =
        new QuecControlClient(
            "synthetic",
            u -> {
              Fake f = new Fake(u);
              f.onRead = () -> c[0].close();
              return f;
            });
    try {
      c[0].submit("product", "device", "switch", true);
      fail();
    } catch (IOException expected) {
      assertEquals("Session closed", expected.getMessage());
    }
  }
}
