package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.preference.PreferenceManager;

/**
 * Thin, pure-ish reader for the "Soundscape" settings (defined in
 * {@code res/xml/root_preferences.xml} and hosted by the Settings screen). Mirrors the
 * {@link ChunkingPreferences} pattern: public keys + default constants kept in lock-step
 * with the preference XML, {@code Context}-backed getters that read the default shared
 * preferences, and a pure {@link #clampVolume(int)} so volumes stay in {@code [0, 100]}.
 *
 * <p>Consumed by the soundscape baking step (task 16): when {@link #isEnabled(Context)}
 * is {@code false} the per-scene beds/one-shots are skipped entirely and the stitched
 * narration is exported as-is.</p>
 */
public final class SoundscapePreferences {

    /** Master on/off for the layered soundscape (SwitchPreference). */
    public static final String KEY_SOUNDSCAPE_ENABLED = "soundscape_enabled";

    /** Per-scene bed volume, 0..100 (SeekBarPreference). */
    public static final String KEY_BED_VOLUME = "bed_volume";

    /** Whether scheduled one-shots are mixed in (SwitchPreference). */
    public static final String KEY_ONESHOTS_ENABLED = "oneshots_enabled";

    /** One-shot sample volume, 0..100 (SeekBarPreference). */
    public static final String KEY_ONESHOT_VOLUME = "oneshot_volume";

    /** Default for {@link #KEY_SOUNDSCAPE_ENABLED} — matches the XML {@code android:defaultValue}. */
    public static final boolean DEFAULT_SOUNDSCAPE_ENABLED = true;

    /** Default for {@link #KEY_BED_VOLUME} — matches the XML {@code android:defaultValue}. */
    public static final int DEFAULT_BED_VOLUME = 15;

    /** Default for {@link #KEY_ONESHOTS_ENABLED} — matches the XML {@code android:defaultValue}. */
    public static final boolean DEFAULT_ONESHOTS_ENABLED = true;

    /** Default for {@link #KEY_ONESHOT_VOLUME} — matches the XML {@code android:defaultValue}. */
    public static final int DEFAULT_ONESHOT_VOLUME = 25;

    /** Minimum mix volume. */
    public static final int MIN_VOLUME = 0;

    /** Maximum mix volume. */
    public static final int MAX_VOLUME = 100;

    private SoundscapePreferences() {
        // Utility class — not instantiable.
    }

    /** Clamp a volume to {@code [MIN_VOLUME, MAX_VOLUME]} (pure). */
    public static int clampVolume(int volume) {
        if (volume < MIN_VOLUME) {
            return MIN_VOLUME;
        }
        if (volume > MAX_VOLUME) {
            return MAX_VOLUME;
        }
        return volume;
    }

    /** Whether the layered soundscape is enabled (master gate). */
    public static boolean isEnabled(Context ctx) {
        return PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean(KEY_SOUNDSCAPE_ENABLED, DEFAULT_SOUNDSCAPE_ENABLED);
    }

    /** Per-scene bed volume, clamped to {@code [0, 100]}. */
    public static int getBedVolume(Context ctx) {
        return clampVolume(PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(KEY_BED_VOLUME, DEFAULT_BED_VOLUME));
    }

    /** Whether scheduled one-shots are mixed in. */
    public static boolean areOneShotsEnabled(Context ctx) {
        return PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean(KEY_ONESHOTS_ENABLED, DEFAULT_ONESHOTS_ENABLED);
    }

    /** One-shot sample volume, clamped to {@code [0, 100]}. */
    public static int getOneShotVolume(Context ctx) {
        return clampVolume(PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(KEY_ONESHOT_VOLUME, DEFAULT_ONESHOT_VOLUME));
    }
}
