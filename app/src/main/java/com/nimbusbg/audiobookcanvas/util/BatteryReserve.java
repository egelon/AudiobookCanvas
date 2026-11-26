package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import androidx.preference.PreferenceManager;

import com.nimbusbg.audiobookcanvas.R;

/**
 * Battery reserve for on-device processing (Settings -> Book analysis, on-device only): below the reserve
 * and NOT charging, processing does not start, and a run stops before its next step. "Charging" is Android's
 * battery status CHARGING or FULL, not merely plugged in (a weak USB port can still drain the phone).
 * Applies only to the on-device model: cloud models do not drain the battery.
 */
public final class BatteryReserve
{
    public static final String KEY = "local_llm_battery_reserve";
    public static final int DEFAULT_PERCENT = 20;
    /** The engine's error for a run stopped by the reserve; the view model stops instead of retrying. */
    public static final String ERROR_PREFIX = "battery reserve: ";

    private BatteryReserve() { }

    /** Pure: does the reserve stop on-device processing? (percent &lt; 0 = unknown: never blocks) */
    public static boolean blocks(int reservePercent, int batteryPercent, boolean charging)
    {
        return reservePercent > 0 && batteryPercent >= 0 && batteryPercent < reservePercent && !charging;
    }

    public static int reservePercent(Context ctx)
    {
        return Math.max(0, Math.min(90, PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(KEY, DEFAULT_PERCENT)));
    }

    /**
     * Null when on-device processing may run; else the explanation for the user ("Battery at 18%, below the
     * 20% reserve ..."). Always null for cloud / OpenAI models.
     */
    public static String blockReason(Context ctx)
    {
        if (LlmProviderPreferences.getProvider(ctx) != LlmProviderPreferences.Provider.LOCAL) { return null; }
        Intent i = ctx.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i == null) { return null; }
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        int percent = level < 0 || scale <= 0 ? -1 : Math.round(level * 100f / scale);
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
        int reserve = reservePercent(ctx);
        return blocks(reserve, percent, charging)
                ? ctx.getString(R.string.battery_reserve_blocked, percent, reserve) : null;
    }
}
