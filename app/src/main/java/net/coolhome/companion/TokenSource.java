package net.coolhome.companion;

import java.io.IOException;
import org.json.JSONObject;

/**
 * Where a cloud client gets its access token. The account-backed source renews the token before it
 * expires and after the cloud reports it expired, so long-lived clients never hold a stale one.
 */
public interface TokenSource {
  /** Cloud envelope code for an expired access token; the official app refreshes and retries. */
  int EXPIRED = 5032;

  /** Cloud envelope code for a revoked session; only a new sign-in helps. */
  int INVALID = 5106;

  /** The access token to send now, renewing first if it's about to expire. Null once signed out. */
  String current() throws IOException;

  /**
   * The cloud rejected {@code rejected} as expired. Returns the token to retry with (renewed, or
   * already renewed by another request), or null when the session has ended. Throws when renewal
   * failed for now (e.g. no network) and the session is kept.
   */
  String renew(String rejected) throws IOException;

  /** The cloud reported the session as revoked. */
  void invalidated(String rejected);

  /**
   * A non-HTTP channel (MQTT) refused {@code rejected} without saying why. Check the session with
   * an ordinary request, renewing it if the cloud says it expired. Returns the token to use next.
   */
  default String revalidate(String rejected) throws IOException {
    return current();
  }

  /** A source that never changes, for tests and the legacy screens. */
  static TokenSource fixed(String token) {
    validate(token);
    final String t = token.trim();
    return new TokenSource() {
      @Override
      public String current() {
        return t;
      }

      @Override
      public String renew(String rejected) {
        return null;
      }

      @Override
      public void invalidated(String rejected) {}
    };
  }

  static String validate(String token) {
    if (token == null
        || token.trim().isEmpty()
        || token.length() > 16384
        || token.indexOf('\r') >= 0
        || token.indexOf('\n') >= 0)
      throw new IllegalArgumentException("A valid account access token is required");
    return token;
  }

  /** Returns {@link #EXPIRED} or {@link #INVALID} when the envelope reports a session problem. */
  static int sessionCode(JSONObject envelope) {
    Object code = envelope == null ? null : envelope.opt("code");
    if (!(code instanceof Number)) return 0;
    double c = ((Number) code).doubleValue();
    return c == EXPIRED ? EXPIRED : c == INVALID ? INVALID : 0;
  }

  /**
   * For requests that must not be replayed: renew or invalidate as the code says, then report that
   * the cloud refused the request because of the session (so nothing was applied).
   */
  static SessionExpiredException rejectedWrite(TokenSource tokens, String used, int code) {
    boolean renewed = false;
    if (tokens != null) {
      if (code == EXPIRED) {
        try {
          String next = tokens.renew(used);
          renewed = next != null && !next.equals(used);
        } catch (IOException e) {
          return SessionExpiredException.renewalFailed();
        }
      } else tokens.invalidated(used);
    }
    return new SessionExpiredException(renewed);
  }

  /**
   * The envelope of a non-2xx reply, if it has one. The official interceptor checks the code in
   * every reply body regardless of HTTP status, so 5032/5106 can arrive this way too.
   */
  static JSONObject errorEnvelope(java.net.HttpURLConnection c) {
    try (java.io.InputStream in = c.getErrorStream()) {
      if (in == null) return null;
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      byte[] b = new byte[4096];
      int n;
      while ((n = in.read(b)) != -1) {
        if (out.size() + n > 64 * 1024) return null;
        out.write(b, 0, n);
      }
      return new JSONObject(new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));
    } catch (Exception e) {
      return null;
    }
  }

  /** The cloud refused a request because the session expired or was revoked. */
  final class SessionExpiredException extends IOException {
    /** True when a fresh token is now in place and the same action can simply be tried again. */
    public final boolean renewed;

    /** True when renewal failed for now (network); the account is still signed in. */
    public final boolean transientFailure;

    public SessionExpiredException(boolean renewed) {
      this(
          renewed,
          false,
          renewed
              ? "Session expired. Your sign-in was renewed and nothing was changed. Try again."
              : "Session expired. Sign in again.");
    }

    private SessionExpiredException(boolean renewed, boolean transientFailure, String message) {
      super(message);
      this.renewed = renewed;
      this.transientFailure = transientFailure;
    }

    static SessionExpiredException renewalFailed() {
      return new SessionExpiredException(
          false,
          true,
          "Session expired and couldn't be renewed right now. Nothing was changed. Check your"
              + " connection and try again.");
    }
  }
}
