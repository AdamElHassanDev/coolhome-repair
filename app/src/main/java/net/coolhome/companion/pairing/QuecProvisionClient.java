package net.coolhome.companion.pairing;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.coolhome.companion.TokenSource;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Cloud side of adding an AC, as the official app V1.2.5 does it: bootstrap address by MCC,
 * product check, bindDeviceWifi (form) polled until 200, then setDeviceTimeZone.
 */
public final class QuecProvisionClient {
  static final String API = "https://iot-api.elboni.net/v2/binding/enduserapi/";
  static final String BOOTSTRAP = "https://iot-bootstrap.elboni.net/v1/bootstrap/";
  /** Public OEM bootstrap header value from the app's config (enboli_app_config.yml bootstrapToken). */
  static final String BOOTSTRAP_TOKEN = "s1PH9Lhq";

  public interface Transport {
    /** body: null for GET; form fields otherwise. headers added as given. */
    String exchange(String method, String url, Map<String, String> headers, Map<String, String> form) throws IOException;
  }

  public static final class Refused extends IOException {
    public final int code;

    Refused(int code, String msg) {
      super(msg);
      this.code = code;
    }
  }

  private final TokenSource tokens;
  private final Transport transport;

  public QuecProvisionClient(TokenSource tokens) {
    this(tokens, okhttp());
  }

  QuecProvisionClient(TokenSource tokens, Transport transport) {
    this.tokens = tokens;
    this.transport = transport;
  }

  static Transport okhttp() {
    final OkHttpClient http =
        new OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).followRedirects(false).build();
    return (method, url, headers, form) -> {
      Request.Builder b = new Request.Builder().url(url).header("Accept", "application/json").header("X-Q-Language", "EN")
          .header("quec-random-url", java.util.UUID.randomUUID().toString());
      for (Map.Entry<String, String> h : headers.entrySet()) b.header(h.getKey(), h.getValue());
      if (form != null) {
        FormBody.Builder f = new FormBody.Builder();
        for (Map.Entry<String, String> e : form.entrySet()) f.add(e.getKey(), e.getValue());
        b.method(method, f.build());
      } else b.method(method, null);
      try (Response r = http.newCall(b.build()).execute()) {
        String text = r.body() == null ? "" : r.body().string();
        if (text.length() > 256 * 1024) throw new IOException("Response too large");
        if (text.trim().isEmpty()) throw new IOException("Coolhome returned HTTP " + r.code());
        return text;
      }
    };
  }

  private Map<String, String> auth() throws IOException {
    String t = tokens.current();
    if (t == null) throw new TokenSource.SessionExpiredException(false);
    Map<String, String> h = new LinkedHashMap<>();
    h.put("Authorization", t);
    return h;
  }

  private static JSONObject parse(String text) throws IOException {
    try {
      return new JSONObject(text);
    } catch (JSONException e) {
      throw new IOException("Coolhome sent an unreadable reply");
    }
  }

  private static JSONObject ok(JSONObject r) throws IOException {
    int code = r.optInt("code", 0);
    if (code == TokenSource.EXPIRED || code == TokenSource.INVALID) throw new TokenSource.SessionExpiredException(false);
    if (code != 200) throw new Refused(code, r.optString("msg", "Coolhome refused (" + code + ")"));
    return r;
  }

  /** {tcpAddr, pskAddr, tlsAddr, cerAddr} for the region of this MCC. */
  public JSONObject bootstrap(String mcc) throws IOException {
    if (mcc == null || !mcc.matches("[0-9]{3}")) throw new IllegalArgumentException("Choose your country");
    Map<String, String> h = auth();
    h.put("token", BOOTSTRAP_TOKEN);
    JSONObject d = ok(parse(transport.exchange("GET", BOOTSTRAP + mcc + "/addr", h, null))).optJSONObject("data");
    if (d == null) throw new IOException("Coolhome didn't return a server address");
    return d;
  }

  /** The address the advert's endpoint type asks for (1 tcp, 2 psk, 3 tls, 4 cer), or null. */
  public static String address(JSONObject boot, int type) {
    String key = type == 1 ? "tcpAddr" : type == 2 ? "pskAddr" : type == 3 ? "tlsAddr" : type == 4 ? "cerAddr" : null;
    if (key == null || boot == null) return null;
    String v = boot.optString(key, "");
    return v.isEmpty() || "null".equals(v) ? null : v;
  }

  /** Listing gate: product name for a found AC, or a Refused if the cloud doesn't accept this product. */
  public JSONObject productInfo(String pk, String fid) throws IOException {
    HttpUrl u = HttpUrl.get(API + "getDeviceInfoByBinding").newBuilder().addQueryParameter("pk", pk).addQueryParameter("fid", fid == null ? "" : fid).build();
    JSONObject d = ok(parse(transport.exchange("GET", u.toString(), auth(), null))).optJSONObject("data");
    return d == null ? new JSONObject() : d;
  }

  /** One bindDeviceWifi attempt; true on 200 (the device is online and now on this account). */
  public boolean bind(String pk, String dk, String authCode, String name, int capabilities, String fid) throws IOException {
    Map<String, String> f = new LinkedHashMap<>();
    f.put("pk", pk);
    f.put("dk", dk);
    f.put("authCode", authCode);
    if (name != null && !name.isEmpty()) f.put("deviceName", name);
    if (capabilities > 0) f.put("capabilitiesBitmask", Integer.toString(capabilities));
    if (fid != null && !fid.isEmpty()) f.put("fid", fid);
    JSONObject r = parse(transport.exchange("POST", API + "bindDeviceWifi", auth(), f));
    int code = r.optInt("code", 0);
    if (code == TokenSource.EXPIRED || code == TokenSource.INVALID) throw new TokenSource.SessionExpiredException(false);
    return code == 200;
  }

  public void setTimeZone(String pk, String dk, String tz) throws IOException {
    Map<String, String> f = new LinkedHashMap<>();
    f.put("pk", pk);
    f.put("dk", dk);
    f.put("timeZone", tz);
    ok(parse(transport.exchange("PUT", API + "setDeviceTimeZone", auth(), f)));
  }
}
