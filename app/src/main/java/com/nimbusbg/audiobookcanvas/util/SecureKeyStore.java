package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.preference.PreferenceManager;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The vault for every API key the user pastes (OpenAI, OpenRouter, Gemini, Soniox, ElevenLabs).
 *
 * <p>Each value is encrypted with AES-256-GCM under a key that lives in AndroidKeyStore (not
 * bound to user authentication, so background jobs can read it) and stored as Base64 of
 * {@code IV (12 bytes) || ciphertext || tag} in the private preferences file {@link #FILE}.
 *
 * <p>There is NEVER a plaintext fallback: where the Keystore cannot be used (the JVM test host
 * included) a read gives {@code ""} and a write returns false. A stored entry that cannot be
 * decrypted (the Keystore key is lost after a restore or a credential change) reads as
 * {@code ""} and is deleted, so the existing "no key / not validated" paths prompt the user.
 * A key value is never logged and never put in an exception.
 *
 * <p>The first {@link #get(Context)} per process moves any plain key left in the default
 * preferences into the vault (see {@link #migrate()}).
 */
public final class SecureKeyStore {

    private static final String TAG = "SecureKeyStore";

    public static final String FILE = "secure_keys";
    public static final String KEYSTORE_ALIAS = "audiobookcanvas_api_keys_v1";
    public static final String[] KEY_NAMES = {
            "openai_API_key", "openrouter_API_key", "gemini_API_key",
            "soniox_API_key", "elevenlabs_API_key"};

    /** Set in the DEFAULT preferences once every plain key has moved into the vault. */
    static final String MIGRATED_FLAG = "secure_keys_migrated";

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    /** Encrypts and decrypts one value. The blob is the 12-byte IV followed by ciphertext and tag. */
    interface Crypto {
        byte[] encrypt(byte[] plain) throws GeneralSecurityException;

        byte[] decrypt(byte[] blob) throws GeneralSecurityException;
    }

    private static SecureKeyStore instance;
    @Nullable
    private static Crypto installedCrypto;

    private final Context app;
    private final Crypto crypto;
    private final SharedPreferences vault;

    private SecureKeyStore(Context ctx, Crypto crypto) {
        Context appCtx = ctx.getApplicationContext();
        this.app = appCtx != null ? appCtx : ctx;
        this.crypto = crypto;
        this.vault = app.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        migrate();
    }

    /** The process-wide instance. The first call per process runs the migration. */
    public static synchronized SecureKeyStore get(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        Context owner = appCtx != null ? appCtx : ctx;
        if (instance == null || instance.app != owner) {
            instance = new SecureKeyStore(owner,
                    installedCrypto != null ? installedCrypto : new KeystoreCrypto());
        }
        return instance;
    }

    /** A test seam: its own instance with this crypto, not the singleton. */
    static SecureKeyStore forTest(Context ctx, Crypto crypto) {
        return new SecureKeyStore(ctx, crypto);
    }

    /**
     * Replaces the crypto {@link #get(Context)} uses and drops the singleton; null means the real
     * Keystore again. Every Robolectric test that stores or reads a key calls this in setUp and
     * {@code installCryptoForTest(null)} in tearDown.
     */
    @VisibleForTesting
    public static synchronized void installCryptoForTest(@Nullable Crypto crypto) {
        installedCrypto = crypto;
        instance = null;
    }

    /** The value, or {@code ""} when absent or unreadable. */
    public synchronized String read(String name) {
        String stored = vault.getString(name, null);
        if (stored == null) return "";
        try {
            byte[] blob = Base64.decode(stored, Base64.NO_WRAP);
            byte[] plain = crypto.decrypt(blob);
            return new String(plain, StandardCharsets.UTF_8).trim();
        } catch (GeneralSecurityException | RuntimeException e) {
            // Keystore key lost or entry damaged: treat as no key, drop the entry.
            Log.w(TAG, "Unreadable vault entry for " + name + " removed (" + e.getClass().getSimpleName() + ")");
            vault.edit().remove(name).commit();
            return "";
        }
    }

    /**
     * Trims the value and stores it; a null or blank value removes the entry. Returns false when
     * encryption failed (nothing is stored).
     */
    public synchronized boolean write(String name, @Nullable String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            vault.edit().remove(name).commit();
            return true;
        }
        try {
            byte[] blob = crypto.encrypt(trimmed.getBytes(StandardCharsets.UTF_8));
            String encoded = Base64.encodeToString(blob, Base64.NO_WRAP);
            return vault.edit().putString(name, encoded).commit();
        } catch (GeneralSecurityException | RuntimeException e) {
            Log.w(TAG, "Could not store vault entry for " + name + " (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    public synchronized void remove(String name) {
        vault.edit().remove(name).commit();
    }

    /** A non-blank value is stored. */
    public synchronized boolean has(String name) {
        return !read(name).isEmpty();
    }

    /**
     * Moves plain keys out of the default preferences. A plain value is removed only after the
     * vault write succeeded and reads back; the flag is set once every non-blank key has moved,
     * so a failed write is tried again at the next start.
     */
    private synchronized void migrate() {
        SharedPreferences plain = PreferenceManager.getDefaultSharedPreferences(app);
        if (plain.getBoolean(MIGRATED_FLAG, false)) return;
        boolean allMoved = true;
        for (String name : KEY_NAMES) {
            String value;
            try {
                value = plain.getString(name, "");
            } catch (ClassCastException e) {
                continue;
            }
            if (value == null || value.trim().isEmpty()) continue;
            String trimmed = value.trim();
            if (write(name, trimmed) && trimmed.equals(read(name))) {
                plain.edit().remove(name).commit();
            } else {
                allMoved = false;
            }
        }
        if (allMoved) plain.edit().putBoolean(MIGRATED_FLAG, true).commit();
    }

    /** The production crypto: AES-256-GCM under an AndroidKeyStore key made on first use. */
    private static final class KeystoreCrypto implements Crypto {

        private SecretKey key() throws GeneralSecurityException {
            try {
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                if (ks.containsAlias(KEYSTORE_ALIAS)) {
                    KeyStore.Entry entry = ks.getEntry(KEYSTORE_ALIAS, null);
                    if (entry instanceof KeyStore.SecretKeyEntry) {
                        return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                    }
                }
                KeyGenerator gen = KeyGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                gen.init(new KeyGenParameterSpec.Builder(KEYSTORE_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build());
                return gen.generateKey();
            } catch (java.io.IOException e) {
                throw new java.security.KeyStoreException("Keystore unavailable");
            }
        }

        @Override
        public byte[] encrypt(byte[] plain) throws GeneralSecurityException {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(plain);
            byte[] blob = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, blob, 0, iv.length);
            System.arraycopy(ct, 0, blob, iv.length, ct.length);
            return blob;
        }

        @Override
        public byte[] decrypt(@NonNull byte[] blob) throws GeneralSecurityException {
            if (blob.length < IV_BYTES + TAG_BITS / 8) {
                throw new GeneralSecurityException("Truncated vault entry");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(),
                    new GCMParameterSpec(TAG_BITS, Arrays.copyOfRange(blob, 0, IV_BYTES)));
            return cipher.doFinal(blob, IV_BYTES, blob.length - IV_BYTES);
        }
    }
}
