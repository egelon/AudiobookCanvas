package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.preference.PreferenceManager;

/**
 * Thin, pure-ish reader for the "Translation" settings (defined in
 * {@code res/xml/root_preferences.xml} and hosted by the Settings screen). Mirrors the
 * {@link SoundscapePreferences} pattern: public keys + default constants kept in lock-step
 * with the preference XML, {@code Context}-backed getters that read the default shared
 * preferences, and a pure {@link #clampLanguage(String)} so the target language is always
 * one of the supported codes.
 *
 * <p>Consumed by the Phase-6 translation path: when {@link #isTranslateEnabled(Context)} is
 * {@code true}, spoken text resolves to the per-line translation for
 * {@link #getTargetLanguage(Context)} instead of the original line. Nothing reads this yet —
 * it is scaffolding for that phase.</p>
 */
public final class TranslationPreferences {

    /** Master on/off for automatic book translation (SwitchPreference). */
    public static final String KEY_TRANSLATE_ENABLED = "translate_enabled";

    /** Target translation language ISO code (ListPreference). */
    public static final String KEY_TRANSLATE_LANGUAGE = "translate_language";

    /** Default for {@link #KEY_TRANSLATE_ENABLED} — matches the XML {@code android:defaultValue}. */
    public static final boolean DEFAULT_TRANSLATE_ENABLED = false;

    /** Supported target language: Bulgarian. */
    public static final String LANGUAGE_BULGARIAN = "bg_BG";

    /** Supported target language: French. */
    public static final String LANGUAGE_FRENCH = "fr_FR";

    /** Default for {@link #KEY_TRANSLATE_LANGUAGE} — matches the XML {@code android:defaultValue}. */
    public static final String DEFAULT_TRANSLATE_LANGUAGE = LANGUAGE_BULGARIAN;

    private TranslationPreferences() {
        // Utility class — not instantiable.
    }

    /**
     * Clamp a persisted language code to a supported one (pure): anything other than the
     * known codes falls back to {@link #DEFAULT_TRANSLATE_LANGUAGE}.
     */
    public static String clampLanguage(String language) {
        if (LANGUAGE_BULGARIAN.equals(language) || LANGUAGE_FRENCH.equals(language)) {
            return language;
        }
        return DEFAULT_TRANSLATE_LANGUAGE;
    }

    /** Whether spoken text resolves to the per-line translation for the target language. */
    public static boolean isTranslateEnabled(Context ctx) {
        return PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean(KEY_TRANSLATE_ENABLED, DEFAULT_TRANSLATE_ENABLED);
    }

    /** Target translation language, clamped to a supported code. */
    public static String getTargetLanguage(Context ctx) {
        return clampLanguage(PreferenceManager.getDefaultSharedPreferences(ctx)
                .getString(KEY_TRANSLATE_LANGUAGE, DEFAULT_TRANSLATE_LANGUAGE));
    }
}
