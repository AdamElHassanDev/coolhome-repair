package net.coolhome.companion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Device naming only, matching the official app: owners use {@code PUT setDeviceInfo} (form body
 * deviceName, pk, dk); people the AC was shared with use {@code PUT changeShareDeviceName}
 * (deviceName, shareCode). Sent once, never retried; callers re-read the device list to confirm.
 */
public final class QuecDeviceClient {
  private static final String BASE = "https://iot-api.elboni.net/v2/binding/enduserapi/";
  /** The official rename popup caps names at 64 characters. */
  public static final int MAX_NAME = 64;

  /** Coolhome answered and refused the change, so nothing was renamed. */
  public static final class RejectedException extends IOException {
    RejectedException(String message) {
      super(message);
    }
  }

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  private final TokenSource tokens;
  private final ConnectionFactory factory;

  public QuecDeviceClient(String token) {
    this(source(token), url -> (HttpsURLConnection) url.openConnection());
  }

  public QuecDeviceClient(TokenSource tokens) {
    this(tokens, url -> (HttpsURLConnection) url.openConnection());
  }

  QuecDeviceClient(String token, ConnectionFactory factory) {
    this(source(token), factory);
  }

  QuecDeviceClient(TokenSource tokens, ConnectionFactory factory) {
    if (tokens == null) throw new IllegalArgumentException("Invalid account session");
    this.tokens = tokens;
    this.factory = factory;
  }

  private static TokenSource source(String token) {
    try {
      return TokenSource.fixed(token);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Invalid account session");
    }
  }

  /** Returns the trimmed name or throws with a user-readable reason. */
  public static String validName(String name) {
    String n = name == null ? "" : name.trim();
    if (n.isEmpty()) throw new IllegalArgumentException("Enter a name");
    if (n.codePointCount(0, n.length()) > MAX_NAME)
      throw new IllegalArgumentException("Use " + MAX_NAME + " characters or fewer");
    for (int i = 0; i < n.length(); i++)
      if (Character.isISOControl(n.charAt(i)))
        throw new IllegalArgumentException("The name can't contain line breaks");
    return n;
  }

  public JSONObject rename(String pk, String dk, String name) throws IOException {
    return put(
        "setDeviceInfo",
        "deviceName=" + enc(validName(name)) + "&pk=" + enc(id(pk)) + "&dk=" + enc(id(dk)));
  }

  public JSONObject renameShared(String shareCode, String name) throws IOException {
    return put(
        "changeShareDeviceName",
        "deviceName=" + enc(validName(name)) + "&shareCode=" + enc(id(shareCode)));
  }

  private static String id(String v) {
    if (v == null || v.isEmpty() || v.length() > 256 || v.contains("\n") || v.contains("\r"))
      throw new IllegalArgumentException("Invalid device identifier");
    return v;
  }

  private static String enc(String v) throws IOException {
    return URLEncoder.encode(v, "UTF-8");
  }

  private JSONObject put(String endpoint, String form) throws IOException {
    if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled before sending");
    final String token = tokens.current();
    if (token == null) throw new TokenSource.SessionExpiredException(false);
    TokenSource.validate(token);
    HttpsURLConnection c = factory.open(new URL(BASE + endpoint));
    try {
      c.setRequestMethod("PUT");
      c.setInstanceFollowRedirects(false);
      c.setConnectTimeout(10000);
      c.setReadTimeout(15000);
      c.setUseCaches(false);
      c.setRequestProperty("Authorization", token);
      c.setRequestProperty("Accept", "application/json");
      c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
      byte[] bytes = form.getBytes(StandardCharsets.UTF_8);
      c.setDoOutput(true);
      c.setFixedLengthStreamingMode(bytes.length);
      try (OutputStream out = c.getOutputStream()) {
        out.write(bytes);
      }
      int status = c.getResponseCode();
      if (status < 200 || status > 299) {
        int session = TokenSource.sessionCode(TokenSource.errorEnvelope(c));
        if (session != 0) throw TokenSource.rejectedWrite(tokens, token, session);
      }
      if (status == 401 || status == 403) throw new RejectedException("Session expired");
      if (status < 200 || status > 299) throw new IOException("Coolhome returned HTTP " + status);
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      try (InputStream in = c.getInputStream()) {
        byte[] block = new byte[4096];
        int n;
        while ((n = in.read(block)) != -1) {
          if (body.size() + n > 256 * 1024) throw new IOException("Response too large");
          body.write(block, 0, n);
        }
      }
      JSONObject response = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
      int session = TokenSource.sessionCode(response);
      if (session != 0) throw TokenSource.rejectedWrite(tokens, token, session);
      Object code = response.opt("code");
      if (!(code instanceof Number) || ((Number) code).doubleValue() != 200) {
        String msg = response.optString("msg", "");
        throw new RejectedException(msg.isEmpty() ? "Coolhome didn't accept the new name" : msg);
      }
      return response;
    } catch (JSONException e) {
      throw new IOException("Coolhome sent an unreadable reply");
    } finally {
      c.disconnect();
    }
  }
}
