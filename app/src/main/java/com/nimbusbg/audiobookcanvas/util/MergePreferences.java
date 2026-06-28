package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.preference.PreferenceManager;

/**
 * Thin, pure-ish reader for the "Character reconciliation" settings (defined in
 * {@code res/xml/root_preferences.xml} and hosted by {@code SettingsFragment}).
 *
 * <p>The keys and defaults here MUST stay in lock-step with that preference screen. This is
 * consumed by the (later) character-reconciliation flow to decide whether high-similarity
 * candidate pairs may be auto-merged, and above which similarity.</p>
 */
public final class MergePreferences {

    /** Preference key for the auto-merge master toggle (SwitchPreferenceCompat). */
    public static final String KEY_AUTO_MERGE_ENABLED = "auto_merge_duplicate_characters";

    /** Preference key for the auto-merge similarity threshold, 0..100 (SeekBarPreference). */
    public static final String KEY_AUTO_MERGE_THRESHOLD = "auto_merge_threshold";

    /** Default for {@link #KEY_AUTO_MERGE_ENABLED} — matches the XML {@code android:defaultValue}. */
    public static final boolean DEFAULT_AUTO_MERGE_ENABLED = false;

    /** Default for {@link #KEY_AUTO_MERGE_THRESHOLD} — matches the XML {@code android:defaultValue}. */
    public static final int DEFAULT_AUTO_MERGE_THRESHOLD = 90;

    private MergePreferences() {
        // Utility class — not instantiable.
    }

    /**
     * Whether the user has opted in to automatically merging duplicated characters.
     *
     * @param ctx any context (uses the default shared preferences)
     * @return {@code true} only if the toggle is on
     */
    public static boolean isAutoMergeEnabled(Context ctx) {
        return PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean(KEY_AUTO_MERGE_ENABLED, DEFAULT_AUTO_MERGE_ENABLED);
    }

    /**
     * Auto-merge similarity threshold as a percentage, clamped to {@code [0, 100]}.
     *
     * @param ctx any context (uses the default shared preferences)
     * @return threshold in {@code [0, 100]}
     */
    public static int getAutoMergeThresholdPercent(Context ctx) {
        int percent = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(KEY_AUTO_MERGE_THRESHOLD, DEFAULT_AUTO_MERGE_THRESHOLD);
        if (percent < 0) {
            return 0;
        }
        if (percent > 100) {
            return 100;
        }
        return percent;
    }

    /**
     * Auto-merge similarity threshold as a fraction in {@code [0.0, 1.0]}.
     *
     * @param ctx any context (uses the default shared preferences)
     * @return threshold in {@code [0.0, 1.0]}
     */
    public static double getAutoMergeThresholdFraction(Context ctx) {
        return getAutoMergeThresholdPercent(ctx) / 100.0;
    }
}
