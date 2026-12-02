package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Vault logic on the JVM: a software AES-GCM stands in for the Keystore. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SecureKeyStoreTest {

    /** AES/GCM/NoPadding with a software key; blob = 12-byte IV + ciphertext and tag. */
    static final class FakeCrypto implements SecureKeyStore.Crypto {
        private final SecretKeySpec key = new SecretKeySpec(new byte[32], "AES");
        private final SecureRandom random = new SecureRandom();

        @Override
        public byte[] encrypt(byte[] plain) throws GeneralSecurityException {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain);
            byte[] blob = new byte[12 + ct.length];
            System.arraycopy(iv, 0, blob, 0, 12);
            System.arraycopy(ct, 0, blob, 12, ct.length);
            return blob;
        }

        @Override
        public byte[] decrypt(byte[] blob) throws GeneralSecurityException {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOfRange(blob, 0, 12)));
            return c.doFinal(blob, 12, blob.length - 12);
        }
    }

    /** Decrypt always fails with a bad tag, as a lost Keystore key does. */
    static final class BrokenCrypto implements SecureKeyStore.Crypto {
        @Override
        public byte[] encrypt(byte[] plain) {
            return plain;
        }

        @Override
        public byte[] decrypt(byte[] blob) throws GeneralSecurityException {
            throw new AEADBadTagException("tag mismatch");
        }
    }

    /** The Keystore is unusable: both directions throw. */
    static final class UnavailableCrypto implements SecureKeyStore.Crypto {
        @Override
        public byte[] encrypt(byte[] plain) throws GeneralSecurityException {
            throw new GeneralSecurityException("no keystore");
        }

        @Override
        public byte[] decrypt(byte[] blob) throws GeneralSecurityException {
            throw new GeneralSecurityException("no keystore");
        }
    }

    private Context ctx;
    private SharedPreferences defaults;
    private SharedPreferences raw;

    @Before
    public void setUp() {
        ctx = ApplicationProvider.getApplicationContext();
        SecureKeyStore.installCryptoForTest(new FakeCrypto());
        defaults = PreferenceManager.getDefaultSharedPreferences(ctx);
        // The application's own start already ran the migration and set the flag; start clean.
        defaults.edit().clear().commit();
        raw = ctx.getSharedPreferences(SecureKeyStore.FILE, Context.MODE_PRIVATE);
        raw.edit().clear().commit();
    }

    @After
    public void tearDown() {
        SecureKeyStore.installCryptoForTest(null);
    }

    @Test
    public void write_thenRead_roundTrips() {
        SecureKeyStore s = SecureKeyStore.forTest(ctx, new FakeCrypto());
        assertTrue(s.write("openai_API_key", "sk-abc"));
        assertEquals("sk-abc", s.read("openai_API_key"));
        assertTrue(s.has("openai_API_key"));
    }

    @Test
    public void write_trimsValue() {
        SecureKeyStore s = SecureKeyStore.forTest(ctx, new FakeCrypto());
        s.write("openai_API_key", "  sk-abc\n");
        assertEquals("sk-abc", s.read("openai_API_key"));
    }

    @Test
    public void write_blank_removes() {
        SecureKeyStore s = SecureKeyStore.forTest(ctx, new FakeCrypto());
        s.write("openai_API_key", "sk");
        assertTrue(s.write("openai_API_key", "   "));
        assertFalse(s.has("openai_API_key"));
        assertEquals("", s.read("openai_API_key"));
    }

    @Test
    public void stored_isNotPlaintext() {
        SecureKeyStore s = SecureKeyStore.forTest(ctx, new FakeCrypto());
        s.write("openai_API_key", "sk-abc");
        String stored = raw.getString("openai_API_key", null);
        assertNotNull(stored);
        assertFalse(stored.contains("sk-abc"));
    }

    @Test
    public void read_undecryptableEntry_returnsEmptyAndDeletes() {
        SecureKeyStore.forTest(ctx, new FakeCrypto()).write("openai_API_key", "sk-abc");
        assertNotNull(raw.getString("openai_API_key", null));
        SecureKeyStore broken = SecureKeyStore.forTest(ctx, new BrokenCrypto());
        assertEquals("", broken.read("openai_API_key"));
        assertNull(raw.getString("openai_API_key", null));
    }

    @Test
    public void migration_movesPlainKeysAndWipesThem() {
        defaults.edit().putString("openai_API_key", "sk-1").putString("gemini_API_key", "g-2").commit();
        SecureKeyStore s = SecureKeyStore.forTest(ctx, new FakeCrypto());
        assertEquals("sk-1", s.read("openai_API_key"));
        assertEquals("g-2", s.read("gemini_API_key"));
        assertFalse(defaults.contains("openai_API_key"));
        assertFalse(defaults.contains("gemini_API_key"));
        assertTrue(defaults.getBoolean("secure_keys_migrated", false));
    }

    @Test
    public void migration_keepsPlainKeyWhenWriteFails() {
        defaults.edit().putString("openai_API_key", "sk-1").commit();
        SecureKeyStore.forTest(ctx, new UnavailableCrypto());
        assertEquals("sk-1", defaults.getString("openai_API_key", ""));
        assertFalse(defaults.getBoolean("secure_keys_migrated", false));
    }

    @Test
    public void migration_runsOnce() {
        defaults.edit().putString("openai_API_key", "sk-1").commit();
        SecureKeyStore.forTest(ctx, new FakeCrypto());
        defaults.edit().putString("openai_API_key", "sk-late").commit();
        SecureKeyStore.forTest(ctx, new FakeCrypto());
        assertEquals("sk-late", defaults.getString("openai_API_key", ""));
    }

    @Test
    public void keystoreUnavailable_neverPlaintext() {
        SecureKeyStore s = SecureKeyStore.forTest(ctx, new UnavailableCrypto());
        assertFalse(s.write("openai_API_key", "sk-abc"));
        assertEquals("", s.read("openai_API_key"));
        assertFalse(raw.contains("openai_API_key"));
        assertFalse(defaults.contains("openai_API_key"));
        assertFalse(raw.getAll().toString().contains("sk-abc"));
        assertFalse(defaults.getAll().toString().contains("sk-abc"));
    }

    @Test
    public void get_usesInstalledCrypto() {
        SecureKeyStore.installCryptoForTest(new FakeCrypto());
        assertTrue(SecureKeyStore.get(ctx).write("openai_API_key", "k"));
        assertEquals("k", SecureKeyStore.get(ctx).read("openai_API_key"));
    }
}
