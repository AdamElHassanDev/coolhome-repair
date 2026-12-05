package net.coolhome.companion;

import java.io.*;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/**
 * Offline checks for session renewal against the official app (V1.2.5): the refresh request shape
 * (IHttpNetServiceImpl.refreshToken), LoginSuccess parsing, and the interceptor's 5032 → refresh →
 * retry-once behaviour for reads.
 */
public final class SessionRefreshOfflineTest {
  private static int checks;

  private static void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  static class Fake extends HttpsURLConnection {
    int status = 200;
    String response;
    String method = "GET";
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final Map<String, String> headers = new HashMap<>();

    Fake(URL url, String response) {
      super(url);
      this.response = response;
    }

    @Override
    public void setRequestMethod(String m) {
      method = m;
    }

    @Override
    public void setRequestProperty(String k, String v) {
      headers.put(k, v);
    }

    @Override
    public OutputStream getOutputStream() {
      return out;
    }

    @Override
    public int getResponseCode() {
      return status;
    }

    @Override
    public long getContentLengthLong() {
      return -1;
    }

    @Override
    public InputStream getInputStream() {
      return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void disconnect() {}

    @Override
    public boolean usingProxy() {
      return false;
    }

    @Override
    public void connect() {}

    @Override
    public String getCipherSuite() {
      return null;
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

  private static Properties config() {
    Properties p = new Properties();
    p.setProperty("baseUrl", "https://iot-api.elboni.net");
    p.setProperty("userDomain", "D");
    p.setProperty("userDomainSecret", "S");
    return p;
  }

  public static void main(String[] args) throws Exception {
    // ---- Refresh request: PUT {base}/v2/enduser/enduserapi/refreshToken, form refreshToken only.
    List<Fake> opened = new ArrayList<>();
    String ok =
        "{\"code\":200,\"data\":{\"accessToken\":{\"token\":\"A2\",\"expirationTime\":1900000000},"
            + "\"refreshToken\":{\"token\":\"R2\",\"expirationTime\":1990000000}}}";
    QuecAuthClient auth =
        new QuecAuthClient(
            config(),
            url -> {
              Fake f = new Fake(url, ok);
              opened.add(f);
              return f;
            });
    QuecAuthClient.Session s = auth.refresh("R1 +/=");
    Fake req = opened.get(0);
    check(
        req.getURL().toString().equals("https://iot-api.elboni.net/v2/enduser/enduserapi/refreshToken"),
        "refresh URL " + req.getURL());
    check(req.method.equals("PUT"), "refresh is PUT");
    String body = new String(req.out.toByteArray(), StandardCharsets.UTF_8);
    check(body.startsWith("refreshToken=") && !body.contains("&"), "only refreshToken field: " + body);
    check(URLDecoder.decode(body.substring(13), "UTF-8").equals("R1 +/="), "form-encoded token");
    check(!req.headers.containsKey("Authorization"), "no Authorization on refresh");
    check(
        req.headers.get("Content-Type").startsWith("application/x-www-form-urlencoded"), "form body");
    check(s.accessToken.equals("A2") && s.refreshToken.equals("R2"), "new pair parsed");
    check(s.accessExpiresAt == 1900000000L && s.refreshExpiresAt == 1990000000L, "expiry seconds");

    // Missing new refresh token keeps the old one.
    QuecAuthClient.Session kept =
        QuecAuthClient.parseSession(
            new JSONObject("{\"accessToken\":{\"token\":\"A3\",\"expirationTime\":5}}"), "R1");
    check(kept.refreshToken.equals("R1") && kept.refreshExpiresAt == 0, "keeps old refresh token");

    // Refresh refused with 5032 (official: setTokenInvalid) → RefreshRejectedException.
    for (int code : new int[] {5032, 5106}) {
      QuecAuthClient refusing =
          new QuecAuthClient(config(), url -> new Fake(url, "{\"code\":" + code + "}"));
      try {
        refusing.refresh("R");
        throw new AssertionError("expected rejection");
      } catch (QuecAuthClient.RefreshRejectedException e) {
        check(e.code == code, "rejected code " + code);
      }
    }
    // Other failures are transient: plain IOException, session kept for a later try.
    QuecAuthClient flaky = new QuecAuthClient(config(), url -> new Fake(url, "{\"code\":5000}"));
    try {
      flaky.refresh("R");
      throw new AssertionError("expected failure");
    } catch (QuecAuthClient.RefreshRejectedException e) {
      throw new AssertionError("5000 must not end the session");
    } catch (IOException e) {
      check(true, "transient");
    }

    // ---- Reads: 5032 → renew → one retry with the new token; second 5032 stops.
    List<String> auths = new ArrayList<>();
    final int[] renewals = {0};
    TokenSource tokens =
        new TokenSource() {
          String token = "old";

          public String current() {
            return token;
          }

          public String renew(String rejected) {
            renewals[0]++;
            return rejected.equals(token) ? (token = "new") : token;
          }

          public void invalidated(String rejected) {
            throw new AssertionError("not revoked");
          }
        };
    QuecReadClient reads =
        new QuecReadClient(
            tokens,
            url ->
                new Fake(url, "") {
                  @Override
                  public void setRequestProperty(String k, String v) {
                    super.setRequestProperty(k, v);
                    if (k.equals("Authorization")) auths.add(v);
                  }

                  @Override
                  public InputStream getInputStream() {
                    response =
                        "new".equals(headers.get("Authorization"))
                            ? "{\"code\":200,\"data\":{\"email\":\"x\"}}"
                            : "{\"code\":5032,\"msg\":\"token invalid\"}";
                    return super.getInputStream();
                  }
                });
    JSONObject info = reads.userInfo();
    check(info.getJSONObject("data").getString("email").equals("x"), "retried read succeeds");
    check(auths.equals(Arrays.asList("old", "new")), "old then new token: " + auths);
    check(renewals[0] == 1, "one renewal");

    auths.clear();
    QuecReadClient stuck =
        new QuecReadClient(
            TokenSource.fixed("only"),
            url ->
                new Fake(url, "{\"code\":5032}") {
                  @Override
                  public void setRequestProperty(String k, String v) {
                    super.setRequestProperty(k, v);
                    if (k.equals("Authorization")) auths.add(v);
                  }
                });
    try {
      stuck.userInfo();
      throw new AssertionError("expected session expiry");
    } catch (TokenSource.SessionExpiredException e) {
      check(!e.renewed && auths.size() == 1, "no renewal possible → one request, no loop");
    }
    // Session code in a non-2xx body (the official interceptor checks every body) is handled too.
    auths.clear();
    TokenSource two =
        new TokenSource() {
          String token = "t1";

          public String current() {
            return token;
          }

          public String renew(String rejected) {
            return token = "t2";
          }

          public void invalidated(String rejected) {}
        };
    QuecReadClient http401 =
        new QuecReadClient(
            two,
            url ->
                new Fake(url, "{\"code\":200,\"data\":{}}") {
                  @Override
                  public void setRequestProperty(String k, String v) {
                    super.setRequestProperty(k, v);
                    if (k.equals("Authorization")) auths.add(v);
                  }

                  @Override
                  public int getResponseCode() {
                    return "t1".equals(headers.get("Authorization")) ? 401 : 200;
                  }

                  @Override
                  public InputStream getErrorStream() {
                    return new ByteArrayInputStream("{\"code\":5032}".getBytes(StandardCharsets.UTF_8));
                  }
                });
    http401.userInfo();
    check(auths.equals(Arrays.asList("t1", "t2")), "401 with 5032 body renews and retries: " + auths);

    // Renewal that fails for now (network) is not reported as a dead session.
    QuecReadClient offline =
        new QuecReadClient(
            new TokenSource() {
              public String current() {
                return "x";
              }

              public String renew(String rejected) throws IOException {
                throw new IOException("offline");
              }

              public void invalidated(String rejected) {}
            },
            url -> new Fake(url, "{\"code\":5032}"));
    try {
      offline.userInfo();
      throw new AssertionError("expected failure");
    } catch (TokenSource.SessionExpiredException e) {
      check(e.transientFailure && !e.renewed, "transient renewal failure flagged");
    }
    System.out.println("SessionRefreshOfflineTest passed " + checks + " checks");
  }
}
