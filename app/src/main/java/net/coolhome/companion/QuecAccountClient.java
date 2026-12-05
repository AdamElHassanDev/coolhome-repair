package net.coolhome.companion;

import android.content.Context;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Account lifecycle exactly as the official app V1.2.5 does it (IUserServiceImpl / HttpUrl): email
 * sign-up, forgotten password, profile, server sign-out and account deletion. GET/DELETE params go
 * in the query, POST/PUT as a form (register is JSON). Use on a worker thread.
 */
public final class QuecAccountClient {
  static final String HOST = "https://iot-api.elboni.net";
  static final String USER = HOST + "/v2/enduser/enduserapi/";
  /** Non-secret OEM app id (assets/config/enboli_app_config.yml configId). */
  static final String APP_ID = "1320709666265786";

  public static final int CODE_REGISTER = 1, CODE_RESET = 2, CODE_DELETE = 5;
  public static final int DELETE_NOW = 1, DELETE_IN_7_DAYS = 2;
  public static final int UNIT_C = 1, UNIT_F = 2;

  /** 6–20 characters, not only digits, not only letters, not only symbols (ValidatorUtil.REGEX_PWD). */
  public static final Pattern PASSWORD =
      Pattern.compile("^(?![\\d]+$)(?![a-zA-Z]+$)(?![^\\da-zA-Z]+$).{6,20}$");
  public static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");

  interface Transport {
    String exchange(String method, String url, String auth, String contentType, String body)
        throws IOException;
  }

  /** The cloud refused; {@link #getMessage()} is user-facing. */
  public static final class AccountException extends IOException {
    public final int code;

    AccountException(int code, String message) {
      super(message);
      this.code = code;
    }
  }

  private final String domain;
  private final Transport transport;

  public QuecAccountClient(Context context) throws IOException {
    this(QuecAuthClient.load(context), okhttp());
  }

  QuecAccountClient(Properties p, Transport transport) throws IOException {
    if (!HOST.equals(p.getProperty("baseUrl")))
      throw new IOException("Authorized OEM endpoint configuration is required");
    domain = p.getProperty("userDomain", "");
    if (domain.isEmpty()) throw new IOException("OEM account configuration is unavailable");
    this.transport = transport;
  }

  private static Transport okhttp() {
    final OkHttpClient http =
        new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build();
    return (method, url, auth, type, body) -> {
      Request.Builder b =
          new Request.Builder()
              .url(url)
              .header("Accept", "application/json")
              .header("X-Q-Language", "EN")
              .header("quec-random-url", java.util.UUID.randomUUID().toString());
      if (auth != null) b.header("Authorization", auth);
      b.method(method, body == null ? null : RequestBody.create(body, MediaType.get(type)));
      try (Response r = http.newCall(b.build()).execute()) {
        if (r.body() == null) throw new IOException("Coolhome sent an empty reply");
        String text = r.body().string();
        if (text.length() > 512 * 1024) throw new IOException("Response too large");
        if (!r.isSuccessful() && text.trim().isEmpty())
          throw new IOException("Coolhome returned HTTP " + r.code());
        return text;
      }
    };
  }

  // ---------------------------------------------------------------- sign-up / reset

  /** checkEmailRegister: true when the email already has an account. */
  public boolean isRegistered(String email) throws IOException {
    JSONObject r = call("GET", USER + "checkEmailRegister?" + query("email", email(email), "userDomain", domain), null, null, null);
    return r.optBoolean("data", false);
  }

  /** sendEmail: 1 sign-up, 2 password reset, 5 account deletion. 60 s between sends. */
  public void sendCode(String email, int type, String auth) throws IOException {
    form("POST", HOST + "/v2/mail/enduserapi/v2/sendEmail", auth, "email", email(email), "emailType", Integer.toString(type), "userDomain", domain);
  }

  /** validateEmailCodeByUser. keep=true (isDisabled=2) leaves the code usable for the next step. */
  public void checkCode(String email, String code, boolean keep, String auth) throws IOException {
    call("GET", USER + "validateEmailCodeByUser?" + query("email", email(email), "code", code(code), "isDisabled", keep ? "2" : "1"), auth, null, null);
  }

  /** Latest privacy (PRIVACY) or terms (SERVICE) version; "V1.0" like the app if none is published. */
  public String termsVersion(String type) {
    try {
      JSONObject r = call("GET", HOST + "/v2/contentagreement/enduserapi/terms/history?" + query("type", type, "platform", "APP", "appId", APP_ID), null, null, null);
      JSONObject d = r.optJSONObject("data");
      JSONArray l = d == null ? null : d.optJSONArray("list");
      String v = l == null || l.length() == 0 ? null : l.optJSONObject(0).optString("version", null);
      return v == null || v.isEmpty() ? "V1.0" : v;
    } catch (IOException e) {
      return "V1.0";
    }
  }

  /** Latest document URL for showing the terms (htmlEnFileUrl), or null. */
  public String termsUrl(String type) {
    try {
      JSONObject r = call("GET", HOST + "/v2/contentagreement/enduserapi/terms/latest?" + query("type", type, "appId", APP_ID, "platform", "APP"), null, null, null);
      JSONObject d = r.optJSONObject("data");
      String u = d == null ? null : d.optString("htmlEnFileUrl", null);
      return u != null && u.startsWith("https://") ? u : null;
    } catch (IOException e) {
      return null;
    }
  }

