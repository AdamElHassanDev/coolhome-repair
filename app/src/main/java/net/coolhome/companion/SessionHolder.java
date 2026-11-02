package net.coolhome.companion;

import android.content.Context;
import java.io.IOException;

/** Process cache backed by authenticated Android Keystore encryption. Never stores a password. */
public final class SessionHolder {
  private static String accessToken;
  private static SessionVault vault;
  private static boolean initialized;

  private SessionHolder() {}

  public static synchronized void init(Context context) {
    if (initialized) return;
    vault = new SessionVault(context);
    accessToken = vault.load();
    initialized = true;
  }

  /** Call only after normal account authentication returned a validated access token. */
  public static synchronized void set(String token) {
    SessionVault.validateToken(token);
    if (!initialized || vault == null)
      throw new IllegalStateException(
          "Secure account session storage is unavailable. Restart the app and sign in again.");
    try {
      vault.save(token);
      accessToken = token;
    } catch (IOException e) {
      accessToken = null;
      vault.clear();
      throw new IllegalStateException(
          "Your account signed in, but secure session storage was unavailable. Please sign in"
              + " again.");
    }
  }

  public static synchronized String getToken() {
    return accessToken;
  }

  public static synchronized boolean hasSession() {
    return accessToken != null;
  }

  public static synchronized void clear() {
    accessToken = null;
    if (vault != null) vault.clear();
  }
}
