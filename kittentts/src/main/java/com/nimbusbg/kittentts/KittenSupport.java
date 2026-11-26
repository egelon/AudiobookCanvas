package com.nimbusbg.kittentts;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * The Kitten device gate. {@code libkittenjni.so} is compiled with
 * {@code -march=armv8.6-a+dotprod+i8mm+fp16}, so loading it on a CPU without dotprod/i8mm
 * can crash the process with SIGILL; the model also needs a lot of RAM. Nothing may load the
 * library until {@link #isDeviceSupported(Context)} has returned true.
 */
public final class KittenSupport
{
    /** Total RAM floor: an "8 GB" phone reports a little less than 8e9 bytes. */
    static final long MIN_TOTAL_RAM_BYTES = 7_500_000_000L;

    private static Boolean cpuOk;           // /proc/cpuinfo verdict, read once
    private static Boolean deviceOk;        // full verdict from isDeviceSupported(ctx)
    private static boolean nativeLoaded;

    private KittenSupport()
    {
    }

    /** True iff a {@code Features} line lists both the {@code asimddp} and {@code i8mm} tokens. */
    public static boolean cpuSupports(String procCpuinfo)
    {
        if (procCpuinfo == null)
        {
            return false;
        }
        for (String line : procCpuinfo.split("\n"))
        {
            int colon = line.indexOf(':');
            if (colon < 0 || !line.substring(0, colon).trim().equals("Features"))
            {
                continue;
            }
            Set<String> tokens = new HashSet<>(Arrays.asList(line.substring(colon + 1).trim().split("\\s+")));
            if (tokens.contains("asimddp") && tokens.contains("i8mm"))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * arm64-v8a ABI, a CPU with dotprod + i8mm, and at least ~8 GB of RAM. The result is
     * cached; {@link #loadNative()} refuses to load the library unless this returned true.
     */
    public static synchronized boolean isDeviceSupported(Context ctx)
    {
        if (deviceOk == null)
        {
            ActivityManager am = (ActivityManager) ctx.getApplicationContext()
                    .getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            if (am != null)
            {
                am.getMemoryInfo(mi);
            }
            deviceOk = abiAndCpuSupported() && mi.totalMem >= MIN_TOTAL_RAM_BYTES;
        }
        return deviceOk;
    }

    private static synchronized boolean abiAndCpuSupported()
    {
        if (!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))
        {
            return false;
        }
        if (cpuOk == null)
        {
            String info;
            try
            {
                info = new String(Files.readAllBytes(Paths.get("/proc/cpuinfo")), StandardCharsets.UTF_8);
            }
            catch (IOException | RuntimeException e)
            {
                info = "";
            }
            cpuOk = cpuSupports(info);
        }
        return cpuOk;
    }

    /**
     * Loads {@code libkittenjni.so} (once). Throws {@link IllegalStateException} unless
     * {@link #isDeviceSupported(Context)} was called earlier and returned true.
     */
    static synchronized void loadNative()
    {
        if (nativeLoaded)
        {
            return;
        }
        if (deviceOk == null || !deviceOk)
        {
            throw new IllegalStateException(deviceOk == null
                    ? "KittenSupport.isDeviceSupported() must pass before the Kitten engine loads"
                    : "this device can't run KittenTTS (needs arm64 dotprod + i8mm and 8 GB RAM)");
        }
        // sherpa-onnx's ONNX Runtime: the decoder dlopen()s it, so make sure it's resident.
        System.loadLibrary("onnxruntime");
        System.loadLibrary("kittenjni");
        nativeLoaded = true;
    }
}
