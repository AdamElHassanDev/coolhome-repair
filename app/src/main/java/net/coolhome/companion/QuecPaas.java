package net.coolhome.companion;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The official panel's "PaaS" request path (QuecRNNetworkModule.apiPathRequest): GET params in the
 * query, POST/PUT/DELETE params as a JSON body, the raw access token in Authorization, and
 * code == 200 for success. Reads renew an expired session and retry once; writes never replay.
 */
public final class QuecPaas implements AutoCloseable {
  public static final String HOST = "https://iot-api.elboni.net";

  /** Raw HTTP exchange, so tests can stand in for the network. */
  public interface Transport {
    /** Returns the response body; non-2xx bodies are returned too (they may carry a code). */
    String exchange(String method, String url, String authorization, String jsonBody)
        throws IOException;
  }

  /** The cloud answered and refused: nothing was changed. */
  public static final class RejectedException extends IOException {
    public final int code;

    RejectedException(int code, String message) {
      super(message);
      this.code = code;
    }
  }

  private static volatile OkHttpClient shared;
  private final Transport transport;
  private volatile TokenSource tokens;

  public QuecPaas(TokenSource tokens) {
    this(tokens, okhttp());
  }

  public QuecPaas(TokenSource tokens, Transport transport) {
    if (tokens == null) throw new IllegalArgumentException("Invalid account session");
    this.tokens = tokens;
    this.transport = transport;
  }

  private static OkHttpClient http() {
    OkHttpClient c = shared;
    if (c == null) {
      synchronized (QuecPaas.class) {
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
    final MediaType json = MediaType.get("application/json; charset=utf-8");
    return (method, url, auth, body) -> {
      Request.Builder b =
          new Request.Builder()
              .url(url)
              .header("Authorization", auth)
              .header("Accept", "application/json")
              .header("X-Q-Language", "EN")
              .header("quec-random-url", java.util.UUID.randomUUID().toString());
      b.method(method, body == null ? null : RequestBody.create(body, json));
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

  /**
   * One request. {@code read} = safe to repeat (renew + retry once on 5032); writes report a
   * session problem as {@link TokenSource.SessionExpiredException} without replaying.
   */
  public JSONObject call(String method, String url, String body, boolean read, String what)
      throws IOException {
    TokenSource source = tokens;
    if (source == null) throw new IOException("Session closed");
    String auth = source.current();
    for (int attempt = 0; ; attempt++) {
      if (auth == null) throw new TokenSource.SessionExpiredException(false);
      TokenSource.validate(auth);
      JSONObject r;
      try {
        r = new JSONObject(transport.exchange(method, url, auth, body));
      } catch (JSONException e) {
        throw new IOException(
            read
                ? "Coolhome sent an unreadable reply"
                : "Coolhome sent an unreadable reply. The change may have been saved; check the "
                    + what
                    + " list.");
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
        throw new RejectedException(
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
