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
 * worker thread. Nothing here is persisted or logged; {@link SessionHolder} stores the session.
 */
public final class QuecAuthClient implements AutoCloseable {
  private static final String HOST = "https://iot-api.elboni.net";
  private static final String LOGIN = "/v2/enduser/enduserapi/emailPwdLogin";
  /** Official app (V1.2.5) IHttpNetServiceImpl.refreshToken: PUT form {refreshToken}, no auth. */
  private static final String REFRESH = "/v2/enduser/enduserapi/refreshToken";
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

  static Properties load(Context context) throws IOException {
    Properties p = new Properties();
    try (InputStream in = context.getAssets().open("quec-auth.properties")) {
      p.load(in);
    }
    return p;
  }

  public static final class Session {
    public final String accessToken, refreshToken;

    /** Unix seconds as the cloud reports them; 0 when unknown. */
    public final long accessExpiresAt, refreshExpiresAt;

    public Session(
        String accessToken, String refreshToken, long accessExpiresAt, long refreshExpiresAt) {
      this.accessToken = accessToken;
      this.refreshToken = refreshToken == null ? "" : refreshToken;
      this.accessExpiresAt = Math.max(0, accessExpiresAt);
      this.refreshExpiresAt = Math.max(0, refreshExpiresAt);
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
            + " attempt(s) remain. Use Forgot password if you're not sure of it."
            + " (Code "
            + code
            + ")";
      return "Sign-in was rejected (code "
          + code
          + "). Check your email and password, or use Forgot password.";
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
          Session session = parseSession(root.getJSONObject("data"), "");
          synchronized (this) {
            if (closed) throw new IOException("Sign-in cancelled");
          }
          return session;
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

  /** Thrown when the cloud refuses a refresh token (official app: code 5032 → sign in again). */
  public static final class RefreshRejectedException extends IOException {
    public final int code;

    RefreshRejectedException(int code) {
      super("Your Coolhome sign-in has ended. Sign in again. (Code " + code + ")");
      this.code = code;
    }
  }

  /**
   * Exchanges a refresh token for a new session, exactly as the official app does. The reply has
   * the login shape; a missing new refresh token keeps the old one. Throws {@link
   * RefreshRejectedException} only when the cloud says the refresh token itself is no good; any
   * other failure is a plain IOException and the session should be kept for a later try.
   */
  public Session refresh(String refreshToken) throws IOException {
    if (refreshToken == null
        || refreshToken.isEmpty()
        || refreshToken.length() > 16384
        || refreshToken.indexOf('\r') >= 0
        || refreshToken.indexOf('\n') >= 0) throw new RefreshRejectedException(-1);
    synchronized (this) {
      if (closed) throw new IOException("Refresh cancelled");
      if (busy) throw new IOException("Sign-in is already running");
      busy = true;
    }
    byte[] body =
        ("refreshToken=" + URLEncoder.encode(refreshToken, "UTF-8"))
            .getBytes(StandardCharsets.UTF_8);
    try {
      HttpsURLConnection c = connections.open(new URL(HOST + REFRESH));
      synchronized (this) {
        if (closed) {
          c.disconnect();
          throw new IOException("Refresh cancelled");
        }
        active = c;
      }
      try {
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        c.setRequestMethod("PUT");
        c.setDoOutput(true);
        c.setUseCaches(false);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("Accept", "application/json");
        c.setFixedLengthStreamingMode(body.length);
        try (java.io.OutputStream out = c.getOutputStream()) {
          out.write(body);
        }
        int http = c.getResponseCode();
        if (http < 200 || http >= 300)
          throw new IOException("Session refresh returned HTTP " + http);
        if (c.getContentLengthLong() > MAX_RESPONSE)
          throw new IOException("Session refresh response is too large");
        byte[] response;
        try (InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream()) {
          byte[] buffer = new byte[4096];
          int n;
          while ((n = in.read(buffer)) != -1) {
            if (out.size() + n > MAX_RESPONSE)
              throw new IOException("Session refresh response is too large");
            out.write(buffer, 0, n);
          }
          response = out.toByteArray();
        }
        try {
          JSONObject root = new JSONObject(new String(response, StandardCharsets.UTF_8));
          int code = root.optInt("code", -1);
          if (code == TokenSource.EXPIRED || code == TokenSource.INVALID)
            throw new RefreshRejectedException(code);
          if (code != 200) throw new IOException("Session refresh was refused (code " + code + ")");
          return parseSession(root.getJSONObject("data"), refreshToken);
        } catch (org.json.JSONException ex) {
          throw new IOException("Session refresh returned an invalid response");
        } finally {
          Arrays.fill(response, (byte) 0);
        }
      } finally {
        c.disconnect();
        synchronized (this) {
          if (active == c) active = null;
        }
      }
    } finally {
      Arrays.fill(body, (byte) 0);
      synchronized (this) {
        busy = false;
      }
    }
  }

  /** Official LoginSuccess.DataDTO: {accessToken:{token,expirationTime}, refreshToken:{…}}. */
  static Session parseSession(JSONObject data, String previousRefresh)
      throws IOException, org.json.JSONException {
    JSONObject access = data.getJSONObject("accessToken");
    String token = access.getString("token");
    if (token.isEmpty()
        || token.length() > 16384
        || token.indexOf('\r') >= 0
        || token.indexOf('\n') >= 0)
      throw new IOException("Sign-in server returned an invalid session");
    JSONObject refresh = data.optJSONObject("refreshToken");
    String refreshToken = refresh == null ? "" : refresh.optString("token", "");
    if (refreshToken.length() > 16384
        || refreshToken.indexOf('\r') >= 0
        || refreshToken.indexOf('\n') >= 0) refreshToken = "";
    if (refreshToken.isEmpty()) refreshToken = previousRefresh == null ? "" : previousRefresh;
    return new Session(
        token,
        refreshToken,
        access.optLong("expirationTime", 0),
        refresh == null ? 0 : refresh.optLong("expirationTime", 0));
  }

  static Map<String, String> buildLoginFields(
      String email, char[] password, String domain, String secret, String random)
      throws IOException {
    try {
      String encrypted = encryptPassword(password, random);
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
    }
  }

  /**
   * The official password encryption (login, register, reset, change): AES-128-CBC/PKCS5 with
   * key = MD5(random) upper-hex [8,24) and iv = key[8:] + key[:8], Base64 (DEFAULT) encoded.
   */
  static String encryptPassword(char[] password, String random) throws IOException {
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
      return Base64.encodeToString(cipher.doFinal(plain), Base64.DEFAULT);
    } catch (java.security.GeneralSecurityException ex) {
      throw new IOException("Password could not be encrypted");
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

  static String nonce() {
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
