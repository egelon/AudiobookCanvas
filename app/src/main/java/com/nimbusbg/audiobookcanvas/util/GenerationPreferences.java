package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.preference.PreferenceManager;

/**
 * Thin, pure-ish reader for the audio-generation settings (defined in
 * {@code res/xml/root_preferences.xml} and hosted by the Settings screen). Mirrors the
 * {@link SoundscapePreferences} pattern: public keys + default constants kept in lock-step
 * with the preference XML, and {@code Context}-backed getters that read the default shared
 * preferences.
 *
 * <p>Consumed by the Phase-4 scene job chain: when {@link #isAutoGenerateAudio(Context)} is
 * {@code true}, a scene that finishes processing is automatically queued for synthesis +
 * bake; when {@code false}, audio generation only starts when the user triggers it from a
 * scene. Nothing reads this yet — it is scaffolding for that chain.</p>
 */
public final class GenerationPreferences {

    /** Auto-queue finished scenes for synthesis + bake (SwitchPreference). */
    public static final String KEY_AUTO_GENERATE_AUDIO = "auto_generate_audio";

    /** Default for {@link #KEY_AUTO_GENERATE_AUDIO} — matches the XML {@code android:defaultValue}. */
    public static final boolean DEFAULT_AUTO_GENERATE_AUDIO = true;

    private GenerationPreferences() {
        // Utility class — not instantiable.
    }

    /** Whether scenes that finish processing are automatically queued for synthesis + bake. */
    public static boolean isAutoGenerateAudio(Context ctx) {
        return PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean(KEY_AUTO_GENERATE_AUDIO, DEFAULT_AUTO_GENERATE_AUDIO);
    }
}
