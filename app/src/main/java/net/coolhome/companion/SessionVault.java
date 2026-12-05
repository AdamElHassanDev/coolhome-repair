package net.coolhome.companion;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores one account's session (access + refresh token and their expiry times), encrypted with an
 * app-private Android Keystore key per namespace. Passwords never enter this class. Invalid
 * ciphertext or keys fail closed. {@link #save}/{@link #load} keep the original access-token-only
 * entry, read once to migrate sessions from before refresh support.
 */
public final class SessionVault {
  private static final String PROVIDER = "AndroidKeyStore", TRANSFORMATION = "AES/GCM/NoPadding";
  private static final String ENTRY = "encrypted_access_token";
  private static final String SESSION_ENTRY = "encrypted_session_v2";
  private static final int MAX_SESSION = 40000;
  private final SharedPreferences preferences;
  private final String alias;
  private final byte[] associatedData;

  public SessionVault(Context context) {
    this(context, "account");
  }

  /**
   * Isolated namespace for deterministic instrumentation; never test against the real account
   * vault.
   */
  SessionVault(Context context, String namespace) {
    if (context == null || namespace == null || !namespace.matches("[a-zA-Z0-9_-]{1,64}"))
      throw new IllegalArgumentException("Invalid session storage context");
    Context app = context.getApplicationContext();
    if (app == null) app = context;
    preferences = app.getSharedPreferences("coolhome_session_" + namespace, Context.MODE_PRIVATE);
    alias = app.getPackageName() + ".session." + namespace + ".aes.v1";
    associatedData =
        ("coolhome-session-v1:" + app.getPackageName() + ":" + namespace)
            .getBytes(StandardCharsets.UTF_8);
  }

  static void validateToken(String token) {
    if (token == null
        || token.trim().isEmpty()
        || token.length() > 16384
        || token.indexOf('\r') >= 0
        || token.indexOf('\n') >= 0)
      throw new IllegalArgumentException("Missing or invalid account session");
  }

  public synchronized void save(String token) throws IOException {
    validateToken(token);
    write(ENTRY, token.getBytes(StandardCharsets.UTF_8));
  }

  /** Saves the full session; the refresh token may be empty when the cloud gave none. */
  public synchronized void saveSession(QuecAuthClient.Session session) throws IOException {
    if (session == null) throw new IOException("Missing account session");
    validateToken(session.accessToken);
    if (!session.refreshToken.isEmpty()) validateToken(session.refreshToken);
    byte[] plain;
    try {
      plain =
          new org.json.JSONObject()
              .put("a", session.accessToken)
              .put("r", session.refreshToken)
              .put("ae", session.accessExpiresAt)
              .put("re", session.refreshExpiresAt)
              .toString()
              .getBytes(StandardCharsets.UTF_8);
    } catch (org.json.JSONException e) {
      throw new IOException("Secure account session could not be saved");
    }
    if (plain.length > MAX_SESSION) throw new IOException("Account session is too large");
    write(SESSION_ENTRY, plain);
  }

  /** The saved session, or null. Falls back to a legacy access-token-only entry if that's all. */
  public synchronized QuecAuthClient.Session loadSession() {
    byte[] plain = read(SESSION_ENTRY);
    if (plain != null) {
      try {
        org.json.JSONObject o = new org.json.JSONObject(new String(plain, StandardCharsets.UTF_8));
        String access = o.getString("a"), refresh = o.optString("r", "");
        validateToken(access);
        if (!refresh.isEmpty()) validateToken(refresh);
        return new QuecAuthClient.Session(
            access, refresh, o.optLong("ae", 0), o.optLong("re", 0));
      } catch (Exception e) {
        clear();
        return null;
      } finally {
        Arrays.fill(plain, (byte) 0);
      }
    }
    String legacy = load();
    return legacy == null ? null : new QuecAuthClient.Session(legacy, "", 0, 0);
  }

  private void write(String entry, byte[] plain) throws IOException {
    try {
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.ENCRYPT_MODE, key(true));
      cipher.updateAAD(associatedData);
      byte[] encrypted = cipher.doFinal(plain);
      byte[] iv = cipher.getIV();
      if (iv == null || iv.length != 12)
        throw new GeneralSecurityException("Invalid session nonce");
      String blob =
          "v1."
              + Base64.encodeToString(iv, Base64.NO_WRAP)
              + "."
              + Base64.encodeToString(encrypted, Base64.NO_WRAP);
      if (!preferences.edit().putString(entry, blob).commit()) {
        clear();
        throw new IOException("Secure account session could not be saved");
      }
    } catch (GeneralSecurityException | RuntimeException e) {
      clear();
      throw new IOException("Secure account session could not be saved", e);
    } finally {
      Arrays.fill(plain, (byte) 0);
    }
  }

  /** No token is returned unless integrity, app binding and token validation all succeed. */
  public synchronized String load() {
    byte[] plain = read(ENTRY);
    if (plain == null) return null;
    try {
      String token = new String(plain, StandardCharsets.UTF_8);
      validateToken(token);
      return token;
    } catch (RuntimeException e) {
      clear();
      return null;
    } finally {
      Arrays.fill(plain, (byte) 0);
    }
  }

  private byte[] read(String entry) {
    try {
      String blob = preferences.getString(entry, null);
      if (blob == null) return null;
      if (blob.length() > 90000) throw new GeneralSecurityException("Invalid encrypted session");
      String[] parts = blob.split("\\.", -1);
      if (parts.length != 3 || !parts[0].equals("v1"))
        throw new GeneralSecurityException("Invalid encrypted session");
      byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP),
          encrypted = Base64.decode(parts[2], Base64.NO_WRAP);
      if (iv.length != 12 || encrypted.length < 16 || encrypted.length > 65552)
        throw new GeneralSecurityException("Invalid encrypted session");
      SecretKey secret = key(false);
      if (secret == null) throw new GeneralSecurityException("Session key unavailable");
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.DECRYPT_MODE, secret, new GCMParameterSpec(128, iv));
      cipher.updateAAD(associatedData);
      return cipher.doFinal(encrypted);
    } catch (GeneralSecurityException | IOException | RuntimeException e) {
      clear();
      return null;
    }
  }

  /** Sign-out also removes the encryption key, invalidating any old ciphertext left on disk. */
  public synchronized void clear() {
    preferences.edit().remove(ENTRY).remove(SESSION_ENTRY).commit();
    try {
      KeyStore ks = KeyStore.getInstance(PROVIDER);
      ks.load(null);
      if (ks.containsAlias(alias)) ks.deleteEntry(alias);
    } catch (GeneralSecurityException | IOException | RuntimeException ignored) {
      /* No token or exception details are logged. */
    }
  }

  private SecretKey key(boolean create) throws GeneralSecurityException, IOException {
    KeyStore ks = KeyStore.getInstance(PROVIDER);
    ks.load(null);
    if (ks.containsAlias(alias)) {
      KeyStore.Entry entry = ks.getEntry(alias, null);
      if (!(entry instanceof KeyStore.SecretKeyEntry))
        throw new GeneralSecurityException("Invalid session key");
      return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
    }
    if (!create) return null;
    KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
    generator.init(
        new KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setKeySize(256)
            .build());
    return generator.generateKey();
  }
}
