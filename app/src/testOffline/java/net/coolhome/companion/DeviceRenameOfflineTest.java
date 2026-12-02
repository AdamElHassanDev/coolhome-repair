package net.coolhome.companion;

import java.io.*;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

/** Offline checks that rename requests match the official app (PUT form to setDeviceInfo). */
public final class DeviceRenameOfflineTest {
  private static int checks;

  private static void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  private static final class Fake extends HttpsURLConnection {
    int status = 200;
    String response = "{\"code\":200,\"msg\":\"\",\"data\":null}";
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final Map<String, String> headers = new HashMap<>();

    Fake(URL url) {
      super(url);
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
      return "fake";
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

  private static Map<String, String> form(Fake f) throws Exception {
    Map<String, String> m = new HashMap<>();
    for (String pair : f.out.toString("UTF-8").split("&")) {
      String[] kv = pair.split("=", 2);
      m.put(URLDecoder.decode(kv[0], "UTF-8"), URLDecoder.decode(kv[1], "UTF-8"));
    }
    return m;
  }

  public static void main(String[] args) throws Exception {
    final List<Fake> opened = new ArrayList<>();
    QuecDeviceClient client =
        new QuecDeviceClient(
            "test-token",
            url -> {
              Fake f = new Fake(url);
              opened.add(f);
              return f;
            });

    // Owner rename: PUT form to setDeviceInfo with deviceName/pk/dk, name trimmed, Unicode kept.
    client.rename("pe12je", "dk01", "  Salon é 🌬  ");
    Fake f = opened.get(0);
    check(f.getURL().toString().equals("https://iot-api.elboni.net/v2/binding/enduserapi/setDeviceInfo"), f.getURL().toString());
    check("PUT".equals(f.getRequestMethod()), f.getRequestMethod());
    check(f.headers.get("Content-Type").startsWith("application/x-www-form-urlencoded"), "form body");
    check("test-token".equals(f.headers.get("Authorization")), "auth header");
    Map<String, String> body = form(f);
    check(body.equals(Map.of("deviceName", "Salon é 🌬", "pk", "pe12je", "dk", "dk01")), body.toString());

    // Shared rename uses the share endpoint.
    client.renameShared("SC1", "Office");
    Fake g = opened.get(1);
    check(g.getURL().toString().endsWith("/changeShareDeviceName"), g.getURL().toString());
    check(form(g).equals(Map.of("deviceName", "Office", "shareCode", "SC1")), form(g).toString());

    // Invalid names are refused before any request.
    int before = opened.size();
    for (String bad : new String[] {"", "   ", "a\nb", "x".repeat(65)}) {
      try {
        client.rename("pe12je", "dk01", bad);
        throw new AssertionError("accepted " + bad);
      } catch (IllegalArgumentException expected) {
        checks++;
      }
    }
    check(opened.size() == before, "no request for invalid names");
    check(QuecDeviceClient.validName("x".repeat(64)).length() == 64, "64 allowed");

    // Cloud refusal is a RejectedException (nothing changed); HTTP 5xx is a plain IOException (unknown).
    QuecDeviceClient refusing =
        new QuecDeviceClient(
            "t",
            url -> {
              Fake r = new Fake(url);
              r.response = "{\"code\":5032,\"msg\":\"Device not bound\"}";
              return r;
            });
    try {
      refusing.rename("p", "d", "Name");
      throw new AssertionError("expected rejection");
    } catch (QuecDeviceClient.RejectedException e) {
      check(e.getMessage().equals("Device not bound"), e.getMessage());
    }
    QuecDeviceClient failing =
        new QuecDeviceClient(
            "t",
            url -> {
              Fake r = new Fake(url);
              r.status = 502;
              return r;
            });
    try {
      failing.rename("p", "d", "Name");
      throw new AssertionError("expected failure");
    } catch (QuecDeviceClient.RejectedException e) {
      throw new AssertionError("5xx must not count as a clean rejection");
    } catch (IOException e) {
      check(e.getMessage().contains("502"), e.getMessage());
    }
    System.out.println("DeviceRenameOfflineTest passed " + checks + " checks");
  }
}
