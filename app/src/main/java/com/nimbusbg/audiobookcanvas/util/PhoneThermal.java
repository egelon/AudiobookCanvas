package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.PowerManager;

import com.nimbusbg.audiobookcanvas.R;

/**
 * The phone's heat as an app can see it: Android's thermal status (no °C is exposed to apps for the
 * surface / processor) and the battery temperature in °C (the sticky {@code ACTION_BATTERY_CHANGED}, which
 * Android re-broadcasts only every minute or few). Cheap to call: no receiver is registered.
 */
public final class PhoneThermal
{
    private PhoneThermal() { }

    /** {@code PowerManager.THERMAL_STATUS_*}: 0 none ... 6 shutdown; 0 when unknown. */
    public static int status(Context ctx)
    {
        PowerManager pm = (PowerManager) ctx.getApplicationContext().getSystemService(Context.POWER_SERVICE);
        return pm != null ? pm.getCurrentThermalStatus() : PowerManager.THERMAL_STATUS_NONE;
    }

    /** Battery temperature in °C, or NaN when unknown. */
    public static double batteryCelsius(Context ctx)
    {
        Intent i = ctx.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i == null) { return Double.NaN; }
        int tenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        return tenths == Integer.MIN_VALUE ? Double.NaN : tenths / 10.0;
    }

    /** "cool", "warm", "hot", "very hot", "critical". */
    public static String statusWord(Context ctx, int status)
    {
        switch (status)
        {
            case PowerManager.THERMAL_STATUS_NONE: return ctx.getString(R.string.thermal_cool);
            case PowerManager.THERMAL_STATUS_LIGHT: return ctx.getString(R.string.thermal_warm);
            case PowerManager.THERMAL_STATUS_MODERATE: return ctx.getString(R.string.thermal_hot);
            case PowerManager.THERMAL_STATUS_SEVERE: return ctx.getString(R.string.thermal_very_hot);
            default: return ctx.getString(R.string.thermal_critical);
        }
    }

    /** "Phone: warm · battery 37.6 °C" for the Preparing screen and the notification. */
    public static String describe(Context ctx)
    {
        double c = batteryCelsius(ctx);
        String phone = statusWord(ctx, status(ctx));
        return Double.isNaN(c) ? ctx.getString(R.string.thermal_line_no_battery, phone)
                : ctx.getString(R.string.thermal_line, phone, String.format(java.util.Locale.getDefault(), "%.1f", c));
    }
}
