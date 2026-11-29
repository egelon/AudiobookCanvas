package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

/**
 * When the on-device model should rest between requests so the phone cools (Settings -> Book analysis,
 * on-device only). One switch plus one of three ways to wait:
 * <ul>
 * <li>{@link Mode#FIXED}: a fixed pause after every request.</li>
 * <li>{@link Mode#WARM}: wait while Android's thermal status is LIGHT or worse (the strictest signal an
 *     app gets; MODERATE was too late on the SM8850, the surface was already ~42 C).</li>
 * <li>{@link Mode#TEMPERATURE}: above X C battery temperature, wait until it has dropped Y C. The battery
 *     sensor is the one an app can read (ACTION_BATTERY_CHANGED); it runs ~3-5 C below the surface and is
 *     re-broadcast only every minute or few.</li>
 * </ul>
 * WARM / TEMPERATURE never wait longer than {@link #MAX_WAIT_MS} per pause. The decision is pure
 * ({@link #keepWaiting}); the engine supplies the readings. JVM-tested.
 *
 * <p>On-device sound generation rests by the same setting between its batches, but only while the
 * on-device analysis model is the selected provider, which is when these rows are shown
 * ({@link SoundGenPacing}; its safety floor applies to everybody and no switch turns it off).</p>
 */
public final class CooldownPolicy
{
    public enum Mode { FIXED, WARM, TEMPERATURE }

    public static final String KEY_ENABLED = "local_llm_cooldown_enabled";
    public static final String KEY_MODE = "local_llm_cooldown_mode";
    /** Fixed-pause seconds. Also the pre-switch setting ("hot" / "0" / seconds), migrated by {@link #read}. */
    public static final String KEY_SECONDS = "local_llm_cooldown";
    public static final String KEY_MAX_TEMP = "local_llm_cooldown_max_temp";
    public static final String KEY_DROP = "local_llm_cooldown_drop";

    public static final String MODE_FIXED = "fixed";
    public static final String MODE_WARM = "warm";
    public static final String MODE_TEMPERATURE = "temperature";

    public static final int DEFAULT_SECONDS = 30;
    public static final int DEFAULT_MAX_TEMP_C = 38;
    public static final int DEFAULT_DROP_C = 3;
    public static final long MAX_WAIT_MS = 10 * 60 * 1000L;
    /** Android's PowerManager.THERMAL_STATUS_LIGHT. */
    public static final int THERMAL_STATUS_LIGHT = 1;

    public static final class Settings
    {
        public final boolean enabled;
        public final Mode mode;
        public final int seconds;
        public final int maxTempC;
        public final int dropC;

        public Settings(boolean enabled, Mode mode, int seconds, int maxTempC, int dropC)
        {
            this.enabled = enabled;
            this.mode = mode;
            this.seconds = seconds;
            this.maxTempC = maxTempC;
            this.dropC = dropC;
        }
    }

    private CooldownPolicy() { }

    /** Pure: the stored values -> settings, migrating the old single list ("hot", "0", seconds). */
    public static Settings fromValues(Boolean enabled, String mode, String seconds, int maxTempC, int dropC)
    {
        Mode m;
        boolean on = enabled == null || enabled;
        int secs = DEFAULT_SECONDS;
        try
        {
            if (seconds != null && !seconds.equals("hot")) { secs = Integer.parseInt(seconds.trim()); }
        }
        catch (NumberFormatException ignored)
        {
            // keep the default
        }
        if (MODE_FIXED.equals(mode)) { m = Mode.FIXED; }
        else if (MODE_TEMPERATURE.equals(mode)) { m = Mode.TEMPERATURE; }
        else if (MODE_WARM.equals(mode)) { m = Mode.WARM; }
        else
        {
            // No mode stored yet: the old list decides (a number = fixed, "0" = off, "hot"/unset = warm).
            boolean numeric = seconds != null && !seconds.equals("hot");
            m = numeric ? Mode.FIXED : Mode.WARM;
            if (enabled == null && numeric && secs == 0) { on = false; }
        }
        if (secs <= 0) { secs = DEFAULT_SECONDS; }
        return new Settings(on, m, Math.min(secs, 600), clamp(maxTempC, 30, 50), clamp(dropC, 1, 10));
    }

    public static Settings read(Context ctx)
    {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(ctx);
        return fromValues(p.contains(KEY_ENABLED) ? p.getBoolean(KEY_ENABLED, true) : null,
                p.getString(KEY_MODE, null), p.getString(KEY_SECONDS, null),
                p.getInt(KEY_MAX_TEMP, DEFAULT_MAX_TEMP_C), p.getInt(KEY_DROP, DEFAULT_DROP_C));
    }

    private static int clamp(int v, int lo, int hi)
    {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * Pure. Should the engine keep resting before its next request?
     *
     * @param lastEndMs     when the previous generation ended (0 = none: never wait)
     * @param waitStartMs   when this pause began
     * @param thermalStatus Android's current thermal status (0 none, 1 light, 2 moderate, ...)
     * @param tempC         battery temperature now (NaN = unknown: do not wait on it)
     * @param tempAtStartC  battery temperature when this pause began
     */
    public static boolean keepWaiting(Settings s, long nowMs, long lastEndMs, long waitStartMs, int thermalStatus,
                                      double tempC, double tempAtStartC)
    {
        if (!s.enabled || lastEndMs == 0) { return false; }
        switch (s.mode)
        {
            case FIXED:
                return nowMs < lastEndMs + s.seconds * 1000L;
            case WARM:
                return thermalStatus >= THERMAL_STATUS_LIGHT && nowMs - waitStartMs < MAX_WAIT_MS;
            default:
                if (Double.isNaN(tempC) || Double.isNaN(tempAtStartC)) { return false; }
                if (tempAtStartC <= s.maxTempC) { return false; }   // not too hot when the pause began
                return tempC > tempAtStartC - s.dropC && nowMs - waitStartMs < MAX_WAIT_MS;
        }
    }
}
