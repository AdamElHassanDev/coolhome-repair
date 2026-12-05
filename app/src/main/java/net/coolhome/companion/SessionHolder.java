package net.coolhome.companion;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Saved Coolhome accounts and their sessions. Each account's session lives in its own Keystore
 * vault; the index (ids, emails, which one is active) holds no secrets. Never stores a password.
 *
 * <p>Sessions are renewed like the official app (V1.2.5 QuecTokenManager): with the refresh token,
 * after the cloud reports the access token expired (5032), and also shortly before the expiry time
 * the cloud gave. If the refresh token itself is refused the account stays listed but signed out.
 */
public final class SessionHolder {
  /** One saved account. {@code email} is empty only for a session migrated from before accounts. */
  public static final class Account {
    public final String id, email;
    public final boolean signedIn;

    Account(String id, String email, boolean signedIn) {
      this.id = id;
      this.email = email;
      this.signedIn = signedIn;
    }

    @Override
    public String toString() {
      return "Saved account";
    }
  }

  public interface Listener {
    /** The account list, the active account or a sign-in state changed. Any thread. */
    void accountsChanged();

    /** The account's session ended (refresh refused or revoked); it needs a new sign-in. */
    void sessionEnded(String accountId);
  }

  /** Account id for a session saved before multiple accounts existed. */
  public static final String LEGACY_ID = "legacy";

  /**
   * Early renewal window, from the official QuecTokenManager.checkTokenValid: renew only while
   * 0 < (expirationTime - now) < 300 s. Past expiry, the cloud's 5032 drives renewal instead.
   */
  private static final long RENEW_EARLY_SECONDS = 300;

  /** After a failed early renewal, wait this long before trying early again. */
  private static final long EARLY_RETRY_MS = 10 * 60 * 1000;

  private static final Map<String, Long> earlyBlockedUntil = new HashMap<>();

  private static Context app;
  private static SharedPreferences index;
  private static boolean initialized;
  private static final List<Account> accounts = new ArrayList<>();
  private static String activeId;
  private static final Map<String, QuecAuthClient.Session> sessions = new HashMap<>();
  private static final Map<String, Object> refreshLocks = new HashMap<>();
  private static volatile Listener listener;
  private static boolean testOverride;
  private static String testToken;

  private SessionHolder() {}

  public static synchronized void init(Context context) {
    if (initialized) return;
    app = context.getApplicationContext() == null ? context : context.getApplicationContext();
    index = app.getSharedPreferences("coolhome_accounts", Context.MODE_PRIVATE);
    readIndex();
    migrateLegacy();
    for (Account a : new ArrayList<>(accounts)) {
      QuecAuthClient.Session s = vault(a.id).loadSession();
      if (s != null) sessions.put(a.id, s);
    }
    refreshAccountFlags();
    if (activeId != null && find(activeId) == null) activeId = null;
    if (activeId == null && !accounts.isEmpty()) activeId = accounts.get(0).id;
    writeIndex();
    initialized = true;
  }

  public static void setListener(Listener l) {
    listener = l;
  }

  // ---- Accounts ----

  public static synchronized List<Account> accounts() {
    return Collections.unmodifiableList(new ArrayList<>(accounts));
  }

  public static synchronized String activeId() {
    return activeId;
  }

  public static synchronized Account active() {
    return activeId == null ? null : find(activeId);
  }

  /** Makes a saved account active (it may be signed out; then it needs a sign-in). */
  public static void setActive(String id) {
    synchronized (SessionHolder.class) {
      if (find(id) == null || id.equals(activeId)) return;
      activeId = id;
      writeIndex();
    }
    notifyChanged();
  }

