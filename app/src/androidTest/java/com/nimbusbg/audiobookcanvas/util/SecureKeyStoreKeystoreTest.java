package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The key vault's PRODUCTION crypto on a real device: AES-256-GCM under the AndroidKeyStore key
 * ({@link SecureKeyStore}). The JVM tests run on a software key ({@code VaultTestSupport}), so only
 * this test touches the Keystore path.
 *
 * <p><b>It runs inside the app's own data</b> (an instrumented test shares the installed app's
 * files), so it only ever reads, writes and removes ONE test-only name: it never clears the vault
 * file, never touches a real key's entry and never deletes the Keystore alias, any of which would
 * cost the owner their stored keys. The value is a fake key; nothing is logged.</p>
 */
@RunWith(AndroidJUnit4.class)
public class SecureKeyStoreKeystoreTest {

    /** A vault name no real key uses (the real names are {@link SecureKeyStore#KEY_NAMES}). */
    private static final String TEST_NAME = "instrumented_test_only_fake_key";
    /** Not a key of any provider. */
    private static final String FAKE_KEY = "fake-key-for-the-keystore-test-0123456789";

    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;

    private Context ctx;
    private SharedPreferences vaultFile;

    @Before
    public void setUp() {
        ctx = ApplicationProvider.getApplicationContext();
        for (String real : SecureKeyStore.KEY_NAMES) {
            assertNotEquals("the test name must never be a real key's", real, TEST_NAME);
        }
        // Null = the real AndroidKeyStore crypto (and a fresh instance).
        SecureKeyStore.installCryptoForTest(null);
        vaultFile = ctx.getSharedPreferences(SecureKeyStore.FILE, Context.MODE_PRIVATE);
        vaultFile.edit().remove(TEST_NAME).commit();
    }

    @After
    public void tearDown() {
        vaultFile.edit().remove(TEST_NAME).commit();
        SecureKeyStore.installCryptoForTest(null);
    }

    @Test
    public void writeThenRead_throughTheKeystore_storesNoPlaintext() {
        SecureKeyStore vault = SecureKeyStore.get(ctx);

        assertTrue("the Keystore can encrypt on this device", vault.write(TEST_NAME, "  " + FAKE_KEY + "\n"));

        String raw = vaultFile.getString(TEST_NAME, null);
        assertNotNull(raw);
        assertFalse("the stored value is not the key", raw.contains(FAKE_KEY));
        assertNotEquals("nor the key merely Base64-encoded",
                Base64.encodeToString(FAKE_KEY.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP), raw);
        byte[] blob = Base64.decode(raw, Base64.NO_WRAP);
        assertEquals("IV, ciphertext and GCM tag", IV_BYTES + FAKE_KEY.length() + TAG_BYTES, blob.length);
        assertEquals("trimmed and read back", FAKE_KEY, vault.read(TEST_NAME));

        // A new instance reads it too: the key is in AndroidKeyStore, not in this object.
        SecureKeyStore.installCryptoForTest(null);
        assertEquals(FAKE_KEY, SecureKeyStore.get(ctx).read(TEST_NAME));

        SecureKeyStore.get(ctx).remove(TEST_NAME);
        assertFalse(vaultFile.contains(TEST_NAME));
        assertEquals("", SecureKeyStore.get(ctx).read(TEST_NAME));
    }

    /**
     * A stored blob that lost its last bytes (a damaged entry) is still longer than IV + tag, so it is
     * the Keystore's GCM decrypt itself that rejects it, not the length check: it reads as no key and
     * the entry is deleted.
     */
    @Test
    public void truncatedBlob_readsEmptyAndIsDeleted() {
        SecureKeyStore vault = SecureKeyStore.get(ctx);
        assertTrue(vault.write(TEST_NAME, FAKE_KEY));
        byte[] blob = Base64.decode(vaultFile.getString(TEST_NAME, null), Base64.NO_WRAP);
        byte[] cut = Arrays.copyOf(blob, blob.length - 4);
        assertTrue("past the length check", cut.length >= IV_BYTES + TAG_BYTES);
        assertTrue(vaultFile.edit().putString(TEST_NAME, Base64.encodeToString(cut, Base64.NO_WRAP)).commit());

        assertEquals("", vault.read(TEST_NAME));
        assertFalse("the unreadable entry is removed", vaultFile.contains(TEST_NAME));
    }

    /** A blob shorter than IV + tag is refused before the Keystore is asked; same result. */
    @Test
    public void shortBlob_readsEmptyAndIsDeleted() {
        SecureKeyStore vault = SecureKeyStore.get(ctx);
        assertTrue(vaultFile.edit().putString(TEST_NAME,
                Base64.encodeToString(new byte[IV_BYTES + TAG_BYTES - 1], Base64.NO_WRAP)).commit());

        assertEquals("", vault.read(TEST_NAME));
        assertFalse(vaultFile.contains(TEST_NAME));
    }
}
