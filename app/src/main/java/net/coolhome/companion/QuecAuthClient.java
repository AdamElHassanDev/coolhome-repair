package net.coolhome.companion;

import android.content.Context;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/**
 * Independently implemented normal account authentication, from observed public APK protocol. Does
 * not load vendor DEX, impersonate package signatures, or alter TLS/security checks. Call on a
 * worker thread. No credentials/tokens are persisted or logged.
 */
public final class QuecAuthClient implements AutoCloseable {
  private static final String HOST = "https://iot-api.elboni.net";
  private static final String LOGIN = "/v2/enduser/enduserapi/emailPwdLogin";
  private static final int MAX_RESPONSE = 256 * 1024;
  private final String domain, domainSecret;
  private final ConnectionFactory connections;
  private HttpsURLConnection active;
  private boolean closed, busy;

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  public QuecAuthClient(Context context) throws IOException {
    this(load(context), url -> (HttpsURLConnection) url.openConnection());
  }

  QuecAuthClient(Properties p, ConnectionFactory connections) throws IOException {
    if (!HOST.equals(p.getProperty("baseUrl")))
      throw new IOException("Authorized OEM endpoint configuration is required");
    domain = p.getProperty("userDomain", "");
    domainSecret = p.getProperty("userDomainSecret", "");
    if (domain.isEmpty() || domainSecret.isEmpty())
      throw new IOException("OEM account configuration is unavailable");
    this.connections = connections;
  }

  private static Properties load(Context context) throws IOException {
    Properties p = new Properties();
    try (InputStream in = context.getAssets().open("quec-auth.properties")) {
      p.load(in);
    }
    return p;
  }

  public static final class Session {
    public final String accessToken, refreshToken;

    Session(String accessToken, String refreshToken) {
      this.accessToken = accessToken;
      this.refreshToken = refreshToken;
    }

    @Override
    public String toString() {
      return "Authenticated account session";
    }
  }

  public static final class AuthenticationException extends IOException {
    public final int code;

    AuthenticationException(int code) {
      super(message(code));
      this.code = code;
    }

    private static String message(int code) {
      if (code >= 5583 && code <= 5586)
        return "The server rejected the email or password. "
            + (code - 5582)
            + " attempt(s) remain. Verify your account in the official app before trying again."
            + " (Code "
            + code
            + ")";
      return "Sign-in was rejected (code "
          + code
          + "). Check your account or use the official app.";
    }
  }

  public Session login(String email, char[] password) throws IOException {
    if (email == null
        || email.isEmpty()
        || email.length() > 320
        || email.indexOf('\r') >= 0
        || email.indexOf('\n') >= 0
        || password == null
        || password.length == 0
        || password.length > 4096) throw new IOException("Enter your email and password");
    synchronized (this) {
      if (closed) throw new IOException("Sign-in cancelled");
      if (busy) throw new IOException("Sign-in is already running");
      busy = true;
    }
    try {
      Map<String, String> fields = buildLoginFields(email, password, domain, domainSecret, nonce());
      byte[] body = encodeForm(fields).getBytes(StandardCharsets.UTF_8);
      fields.clear();
      HttpsURLConnection c = connections.open(new URL(HOST + LOGIN));
      synchronized (this) {
        if (closed) {
          c.disconnect();
          throw new IOException("Sign-in cancelled");
        }
        active = c;
      }
      try {
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setUseCaches(false);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("X-Q-Language", "EN");
        c.setRequestProperty("quec-random-url", UUID.randomUUID().toString());
        c.setFixedLengthStreamingMode(body.length);
        try (java.io.OutputStream out = c.getOutputStream()) {
          out.write(body);
        }
        int http = c.getResponseCode();
        if (http < 200 || http >= 300)
          throw new IOException("Sign-in server returned HTTP " + http);
        if (c.getContentLengthLong() > MAX_RESPONSE)
          throw new IOException("Sign-in response is too large");
        byte[] response;
        try (InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream()) {
          byte[] buffer = new byte[4096];
          int n;
          while ((n = in.read(buffer)) != -1) {
            synchronized (this) {
              if (closed) throw new IOException("Sign-in cancelled");
            }
            if (out.size() + n > MAX_RESPONSE)
              throw new IOException("Sign-in response is too large");
            out.write(buffer, 0, n);
          }
          response = out.toByteArray();
        }
        try {
          JSONObject root = new JSONObject(new String(response, StandardCharsets.UTF_8));
          int code = root.optInt("code", -1);
          if (code != 200) throw new AuthenticationException(code);
          JSONObject data = root.getJSONObject("data");
          String token = data.getJSONObject("accessToken").getString("token");
          JSONObject refresh = data.optJSONObject("refreshToken");
          String refreshToken = refresh == null ? "" : refresh.optString("token", "");
          if (token.isEmpty()
              || token.length() > 16384
              || token.indexOf('\r') >= 0
              || token.indexOf('\n') >= 0)
            throw new IOException("Sign-in server returned an invalid session");
          synchronized (this) {
            if (closed) throw new IOException("Sign-in cancelled");
          }
          return new Session(token, refreshToken);
        } catch (org.json.JSONException ex) {
          throw new IOException("Sign-in server returned an invalid response");
        } finally {
          Arrays.fill(response, (byte) 0);
        }
      } finally {
        Arrays.fill(body, (byte) 0);
        c.disconnect();
        synchronized (this) {
          if (active == c) active = null;
        }
      }
    } finally {
      synchronized (this) {
        busy = false;
      }
    }
  }

