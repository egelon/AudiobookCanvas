package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Per-project resume state for the audiobook player: which text block was playing,
 * the position inside it, and the chosen playback speed. Written by
 * {@code PlaybackService} (periodically while playing and on every pause/block
 * transition) and read by {@code PlayerFragment} when the player screen opens, so
 * listening resumes where it stopped even across process death.
 *
 * <p>Deliberately SharedPreferences, not Room: this is device-local ephemera tied to
 * the audio files on this install, not project data worth a schema migration.</p>
 */
public final class PlaybackPositionStore
{
    private static final String PREFS_NAME = "playback_positions";
    private static final String KEY_BLOCK_PREFIX = "block_";
    private static final String KEY_POSITION_PREFIX = "position_ms_";
    private static final String KEY_SPEED_PREFIX = "speed_";
    private static final String KEY_LANG_PREFIX = "lang_";

    /** Key under which the owning project's id travels in each MediaItem's metadata extras. */
    public static final String EXTRA_PROJECT_ID = "com.nimbusbg.audiobookcanvas.PROJECT_ID";

    public static final int NO_BLOCK = -1;
    public static final float DEFAULT_SPEED = 1.0f;

    private PlaybackPositionStore()
    {
    }

    private static SharedPreferences prefs(Context context)
    {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static void savePosition(Context context, int projectId, int blockId, long positionMs, float speed)
    {
        prefs(context).edit()
                .putInt(KEY_BLOCK_PREFIX + projectId, blockId)
                .putLong(KEY_POSITION_PREFIX + projectId, positionMs)
                .putFloat(KEY_SPEED_PREFIX + projectId, speed)
                .apply();
    }

    /** Persist only the speed choice (e.g. changed while paused — no position save fires). */
    public static void saveSpeed(Context context, int projectId, float speed)
    {
        prefs(context).edit()
                .putFloat(KEY_SPEED_PREFIX + projectId, speed)
                .apply();
    }

    /** Forget the resume point (playback ran to the end) but keep the chosen speed. */
    public static void clearPosition(Context context, int projectId)
    {
        prefs(context).edit()
                .remove(KEY_BLOCK_PREFIX + projectId)
                .remove(KEY_POSITION_PREFIX + projectId)
                .apply();
    }

    /** The saved block id, or {@link #NO_BLOCK} when there is no resume point. */
    public static int getSavedBlockId(Context context, int projectId)
    {
        return prefs(context).getInt(KEY_BLOCK_PREFIX + projectId, NO_BLOCK);
    }

    public static long getSavedPositionMs(Context context, int projectId)
    {
        return prefs(context).getLong(KEY_POSITION_PREFIX + projectId, 0L);
    }

    public static float getSavedSpeed(Context context, int projectId)
    {
        return prefs(context).getFloat(KEY_SPEED_PREFIX + projectId, DEFAULT_SPEED);
    }

    /**
     * Persist the listening language chosen in the player's dropdown for this project.
     * {@code ""} means the original book language (explicitly chosen); a lang code
     * (e.g. {@code bg_BG}) selects that translation's pages.
     */
    public static void saveLanguage(Context context, int projectId, String lang)
    {
        prefs(context).edit()
                .putString(KEY_LANG_PREFIX + projectId, lang == null ? "" : lang)
                .apply();
    }

    /**
     * The saved listening language, or {@code null} when the user never chose one
     * (the player then defaults to the translation setting). {@code ""} = original.
     */
    public static String getSavedLanguage(Context context, int projectId)
    {
        return prefs(context).getString(KEY_LANG_PREFIX + projectId, null);
    }
}
