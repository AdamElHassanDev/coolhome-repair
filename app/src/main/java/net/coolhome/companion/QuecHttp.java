package net.coolhome.companion;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The official SDK request path (HttpServiceManagerImpl.request): GET/DELETE put every map entry in
 * the query (a DELETE with a "json" entry also sends it as the JSON body, and the query keeps it
 * too); POST/PUT send a form body, or the "json" entry alone as a JSON body. Same session rules as
 * {@link QuecPaas}: reads renew an expired session and retry once; writes are never replayed.
 */
public final class QuecHttp implements AutoCloseable {
  public static final String HOST = QuecPaas.HOST;
  public static final String FORM = "application/x-www-form-urlencoded";
  public static final String JSON = "application/json; charset=utf-8";

  /** Raw HTTP exchange, so tests can stand in for the network. */
  public interface Transport {
    /** {@code contentType}/{@code body} are null when there is no body. Returns the reply body. */
    String exchange(String method, String url, String authorization, String contentType, String body)
        throws IOException;
  }

  private static volatile OkHttpClient shared;
  private final Transport transport;
  private volatile TokenSource tokens;

  public QuecHttp(TokenSource tokens) {
    this(tokens, okhttp());
  }

  public QuecHttp(TokenSource tokens, Transport transport) {
    if (tokens == null) throw new IllegalArgumentException("Invalid account session");
    this.tokens = tokens;
    this.transport = transport;
  }

  private static OkHttpClient http() {
    OkHttpClient c = shared;
    if (c == null) {
      synchronized (QuecHttp.class) {
        if (shared == null)
          shared =
              new OkHttpClient.Builder()
                  .connectTimeout(10, TimeUnit.SECONDS)
                  .readTimeout(15, TimeUnit.SECONDS)
                  .followRedirects(false)
                  .followSslRedirects(false)
                  .build();
        c = shared;
      }
    }
    return c;
  }

  private static Transport okhttp() {
    return (method, url, auth, type, body) -> {
      Request.Builder b =
          new Request.Builder()
              .url(url)
              .header("Authorization", auth)
              .header("Accept", "application/json")
              .header("X-Q-Language", "EN")
              .header("quec-random-url", java.util.UUID.randomUUID().toString());
      RequestBody rb = body == null ? null : RequestBody.create(body, MediaType.get(type));
      if (rb == null && ("POST".equals(method) || "PUT".equals(method)))
        rb = RequestBody.create("", MediaType.get(FORM));
      b.method(method, rb);
      try (Response r = http().newCall(b.build()).execute()) {
        if (r.body() == null) throw new IOException("Coolhome sent an empty reply");
        String text = r.body().string();
        if (text.length() > 2 * 1024 * 1024) throw new IOException("Response too large");
        if (!r.isSuccessful() && text.trim().isEmpty())
          throw new IOException("Coolhome returned HTTP " + r.code());
        return text;
      }
    };
  }

  /** Insertion-ordered params; null or empty values are skipped (the SDK's MapUtils.setMapValue). */
  public static Map<String, String> params(String... kv) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i + 1 < kv.length; i += 2)
      if (kv[i + 1] != null && !kv[i + 1].isEmpty()) m.put(kv[i], kv[i + 1]);
    return m;
  }

  static String encode(Map<String, String> params) {
    StringBuilder sb = new StringBuilder();
    try {
      for (Map.Entry<String, String> e : params.entrySet()) {
        if (sb.length() > 0) sb.append('&');
        sb.append(URLEncoder.encode(e.getKey(), "UTF-8"))
            .append('=')
            .append(URLEncoder.encode(e.getValue(), "UTF-8"));
      }
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
    return sb.toString();
  }

  /** GET with query params. Safe to repeat. */
  public JSONObject get(String path, Map<String, String> query, String what) throws IOException {
    return call("GET", url(path, query), null, null, true, what);
  }

  /** DELETE with query params. Never replayed. */
  public JSONObject delete(String path, Map<String, String> query, String what) throws IOException {
    return call("DELETE", url(path, query), null, null, false, what);
  }

  /** DELETE with a "json" entry: the SDK sends it in the query and as the JSON body. */
  public JSONObject deleteJson(String path, String json, String what) throws IOException {
    Map<String, String> q = new LinkedHashMap<>();
    q.put("json", json);
    return call("DELETE", url(path, q), JSON, json, false, what);
  }

  /** POST/PUT with a form body. {@code read} only for calls the official app treats as reads. */
  public JSONObject form(String method, String path, Map<String, String> form, boolean read, String what)
      throws IOException {
    return call(method, HOST + path, FORM, encode(form), read, what);
  }

  /** POST/PUT with a JSON body (the SDK's "json" map entry). Never replayed. */
  public JSONObject json(String method, String path, String json, String what) throws IOException {
    return call(method, HOST + path, JSON, json, false, what);
  }

  static String url(String path, Map<String, String> query) {
    String q = query == null || query.isEmpty() ? "" : "?" + encode(query);
    return HOST + path + q;
  }

  private JSONObject call(String method, String url, String type, String body, boolean read, String what)
      throws IOException {
    if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled before sending");
    TokenSource source = tokens;
    if (source == null) throw new IOException("Session closed");
    String auth = source.current();
    for (int attempt = 0; ; attempt++) {
      if (auth == null) throw new TokenSource.SessionExpiredException(false);
      TokenSource.validate(auth);
      JSONObject r;
      try {
        r = new JSONObject(transport.exchange(method, url, auth, type, body));
      } catch (JSONException e) {
        throw new IOException(
            read
                ? "Coolhome sent an unreadable reply"
                : "Coolhome sent an unreadable reply. The " + what + " change may have been saved");
      }
      int session = TokenSource.sessionCode(r);
      if (session != 0) {
        if (!read || session == TokenSource.INVALID || attempt > 0)
          throw TokenSource.rejectedWrite(source, auth, session);
        String next;
        try {
          next = source.renew(auth);
        } catch (IOException e) {
          throw TokenSource.SessionExpiredException.renewalFailed();
        }
        if (next == null || next.equals(auth)) throw new TokenSource.SessionExpiredException(false);
        auth = next;
        continue;
      }
      Object code = r.opt("code");
      if (!(code instanceof Number) || ((Number) code).doubleValue() != 200) {
        String msg = r.optString("msg", "");
        throw new QuecPaas.RejectedException(
            code instanceof Number ? ((Number) code).intValue() : 0,
            msg.isEmpty() ? "Coolhome refused the " + what + " request" : msg);
      }
      return r;
    }
  }

  @Override
  public void close() {
    tokens = null;
  }
}
