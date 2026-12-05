package net.coolhome.companion;

import android.test.AndroidTestCase;
import java.io.IOException;

/** On-device input and credential lifecycle checks. These tests never contact the vendor. */
@SuppressWarnings("deprecation")
public final class QuecReadClientTest extends AndroidTestCase {
  interface Action {
    void run() throws Exception;
  }

  private void invalid(Action action) throws Exception {
    try {
      action.run();
      fail("Expected invalid input rejection");
    } catch (IllegalArgumentException expected) {
    }
  }

  public void testMissingAndOversizedTokensAreRejected() throws Exception {
    invalid(() -> new QuecReadClient((String) null));
    invalid(() -> new QuecReadClient(""));
    invalid(() -> new QuecReadClient(" \t "));
    invalid(() -> new QuecReadClient(new String(new char[16385]).replace('\0', 'x')));
  }

  public void testHeaderInjectionRejectedBeforeAnyRequest() throws Exception {
    invalid(() -> new QuecReadClient("token\rInjected: value"));
    invalid(() -> new QuecReadClient("token\nInjected: value"));
    invalid(() -> new QuecReadClient("\r\ntoken"));
  }

  public void testPaginationRejectsInvalidBounds() throws Exception {
    try (QuecReadClient client = new QuecReadClient("test-only-not-a-real-token")) {
      invalid(() -> client.devices(0));
      invalid(() -> client.devices(-1));
      invalid(() -> client.automations(Integer.MAX_VALUE));
      invalid(() -> client.scenes(-1));
    }
  }

  public void testIdentifiersAreValidatedBeforeNetwork() throws Exception {
    try (QuecReadClient client = new QuecReadClient("test-only-not-a-real-token")) {
      invalid(() -> client.tsl(null));
      invalid(() -> client.tsl(""));
      invalid(() -> client.tsl(new String(new char[257]).replace('\0', 'x')));
      invalid(() -> client.device("product", "bad\rdevice"));
      invalid(() -> client.scene(null, "bad\nscene"));
      invalid(() -> client.scenes("bad\nfamily", 1));
      invalid(() -> client.automation("not-numeric"));
      invalid(() -> client.automation("-1"));
      invalid(() -> client.automation("9223372036854775808"));
    }
  }

  public void testClosedSessionRejectsEveryRead() throws Exception {
    QuecReadClient client = new QuecReadClient("test-only-not-a-real-token", FakeConnection::new);
    client.close();
    client.close(); // idempotent logout
    Action[] reads =
        new Action[] {
          () -> client.devices(1), () -> client.tsl("product"),
          () -> client.device("product", "device"), () -> client.automations(1),
          () -> client.automation("1"), () -> client.scenes(1),
          () -> client.scene(null, "scene")
        };
    for (Action read : reads) {
      try {
        read.run();
        fail("Closed session performed a read");
      } catch (IOException expected) {
        assertEquals("Session closed", expected.getMessage());
      }
    }
  }

  private static final class FakeConnection extends javax.net.ssl.HttpsURLConnection {
    String body = "{\"code\":200,\"data\":{}}";
    int status = 200;
    long declaredLength = -1;
    boolean disconnected;
    Runnable onRead;

    FakeConnection(java.net.URL url) {
      super(url);
    }

    @Override
    public int getResponseCode() {
      return status;
    }

    @Override
    public long getContentLengthLong() {
      return declaredLength;
    }

