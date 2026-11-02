package net.coolhome.companion;

import android.test.AndroidTestCase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;

/** Uses synthetic credentials/configuration only; no vendor requests or account changes. */
@SuppressWarnings("deprecation")
public final class QuecAuthClientTest extends AndroidTestCase {
  private static Properties config() {
    Properties p = new Properties();
    p.setProperty("baseUrl", "https://iot-api.elboni.net");
    p.setProperty("userDomain", "test-only-domain");
    p.setProperty("userDomainSecret", "test-only-oem-secret");
    return p;
  }

  public void testCryptoVectorMatchesIndependentOpenSSL() throws Exception {
    // AES ciphertext independently calculated with openssl enc -aes-128-cbc;
    // signature independently calculated with Python hashlib.sha256.
    Map<String, String> fields =
        QuecAuthClient.buildLoginFields(
            "test@example.invalid",
            "TestPassword!".toCharArray(),
            "test-only-domain",
            "test-only-oem-secret",
            "0123456789ABCDEF");
    assertEquals("7FYrLX9CaIbvYpqAxlFYfw==\n", fields.get("pwd"));
    assertEquals(
        "835e372dce4e36065e528a4ad7c79c08c0d873ed449e6e3cad0d016c03718968",
        fields.get("signature"));
    assertEquals("0123456789ABCDEF", fields.get("random"));
    assertTrue(QuecAuthClient.encodeForm(fields).contains("%3D%3D%0A"));
  }

  private static class Fake extends javax.net.ssl.HttpsURLConnection {
    String response =
        "{\"code\":200,\"data\":{\"accessToken\":{\"token\":\"synthetic-session\"},\"refreshToken\":{\"token\":\"synthetic-refresh\"}}}";
    int status = 200;
    long length = -1;
    boolean disconnected;
    java.io.ByteArrayOutputStream sent = new java.io.ByteArrayOutputStream();
    Runnable onRead;

    Fake(java.net.URL u) {
      super(u);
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
    public long getContentLengthLong() {
      return length;
    }

    @Override
    public java.io.InputStream getInputStream() {
      if (onRead != null) onRead.run();
      return new java.io.ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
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

  public void testNormalLoginUsesExactEndpointAndNoIdentitySpoofing() throws Exception {
    Fake[] f = new Fake[1];
    try (QuecAuthClient c =
        new QuecAuthClient(
            config(),
            u -> {
              f[0] = new Fake(u);
              return f[0];
            })) {
      QuecAuthClient.Session session =
          c.login("test@example.invalid", "TestPassword!".toCharArray());
      assertEquals("synthetic-session", session.accessToken);
      assertEquals("synthetic-refresh", session.refreshToken);
      assertEquals(
          "https://iot-api.elboni.net/v2/enduser/enduserapi/emailPwdLogin",
          f[0].getURL().toString());
      assertEquals("POST", f[0].getRequestMethod());
      assertFalse(f[0].getInstanceFollowRedirects());
      String sent = new String(f[0].sent.toByteArray(), StandardCharsets.UTF_8);
      assertFalse(sent.contains("TestPassword!"));
      assertTrue(sent.contains("userDomain=test-only-domain"));
      assertNull(f[0].getRequestProperty("Authorization"));
      assertNull(f[0].getRequestProperty("X-Android-Cert"));
      assertTrue(f[0].disconnected);
    }
  }

  public void testServerRejectionIsNotSuccessfulSession() throws Exception {
    try (QuecAuthClient c =
        new QuecAuthClient(
            config(),
            u -> {
              Fake f = new Fake(u);
              f.response = "{\"code\":401,\"message\":\"secret server detail\"}";
              return f;
            })) {
      try {
        c.login("test@example.invalid", new char[] {'a'});
        fail();
      } catch (QuecAuthClient.AuthenticationException e) {
        assertEquals(401, e.code);
        assertFalse(e.getMessage().contains("secret"));
      }
    }
  }

  public void testClosedAndCancelledRequestNeverReturnsSession() throws Exception {
    final QuecAuthClient[] client = new QuecAuthClient[1];
    client[0] =
        new QuecAuthClient(
            config(),
            u -> {
              Fake f = new Fake(u);
              f.onRead = () -> client[0].close();
              return f;
            });
    try {
      client[0].login("test@example.invalid", new char[] {'a'});
      fail();
    } catch (IOException expected) {
      assertEquals("Sign-in cancelled", expected.getMessage());
    }
    try {
      client[0].login("test@example.invalid", new char[] {'a'});
      fail();
    } catch (IOException expected) {
      assertEquals("Sign-in cancelled", expected.getMessage());
    }
  }

  public void testRedirectAndMalformedResponseAreRejected() throws Exception {
    try (QuecAuthClient c =
        new QuecAuthClient(
            config(),
            u -> {
              Fake f = new Fake(u);
              f.status = 302;
              return f;
            })) {
      try {
        c.login("test@example.invalid", new char[] {'a'});
        fail();
      } catch (IOException expected) {
        assertTrue(expected.getMessage().contains("HTTP 302"));
      }
    }
    try (QuecAuthClient c =
        new QuecAuthClient(
            config(),
            u -> {
              Fake f = new Fake(u);
              f.response = "{\"code\":200,\"data\":{}}";
              return f;
            })) {
      try {
        c.login("test@example.invalid", new char[] {'a'});
        fail();
      } catch (IOException expected) {
        assertEquals("Sign-in server returned an invalid response", expected.getMessage());
      }
    }
  }

  public void testDeclaredAndStreamedOversizeResponsesAreRejected() throws Exception {
    try (QuecAuthClient c =
        new QuecAuthClient(
            config(),
            u -> {
              Fake f = new Fake(u);
              f.length = 300000;
              return f;
            })) {
      try {
        c.login("test@example.invalid", new char[] {'a'});
        fail();
      } catch (IOException expected) {
        assertEquals("Sign-in response is too large", expected.getMessage());
      }
    }
    try (QuecAuthClient c =
        new QuecAuthClient(
            config(),
            u -> {
              Fake f = new Fake(u);
              f.response = new String(new char[300000]).replace('\0', 'x');
              return f;
            })) {
      try {
        c.login("test@example.invalid", new char[] {'a'});
        fail();
      } catch (IOException expected) {
        assertEquals("Sign-in response is too large", expected.getMessage());
      }
    }
  }

  public void testConfigurationCannotSendCredentialsToAnotherHost() throws Exception {
    Properties p = config();
    p.setProperty("baseUrl", "https://example.invalid");
    try {
      new QuecAuthClient(p, u -> new Fake(u));
      fail();
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("endpoint"));
    }
  }
}
