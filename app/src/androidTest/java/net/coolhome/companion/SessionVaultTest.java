package net.coolhome.companion;

import android.content.Context;
import android.content.SharedPreferences;
import android.test.AndroidTestCase;
import java.security.KeyStore;
import java.util.Map;

/** Isolated Keystore namespace; never reads, writes or clears the real user's account session. */
@SuppressWarnings("deprecation")
public final class SessionVaultTest extends AndroidTestCase {
  private static final String NS = "instrumentation_vault_only";
  private static final String TOKEN = "test-only-access-token-not-an-account-credential";
  private SessionVault vault;
  private SharedPreferences prefs;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    vault = new SessionVault(getContext(), NS);
    vault.clear();
    prefs = getContext().getSharedPreferences("coolhome_session_" + NS, Context.MODE_PRIVATE);
  }

  @Override
  protected void tearDown() throws Exception {
    vault.clear();
    super.tearDown();
  }

  public void testEncryptedRoundTripAcrossVaultRecreation() throws Exception {
    vault.save(TOKEN);
    assertEquals(TOKEN, new SessionVault(getContext(), NS).load());
  }

  public void testPreferencesNeverContainPlaintextTokenOrPassword() throws Exception {
    vault.save(TOKEN);
    Map<String, ?> stored = prefs.getAll();
    assertEquals(1, stored.size());
    String blob = (String) stored.get("encrypted_access_token");
    assertNotNull(blob);
    assertTrue(blob.startsWith("v1."));
    assertFalse(blob.contains(TOKEN));
    assertFalse(stored.containsKey("password"));
    assertFalse(stored.containsKey("refreshToken"));
  }

  public void testEachEncryptionHasFreshNonce() throws Exception {
    vault.save(TOKEN);
    String a = prefs.getString("encrypted_access_token", null);
    vault.save(TOKEN);
    String b = prefs.getString("encrypted_access_token", null);
    assertFalse(a.equals(b));
    assertEquals(TOKEN, vault.load());
  }

  public void testCorruptedCiphertextFailsClosedAndIsDeleted() throws Exception {
    vault.save(TOKEN);
    String blob = prefs.getString("encrypted_access_token", null);
    String[] parts = blob.split("\\.");
    char first = parts[2].charAt(0);
    parts[2] = (first == 'A' ? 'B' : 'A') + parts[2].substring(1);
    assertTrue(
        prefs
            .edit()
            .putString("encrypted_access_token", parts[0] + "." + parts[1] + "." + parts[2])
            .commit());
    assertNull(vault.load());
    assertFalse(prefs.contains("encrypted_access_token"));
  }

  public void testMissingKeyFailsClosedWithoutGeneratingReplacement() throws Exception {
    vault.save(TOKEN);
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    String alias = getContext().getPackageName() + ".session." + NS + ".aes.v1";
    ks.deleteEntry(alias);
    assertNull(vault.load());
    assertFalse(prefs.contains("encrypted_access_token"));
    assertFalse(ks.containsAlias(alias));
  }

  public void testSignOutDeletesEncryptedSessionAndKey() throws Exception {
    vault.save(TOKEN);
    vault.clear();
    assertNull(new SessionVault(getContext(), NS).load());
    assertTrue(prefs.getAll().isEmpty());
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    assertFalse(ks.containsAlias(getContext().getPackageName() + ".session." + NS + ".aes.v1"));
  }

  public void testMalformedStorageFailsClosed() throws Exception {
    for (String blob : new String[] {"plaintext", "v2.AA==.AA==", "v1.invalid.invalid", "v1.."}) {
      assertTrue(prefs.edit().putString("encrypted_access_token", blob).commit());
      assertNull(vault.load());
      assertFalse(prefs.contains("encrypted_access_token"));
    }
    assertTrue(prefs.edit().putInt("encrypted_access_token", 42).commit());
    assertNull(vault.load());
    assertFalse(prefs.contains("encrypted_access_token"));
  }

  public void testInvalidTokensAreNeverPersisted() throws Exception {
    for (String token : new String[] {"", " ", "a\r\nb"}) {
      try {
        vault.save(token);
        fail("Expected invalid token rejection");
      } catch (IllegalArgumentException expected) {
      }
      assertTrue(prefs.getAll().isEmpty());
    }
  }
}