    @Override
    public java.io.InputStream getInputStream() {
      return new java.io.ByteArrayInputStream(
          body.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
        @Override
        public synchronized int read(byte[] data, int off, int length) {
          if (onRead != null) {
            Runnable callback = onRead;
            onRead = null;
            callback.run();
          }
          return super.read(data, off, length);
        }
      };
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

  private void ioFailure(Action action, String message) throws Exception {
    try {
      action.run();
      fail("Expected transport rejection");
    } catch (IOException expected) {
      assertEquals(message, expected.getMessage());
    }
  }

  public void testReadUsesFixedTlsHostEncodedQueryAndRawAuthorization() throws Exception {
    final FakeConnection[] opened = new FakeConnection[1];
    try (QuecReadClient client =
        new QuecReadClient("private-test-token", url -> opened[0] = new FakeConnection(url))) {
      assertEquals(200, client.tsl("product /?&").getInt("code"));
      FakeConnection connection = opened[0];
      assertEquals("https", connection.getURL().getProtocol());
      assertEquals("iot-api.elboni.net", connection.getURL().getHost());
      assertEquals("/v2/binding/enduserapi/productTSL", connection.getURL().getPath());
      assertEquals("pk=product+%2F%3F%26&", connection.getURL().getQuery());
      assertEquals("GET", connection.getRequestMethod());
      assertEquals("private-test-token", connection.getRequestProperty("Authorization"));
      assertFalse(connection.getInstanceFollowRedirects());
      assertFalse(connection.getUseCaches());
      assertEquals(10000, connection.getConnectTimeout());
      assertEquals(15000, connection.getReadTimeout());
      assertTrue(connection.disconnected);
    }
  }

  public void testVendorErrorsAndMalformedResponsesAreRejected() throws Exception {
    final FakeConnection[] opened = new FakeConnection[1];
    final String[] body = new String[1];
    try (QuecReadClient client =
        new QuecReadClient(
            "test",
            url -> {
              FakeConnection connection = opened[0] = new FakeConnection(url);
              connection.body = body[0];
              return connection;
            })) {
      for (String response :
          new String[] {
            "{\"code\":401,\"data\":{}}", "{\"code\":\"200\",\"data\":{}}", "{\"data\":{}}"
          }) {
        body[0] = response;
        ioFailure(
            () -> client.devices(1),
            "Vendor cloud rejected request or returned an invalid envelope");
        assertTrue(opened[0].disconnected);
      }
      body[0] = "<html>unexpected</html>";
      ioFailure(() -> client.devices(1), "Vendor returned malformed JSON");
      body[0] = "{\"code\":200}";
      ioFailure(() -> client.devices(1), "Vendor response is missing data");
    }
  }

  public void testRedirectAuthorizationFailureAndSizeLimit() throws Exception {
    final int[] status = {302};
    final long[] length = {-1};
    try (QuecReadClient client =
        new QuecReadClient(
            "test",
            url -> {
              FakeConnection connection = new FakeConnection(url);
              connection.status = status[0];
              connection.declaredLength = length[0];
              return connection;
            })) {
      ioFailure(() -> client.devices(1), "Vendor cloud HTTP 302");
      status[0] = 401;
      ioFailure(() -> client.devices(1), "Account authorization expired or access denied");
      status[0] = 403;
      ioFailure(() -> client.devices(1), "Account authorization expired or access denied");
      status[0] = 200;
      length[0] = 2097153;
      ioFailure(() -> client.devices(1), "Vendor response exceeds size limit");
    }
  }

  public void testCancelRejectsInFlightResponseButAllowsNextRequest() throws Exception {
    final QuecReadClient[] session = new QuecReadClient[1];
    final boolean[] cancel = {true};
    session[0] =
        new QuecReadClient(
            "test",
            url -> {
              FakeConnection connection = new FakeConnection(url);
              if (cancel[0]) connection.onRead = () -> session[0].cancelRequests();
              return connection;
            });
    try (QuecReadClient client = session[0]) {
      try {
        client.devices(1);
        fail("Cancelled response was accepted");
      } catch (IOException expected) {
        assertTrue(expected.getMessage().contains("cancel"));
      }
      cancel[0] = false;
      assertEquals(200, client.devices(1).getInt("code"));
    }
  }

  public void testStreamedResponseLimitWithoutContentLength() throws Exception {
    try (QuecReadClient client =
        new QuecReadClient(
            "test",
            url -> {
              FakeConnection connection = new FakeConnection(url);
              connection.body = new String(new char[2097153]).replace('\0', 'x');
              return connection;
            })) {
      ioFailure(() -> client.devices(1), "Vendor response exceeds size limit");
    }
  }

  public void testAllInspectionRoutesStayGetAndKeepFamilyScope() throws Exception {
    final FakeConnection[] opened = new FakeConnection[1];
    try (QuecReadClient client =
        new QuecReadClient("test", url -> opened[0] = new FakeConnection(url))) {
      client.automations("family", 2);
      assertEquals("/v2/cep/enduserapi/automation/list", opened[0].getURL().getPath());
      assertEquals("page=2&pageSize=50&fid=family&", opened[0].getURL().getQuery());
      client.automation("family", "42");
      assertEquals("/v2/cep/enduserapi/automation/detail", opened[0].getURL().getPath());
      assertEquals("automationId=42&fid=family&", opened[0].getURL().getQuery());
      client.scenes("family", 3);
      assertEquals("/v2/cep/enduserapi/selectSceneList", opened[0].getURL().getPath());
      assertEquals("page=3&pageSize=50&fid=family&", opened[0].getURL().getQuery());
      client.scene("family", "scene");
      assertEquals("/v2/cep/enduserapi/selectSceneDetail", opened[0].getURL().getPath());
      client.devices(1);
      assertEquals("/v2/binding/enduserapi/userDeviceList", opened[0].getURL().getPath());
      assertTrue(opened[0].getURL().getQuery().contains("isAssociation=false"));
      assertEquals("GET", opened[0].getRequestMethod());
    }
  }
}
