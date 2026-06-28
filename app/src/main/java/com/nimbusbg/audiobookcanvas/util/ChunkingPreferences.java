package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.preference.PreferenceManager;

/**
 * Thin, pure-ish reader for the "Chunking" settings (defined in
 * {@code res/xml/root_preferences.xml} and hosted by {@code SettingsFragment}).
 *
 * <p>The keys and defaults here MUST stay in lock-step with that preference screen. This is
 * consumed by the chunking flow to size each per-block token budget and to bound how many
 * times a single chunk may be retried.</p>
 */
public final class ChunkingPreferences {

    /** Preference key for the per-chunk token budget (SeekBarPreference). */
    public static final String KEY_CHUNK_SIZE_TOKENS = "chunk_size_tokens";

    /** Preference key for the per-chunk retry cap (SeekBarPreference). */
    public static final String KEY_MAX_RETRIES_PER_CHUNK = "max_retries_per_chunk";

    /** Default for {@link #KEY_CHUNK_SIZE_TOKENS} — matches the XML {@code android:defaultValue}. */
    public static final int DEFAULT_CHUNK_SIZE_TOKENS = 2500;

    /** Default for {@link #KEY_MAX_RETRIES_PER_CHUNK} — matches the XML {@code android:defaultValue}. */
    public static final int DEFAULT_MAX_RETRIES_PER_CHUNK = 5;

    private ChunkingPreferences() {
        // Utility class — not instantiable.
    }

    /**
     * Per-chunk token budget, clamped to {@code [500, 10000]}.
     *
     * @param ctx any context (uses the default shared preferences)
     * @return token budget in {@code [500, 10000]}
     */
    public static int getChunkSizeTokens(Context ctx) {
        int tokens = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(KEY_CHUNK_SIZE_TOKENS, DEFAULT_CHUNK_SIZE_TOKENS);
        if (tokens < 500) {
            return 500;
        }
        if (tokens > 10000) {
            return 10000;
        }
        return tokens;
    }

    /**
     * Maximum number of retries per chunk, clamped to {@code [0, 10]}.
     *
     * @param ctx any context (uses the default shared preferences)
     * @return retry cap in {@code [0, 10]}
     */
    public static int getMaxRetriesPerChunk(Context ctx) {
        int retries = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(KEY_MAX_RETRIES_PER_CHUNK, DEFAULT_MAX_RETRIES_PER_CHUNK);
        if (retries < 0) {
            return 0;
        }
        if (retries > 10) {
            return 10;
        }
        return retries;
    }
}