  /** Stable, non-reversible id for an email (also names its vault and data folder). */
  public static String idFor(String email) {
    try {
      byte[] h =
          MessageDigest.getInstance("SHA-256")
              .digest(email.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
      StringBuilder s = new StringBuilder();
      for (int i = 0; i < 12; i++) s.append(String.format(Locale.ROOT, "%02x", h[i] & 255));
      return s.toString();
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Saves a fresh sign-in and makes it the active account. Signing in again with a saved email
   * replaces that entry. Returns the account id.
   */
  public static String signIn(String email, QuecAuthClient.Session session) {
    SessionVault.validateToken(session == null ? null : session.accessToken);
    String id = idFor(email);
    synchronized (SessionHolder.class) {
      if (!initialized)
        throw new IllegalStateException(
            "Secure account session storage is unavailable. Restart the app and sign in again.");
      // Never take an account's refresh lock while holding this class lock (refresh does the
      // reverse); an in-flight refresh notices the replaced session and drops its result.
      try {
        vault(id).saveSession(session);
      } catch (IOException e) {
        vault(id).clear();
        sessions.remove(id);
        throw new IllegalStateException(
            "Your account signed in, but secure session storage was unavailable. Please sign"
                + " in again.");
      }
      sessions.put(id, session);
      Account existing = find(id);
      Account next = new Account(id, email.trim(), true);
      if (existing == null) accounts.add(next);
      else accounts.set(accounts.indexOf(existing), next);
      activeId = id;
      writeIndex();
    }
    notifyChanged();
    return id;
  }

  /**
   * Gives the migrated legacy account its email (looked up with its own session) so it becomes a
   * normal account. Returns the new id, or null if nothing was migrated.
   */
  public static String adoptLegacy(String email) {
    if (email == null || email.trim().isEmpty()) return null;
    String id = idFor(email);
    synchronized (SessionHolder.class) {
      Account legacy = find(LEGACY_ID);
      if (legacy == null) return null;
      QuecAuthClient.Session s = sessions.get(LEGACY_ID);
      boolean wasActive = LEGACY_ID.equals(activeId);
      if (find(id) == null && s != null) {
        try {
          vault(id).saveSession(s);
          sessions.put(id, s);
          accounts.set(accounts.indexOf(legacy), new Account(id, email.trim(), true));
        } catch (IOException e) {
          return null;
        }
      } else accounts.remove(legacy);
      sessions.remove(LEGACY_ID);
      vault(LEGACY_ID).clear();
      if (wasActive) activeId = id;
      writeIndex();
    }
    notifyChanged();
    return id;
  }

  /** Forgets an account and its session. The next saved account (if any) becomes active. */
  public static void remove(String id) {
    synchronized (SessionHolder.class) {
      Account a = find(id);
      if (a == null) return;
      sessions.remove(id);
      vault(id).clear();
      accounts.remove(a);
      if (id.equals(activeId)) activeId = accounts.isEmpty() ? null : accounts.get(0).id;
      writeIndex();
    }
    notifyChanged();
  }

  // ---- Tokens ----

  /** Token source bound to one account, so a switch never sends one account's token for another. */
  public static TokenSource tokens(final String accountId) {
    return new TokenSource() {
      @Override
      public String current() throws IOException {
        return currentToken(accountId);
      }

      @Override
      public String renew(String rejected) throws IOException {
        return SessionHolder.renew(accountId, rejected);
      }

      @Override
      public void invalidated(String rejected) {
        end(accountId, rejected);
      }

      @Override
      public String revalidate(String rejected) throws IOException {
        String now = access(accountId);
        if (now == null || !now.equals(rejected)) return now;
        // Like the official app after an MQTT token error: one ordinary call renews on 5032.
        try (QuecReadClient probe = new QuecReadClient(this)) {
          probe.userInfo();
        } catch (TokenSource.SessionExpiredException e) {
          if (!e.transientFailure) return null;
        } catch (IOException ignored) {
          /* Network trouble: keep the token and let the reconnect try again. */
        }
        return access(accountId);
      }
    };
  }

  private static String currentToken(String id) {
    QuecAuthClient.Session s = session(id);
    if (s == null) return null;
    long left = s.accessExpiresAt - System.currentTimeMillis() / 1000;
    boolean due =
        s.accessExpiresAt > 0
            && !s.refreshToken.isEmpty()
            && left > 0
            && left < RENEW_EARLY_SECONDS
            && earlyAllowed(id)
            && Looper.myLooper() != Looper.getMainLooper();
    if (due) {
      try {
        String renewed = renewIfStill(id, s.accessToken, false);
        if (renewed != null) return renewed;
      } catch (IOException e) {
        /* Early renewal is best effort; the current token is still valid for a few minutes. */
      }
    }
    return access(id);
  }

  private static synchronized boolean earlyAllowed(String id) {
    Long until = earlyBlockedUntil.get(id);
    return until == null || System.currentTimeMillis() >= until;
  }

  private static synchronized void blockEarly(String id) {
    earlyBlockedUntil.put(id, System.currentTimeMillis() + EARLY_RETRY_MS);
  }

  private static String renew(String id, String rejected) throws IOException {
    if (Looper.myLooper() == Looper.getMainLooper())
      throw new IOException("Session renewal must not run on the main thread");
    return renewIfStill(id, rejected, true);
  }

  /**
   * Single-flight per account: if another request already renewed the token, returns the newer one
   * without calling the cloud again. Returns null when the session has ended (it then needs a new
   * sign-in) and throws when renewal failed for now (network), leaving the session in place.
   *
   * <p>{@code rejectedByCloud} is false for the early, pre-expiry renewal: that path never ends a
   * session — whatever it hits, it backs off and leaves the decision to the cloud's 5032.
   */
  private static String renewIfStill(String id, String expected, boolean rejectedByCloud)
      throws IOException {
    synchronized (lock(id)) {
      QuecAuthClient.Session s = session(id);
      if (s == null) return null;
      if (!s.accessToken.equals(expected)) return s.accessToken;
      if (s.refreshToken.isEmpty()) {
        // Sessions from before refresh support: the cloud rejected the token, nothing can renew it.
        if (rejectedByCloud) end(id, expected);
        return null;
      }
      QuecAuthClient.Session next;
      try (QuecAuthClient auth = new QuecAuthClient(app)) {
        next = auth.refresh(s.refreshToken);
      } catch (QuecAuthClient.RefreshRejectedException e) {
        if (!rejectedByCloud) {
          blockEarly(id);
          return null;
        }
        end(id, expected);
        return null;
      } catch (IOException e) {
        if (!rejectedByCloud) blockEarly(id);
        throw new IOException(
            "Couldn't renew your Coolhome sign-in right now. Check your connection and try again.",
            e);
      }
      QuecAuthClient.Session merged =
          new QuecAuthClient.Session(
              next.accessToken,
              next.refreshToken,
              next.accessExpiresAt,
              next.refreshToken.equals(s.refreshToken) && next.refreshExpiresAt == 0
                  ? s.refreshExpiresAt
                  : next.refreshExpiresAt);
      synchronized (SessionHolder.class) {
        // Dropped if the account was removed or signed out while the refresh was in flight.
        if (find(id) == null || sessions.get(id) != s) return access(id);
        earlyBlockedUntil.remove(id);
        try {
          vault(id).saveSession(merged);
        } catch (IOException e) {
          // Keep it in memory for this run; the old refresh token on disk is likely spent.
        }
        sessions.put(id, merged);
      }
      return merged.accessToken;
    }
  }

  /** Ends the session (keeps the account listed) unless it was already replaced. */
  private static void end(String id, String token) {
    boolean ended = false;
    synchronized (SessionHolder.class) {
      QuecAuthClient.Session s = sessions.get(id);
      if (s != null && (token == null || s.accessToken.equals(token))) {
        sessions.remove(id);
        vault(id).clear();
        refreshAccountFlags();
        writeIndex();
        ended = true;
      }
    }
    if (ended) {
      Listener l = listener;
      if (l != null) l.sessionEnded(id);
      notifyChanged();
    }
  }

  private static synchronized QuecAuthClient.Session session(String id) {
    return id == null ? null : sessions.get(id);
  }

  private static synchronized String access(String id) {
    QuecAuthClient.Session s = sessions.get(id);
    return s == null ? null : s.accessToken;
  }

  private static synchronized Object lock(String id) {
    Object l = refreshLocks.get(id);
    if (l == null) refreshLocks.put(id, l = new Object());
    return l;
  }

  // ---- Original single-session API (older screens and tests use these) ----

  /** The active account's access token as stored (no renewal; safe on the main thread). */
  public static synchronized String getToken() {
    if (testOverride) return testToken;
    return access(activeId);
  }

  public static synchronized boolean hasSession() {
    return getToken() != null;
  }

  /** Signs the active account out and forgets it. */
  public static void clear() {
    String id = activeId();
    if (id != null) remove(id);
  }

  /** Tests only: pretend the active account has {@code token} (null = signed out). */
  static synchronized void overrideForTest(boolean enabled, String token) {
    testOverride = enabled;
    testToken = token;
  }

  // ---- Storage ----

  private static SessionVault vault(String id) {
    return new SessionVault(app, "acct_" + id);
  }

  /** Moves a session saved by the single-account version into a "legacy" account. */
  private static void migrateLegacy() {
    SessionVault old = new SessionVault(app);
    QuecAuthClient.Session s = old.loadSession();
    if (s == null) return;
    if (accounts.isEmpty()) {
      try {
        vault(LEGACY_ID).saveSession(s);
        accounts.add(new Account(LEGACY_ID, "", true));
        activeId = LEGACY_ID;
      } catch (IOException e) {
        return; // Keep the old entry so the next start can try again.
      }
    }
    old.clear();
  }

  private static void readIndex() {
    accounts.clear();
    activeId = null;
    try {
      JSONObject o = new JSONObject(index.getString("index", "{}"));
      JSONArray list = o.optJSONArray("accounts");
      if (list != null)
        for (int i = 0; i < list.length(); i++) {
          JSONObject a = list.optJSONObject(i);
          if (a == null) continue;
          String id = a.optString("id");
          if (!id.matches("[a-z0-9]{1,48}") || find(id) != null) continue;
          accounts.add(new Account(id, a.optString("email", ""), false));
        }
      String active = o.optString("active", "");
      activeId = active.isEmpty() ? null : active;
    } catch (org.json.JSONException e) {
      accounts.clear();
    }
  }

  private static void writeIndex() {
    try {
      JSONArray list = new JSONArray();
      for (Account a : accounts) list.put(new JSONObject().put("id", a.id).put("email", a.email));
      JSONObject o = new JSONObject().put("accounts", list);
      if (activeId != null) o.put("active", activeId);
      index.edit().putString("index", o.toString()).commit();
    } catch (org.json.JSONException ignored) {
      /* Unreachable for plain strings. */
    }
  }

  private static void refreshAccountFlags() {
    for (int i = 0; i < accounts.size(); i++) {
      Account a = accounts.get(i);
      boolean on = sessions.containsKey(a.id);
      if (a.signedIn != on) accounts.set(i, new Account(a.id, a.email, on));
    }
  }

  private static Account find(String id) {
    for (Account a : accounts) if (a.id.equals(id)) return a;
    return null;
  }

  private static void notifyChanged() {
    synchronized (SessionHolder.class) {
      refreshAccountFlags();
    }
    Listener l = listener;
    if (l != null) l.accountsChanged();
  }
}
