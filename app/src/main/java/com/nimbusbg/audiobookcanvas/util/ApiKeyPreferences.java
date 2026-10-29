package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.preference.PreferenceManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Reader/writer for the OpenAI API key and its VALIDATED state (key defined in
 * {@code res/xml/root_preferences.xml}, hosted by the Settings screen). Mirrors the
 * {@link GenerationPreferences} pattern: public keys kept in lock-step with the preference
 * XML, pure helpers that are JVM-testable, and {@code Context}-backed getters/setters.
 *
 * <p>The validated state is bound to the key VALUE, not a bare boolean: when the Settings
 * "Validate API key" check succeeds we store a SHA-256 of the key that passed, and a key
 * counts as valid only while {@code hash(currentKey) == storedHash}. Editing the key
 * therefore invalidates it automatically — no stale "valid" flag. The key itself is never
 * logged; only its digest is persisted alongside it.</p>
 */
public final class ApiKeyPreferences {

    /** The user's OpenAI API key (EditTextPreference). */
    public static final String KEY_OPENAI_API_KEY = "openai_API_key";

    /** SHA-256 (hex) of the last key that passed the online validation check. */
    public static final String KEY_VALIDATED_KEY_HASH = "openai_API_key_validated_hash";

    /** Outcome of an online key check, mapped from the HTTP status. */
    public enum Verdict {
        /** OpenAI accepted the key (2xx). */
        VALID,
        /** OpenAI rejected the key (401). */
        INVALID,
        /** Could not tell (network error, 429, 5xx, …) — never treated as valid. */
        UNVERIFIED
    }

    private ApiKeyPreferences() {
        // Utility class — not instantiable.
    }

    /**
     * Maps the HTTP status of the key-check request to a verdict. Only 2xx is VALID and only
     * 401 is INVALID; everything else (429 rate-limit, 5xx outage, …) is UNVERIFIED so a
     * transient failure neither unlocks the app nor tells the user their key is wrong.
     */
    public static Verdict classifyStatus(int httpStatus) {
        if (httpStatus >= 200 && httpStatus < 300) {
            return Verdict.VALID;
        }
        if (httpStatus == 401) {
            return Verdict.INVALID;
        }
        return Verdict.UNVERIFIED;
    }

    /** SHA-256 hex digest of the trimmed key, or {@code null} for a null/blank key. */
    public static String hashKey(String key) {
        if (key == null || key.trim().isEmpty()) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(key.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandatory on every JVM/Android — unreachable in practice.
            throw new IllegalStateException(e);
        }
    }

    /** Whether {@code key} is non-blank and is exactly the key whose digest was stored as validated. */
    public static boolean isValidated(String key, String storedHash) {
        String hash = hashKey(key);
        return hash != null && hash.equals(storedHash);
    }

    /** The configured key, trimmed ("" when unset). */
    public static String getApiKey(Context ctx) {
        String key = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getString(KEY_OPENAI_API_KEY, "");
        return key == null ? "" : key.trim();
    }

    /** Whether any key has been entered (validated or not). */
    public static boolean hasApiKey(Context ctx) {
        return !getApiKey(ctx).isEmpty();
    }

    /** Whether the CURRENT key has passed the online validation check. */
    public static boolean hasValidatedApiKey(Context ctx) {
        return isKeyValidated(ctx, getApiKey(ctx));
    }

    /** Whether {@code key} (e.g. a value about to be saved) is the one that passed validation. */
    public static boolean isKeyValidated(Context ctx, String key) {
        String storedHash = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getString(KEY_VALIDATED_KEY_HASH, null);
        return isValidated(key, storedHash);
    }

    /** Records {@code key} as validated (stores its digest). */
    public static void markValidated(Context ctx, String key) {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putString(KEY_VALIDATED_KEY_HASH, hashKey(key))
                .apply();
    }

    /** Forgets any validation (e.g. the key was rejected). */
    public static void clearValidation(Context ctx) {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .remove(KEY_VALIDATED_KEY_HASH)
                .apply();
    }
}