  /** v2/emailPwdRegister (JSON) with the accepted privacy/terms versions. No auto sign-in. */
  public void register(String email, char[] password, String code, String privacyVersion, String serviceVersion) throws IOException {
    checkPassword(password);
    String random = QuecAuthClient.nonce();
    try {
      JSONObject body =
          new JSONObject()
              .put("code", code(code))
              .put("email", email(email))
              .put("pwd", QuecAuthClient.encryptPassword(password, random))
              .put("random", random)
              .put("userDomain", domain)
              .put(
                  "agreementList",
                  new JSONArray()
                      .put(new JSONObject().put("privacyVersion", privacyVersion).put("protocolType", 1))
                      .put(new JSONObject().put("privacyVersion", serviceVersion).put("protocolType", 2)));
      call("POST", USER + "v2/emailPwdRegister", null, "application/json; charset=utf-8", body.toString());
    } catch (JSONException e) {
      throw new IOException("Sign-up could not be prepared");
    }
  }

  /** userPwdReset (PUT form). Also how the official app's "Change password" works. */
  public void resetPassword(String email, String code, char[] password) throws IOException {
    checkPassword(password);
    String random = QuecAuthClient.nonce();
    form("PUT", USER + "userPwdReset", null, "code", code(code), "email", email(email), "userDomain", domain, "pwd", QuecAuthClient.encryptPassword(password, random), "random", random);
  }

  // ---------------------------------------------------------------- signed-in account

  /** setUserInfo, one field per call: nikeName (sic) or temperatureUnits (1 °C, 2 °F). */
  public void setNickname(String auth, String name) throws IOException {
    String n = name == null ? "" : name.trim();
    if (!n.matches("[\\p{L}\\p{N}]{2,11}"))
      throw new IllegalArgumentException("Use 2 to 11 letters or numbers");
    form("PUT", USER + "setUserInfo", required(auth), "nikeName", n);
  }

  public void setTemperatureUnit(String auth, int unit) throws IOException {
    if (unit != UNIT_C && unit != UNIT_F) throw new IllegalArgumentException("Unknown unit");
    form("PUT", USER + "setUserInfo", required(auth), "temperatureUnits", Integer.toString(unit));
  }

  /** userLogout with no push id (we have none), as the SDK's own userLogout() does. */
  public void logout(String auth) throws IOException {
    call("DELETE", USER + "userLogout", required(auth), null, null);
  }

  /** userDelete after a validated deletion code: 1 now, 2 after 7 days (sign in again to cancel). */
  public void deleteAccount(String auth, int type) throws IOException {
    if (type != DELETE_NOW && type != DELETE_IN_7_DAYS) throw new IllegalArgumentException("Unknown deletion type");
    call("DELETE", USER + "userDelete?type=" + type, required(auth), null, null);
  }

  // ---------------------------------------------------------------- plumbing

  private JSONObject form(String method, String url, String auth, String... kv) throws IOException {
    return call(method, url, auth, "application/x-www-form-urlencoded; charset=utf-8", query(kv));
  }

  private JSONObject call(String method, String url, String auth, String type, String body) throws IOException {
    JSONObject r;
    try {
      r = new JSONObject(transport.exchange(method, url, auth, type == null ? "application/json" : type, body));
    } catch (JSONException e) {
      throw new IOException("Coolhome sent an unreadable reply");
    }
    Object code = r.opt("code");
    int c = code instanceof Number ? ((Number) code).intValue() : 0;
    if (c != 200) {
      if (c == TokenSource.EXPIRED || c == TokenSource.INVALID) throw new TokenSource.SessionExpiredException(false);
      throw new AccountException(c, message(c, r.optString("msg", "")));
    }
    return r;
  }

  static String message(int code, String fallback) {
    switch (code) {
      case 5027:
      case 5039:
        return "That email already has an account. Sign in instead.";
      case 5031:
      case 5101:
        return "No account uses that email.";
      case 5040:
        return "That email address isn't valid.";
      case 5046:
      case 5064:
      case 5374:
        return "That code isn't right or has expired.";
      case 5056:
      case 5357:
        return "Use 6 to 20 characters mixing letters, numbers or symbols.";
      case 5058:
        return "Too many codes sent. Wait a minute and try again.";
      case 5063:
        return "The new password must be different from the old one.";
      case 5129:
        return "The account couldn't be deleted.";
      case 5147:
        return "Too many attempts. The account is locked for 20 minutes.";
      case 5325:
        return "Too many attempts from this network. Try again tomorrow.";
      case 5441:
        return "Coolhome couldn't send the email. Try again later.";
      case 5486:
        return "This account is disabled.";
      case 5573:
        return "The account can't be deleted right now.";
      case 5576:
        return "That email doesn't match this account.";
      default:
        return fallback.isEmpty() ? "Coolhome refused the request (" + code + ")" : fallback;
    }
  }

  private static String required(String auth) throws IOException {
    if (auth == null) throw new TokenSource.SessionExpiredException(false);
    TokenSource.validate(auth);
    return auth;
  }

  static String email(String e) {
    String t = e == null ? "" : e.trim();
    if (!EMAIL.matcher(t).matches() || t.length() > 100) throw new IllegalArgumentException("Enter a valid email address");
    return t;
  }

  static String code(String c) {
    if (c == null || !c.matches("[0-9]{6}")) throw new IllegalArgumentException("Enter the 6-digit code");
    return c;
  }

  static void checkPassword(char[] p) {
    if (p == null || !PASSWORD.matcher(java.nio.CharBuffer.wrap(p)).matches())
      throw new IllegalArgumentException("Use 6 to 20 characters mixing letters, numbers or symbols");
  }

  static String query(String... kv) throws IOException {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
    return QuecAuthClient.encodeForm(m);
  }
}