  static Map<String, String> buildLoginFields(
      String email, char[] password, String domain, String secret, String random)
      throws IOException {
    byte[] plain = null;
    try {
      String key =
          hex(
                  MessageDigest.getInstance("MD5").digest(random.getBytes(StandardCharsets.UTF_8)),
                  true)
              .substring(8, 24);
      String iv = key.substring(8) + key.substring(0, 8);
      Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
      cipher.init(
          Cipher.ENCRYPT_MODE,
          new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"),
          new IvParameterSpec(iv.getBytes(StandardCharsets.UTF_8)));
      ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
      plain = new byte[encoded.remaining()];
      encoded.get(plain);
      if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
      String encrypted = Base64.encodeToString(cipher.doFinal(plain), Base64.DEFAULT);
      String signature =
          hex(
              MessageDigest.getInstance("SHA-256")
                  .digest((email + encrypted + random + secret).getBytes(StandardCharsets.UTF_8)),
              false);
      Map<String, String> fields = new LinkedHashMap<>();
      fields.put("pwd", encrypted);
      fields.put("email", email);
      fields.put("random", random);
      fields.put("userDomain", domain);
      fields.put("signature", signature);
      return fields;
    } catch (java.security.GeneralSecurityException ex) {
      throw new IOException("Account authentication could not be prepared");
    } finally {
      if (plain != null) Arrays.fill(plain, (byte) 0);
    }
  }

  private static String hex(byte[] bytes, boolean uppercase) {
    String alphabet = uppercase ? "0123456789ABCDEF" : "0123456789abcdef";
    StringBuilder out = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      out.append(alphabet.charAt((b & 255) >>> 4));
      out.append(alphabet.charAt(b & 15));
    }
    return out.toString();
  }

  private static String nonce() {
    SecureRandom rng = new SecureRandom();
    StringBuilder s = new StringBuilder(16);
    for (int i = 0; i < 16; i++) {
      int group = rng.nextInt(3);
      s.append(
          (char) (group == 0 ? '0' + rng.nextInt(10) : (group == 1 ? 'A' : 'a') + rng.nextInt(25)));
    }
    return s.toString();
  }

  static String encodeForm(Map<String, String> fields) throws IOException {
    StringBuilder s = new StringBuilder();
    for (Map.Entry<String, String> f : fields.entrySet()) {
      if (s.length() > 0) s.append('&');
      s.append(URLEncoder.encode(f.getKey(), "UTF-8"))
          .append('=')
          .append(URLEncoder.encode(f.getValue(), "UTF-8"));
    }
    return s.toString();
  }

  @Override
  public synchronized void close() {
    closed = true;
    if (active != null) active.disconnect();
  }
}
