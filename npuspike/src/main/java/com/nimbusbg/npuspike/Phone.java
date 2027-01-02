package com.nimbusbg.npuspike;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;

/** What the report needs to know about the phone. */
final class Phone
{
    private Phone() { }

    static String name()
    {
        String chip = Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : Build.HARDWARE;
        return Build.MANUFACTURER + " " + Build.MODEL + ", " + chip + ", Android " + Build.VERSION.RELEASE;
    }

    /** The native code is built for ARMv8.6 (dot product + int8 matrix multiply) and crashes elsewhere. */
    static boolean processorFits()
    {
        String info = read("/proc/cpuinfo");
        return info.contains("i8mm") && info.contains("asimddp");
    }

    static String health(Context ctx)
    {
        Intent battery = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int tenths = battery == null ? 0 : battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
        boolean charging = battery != null && battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        ActivityManager.MemoryInfo mem = new ActivityManager.MemoryInfo();
        ctx.getSystemService(ActivityManager.class).getMemoryInfo(mem);
        int heat = ctx.getSystemService(PowerManager.class).getCurrentThermalStatus();
        return String.format(Locale.US, "battery %.1f \u00b0C%s, heat level %d of 6, %.1f GB free", tenths / 10.0,
                charging ? " and charging" : "", heat, mem.availMem / 1e9);
    }

    /** The slower of the phone's core groups, where the app keeps the model by default; 0 = all alike. */
    static long slowerCores()
    {
        int n = 0;
        while (n < 64 && Files.exists(Paths.get("/sys/devices/system/cpu/cpu" + n))) { n++; }
        for (String file : new String[]{"cpu_capacity", "cpufreq/cpuinfo_max_freq"})
        {
            long min = Long.MAX_VALUE, max = 0, mask = 0;
            for (int i = 0; i < n; i++)
            {
                long v;
                try { v = Long.parseLong(read("/sys/devices/system/cpu/cpu" + i + "/" + file).trim()); }
                catch (NumberFormatException e) { v = 0; }
                if (v < min) { min = v; mask = 0; }
                if (v == min) { mask |= 1L << i; }
                max = Math.max(max, v);
            }
            if (min > 0 && min < max) { return mask; }
        }
        return 0;
    }

    private static String read(String path)
    {
        try { return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.US_ASCII); }
        catch (IOException | SecurityException e) { return ""; }
    }
}
