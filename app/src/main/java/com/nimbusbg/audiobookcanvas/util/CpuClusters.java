package com.nimbusbg.audiobookcanvas.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Finds the phone's slowest ("efficiency") CPU cluster, to keep the on-device model off the hot prime
 * cores. Cores are grouped by the kernel's {@code cpu_capacity} (EAS, 1024 = the fastest core), else by
 * {@code cpuinfo_max_freq}; the group with the lowest value wins. A phone whose cores are all alike has
 * no slower cluster: {@link #slowestMask} then returns 0 (meaning "no pinning").
 *
 * <p>Examples: Snapdragon 8 Elite Gen 5 = 6 cores at capacity 741 + 2 prime at 1024 -> cpus 0-5;
 * a classic 4+3+1 phone -> its 4 Cortex-A5xx little cores.</p>
 */
public final class CpuClusters
{
    private CpuClusters() { }

    /**
     * Pure. {@code capacity[i]} / {@code maxFreq[i]} for cpu i (&lt;= 0 = unknown).
     * @return bit mask of the slowest cluster's cpus, or 0 when there is no slower cluster
     */
    public static long slowestMask(long[] capacity, long[] maxFreq)
    {
        long[] key = allKnown(capacity) && distinct(capacity) ? capacity
                : allKnown(maxFreq) && distinct(maxFreq) ? maxFreq : null;
        if (key == null) { return 0; }
        long min = Long.MAX_VALUE;
        for (long k : key) { min = Math.min(min, k); }
        long mask = 0;
        for (int i = 0; i < key.length && i < 64; i++)
        {
            if (key[i] == min) { mask |= 1L << i; }
        }
        return mask;
    }

    private static boolean allKnown(long[] a)
    {
        if (a == null || a.length == 0) { return false; }
        for (long v : a) { if (v <= 0) { return false; } }
        return true;
    }

    private static boolean distinct(long[] a)
    {
        for (long v : a) { if (v != a[0]) { return true; } }
        return false;
    }

    /** Human list of the cpus in a mask: "0-5", "0-3". */
    public static String describe(long mask)
    {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < 64)
        {
            if ((mask >> i & 1) == 0) { i++; continue; }
            int j = i;
            while (j + 1 < 64 && (mask >> (j + 1) & 1) == 1) { j++; }
            if (sb.length() > 0) { sb.append(','); }
            sb.append(i == j ? String.valueOf(i) : i + "-" + j);
            i = j + 1;
        }
        return sb.toString();
    }

    /** Reads /sys for this device (cached by callers if needed). */
    public static long slowestMaskOfThisDevice()
    {
        int n = Runtime.getRuntime().availableProcessors();
        int conf = n;
        for (int c = n; c < 64; c++)   // availableProcessors can under-count offline cores
        {
            if (!Files.exists(Paths.get("/sys/devices/system/cpu/cpu" + c))) { break; }
            conf = c + 1;
        }
        long[] cap = new long[conf], freq = new long[conf];
        for (int c = 0; c < conf; c++)
        {
            cap[c] = readLong("/sys/devices/system/cpu/cpu" + c + "/cpu_capacity");
            freq[c] = readLong("/sys/devices/system/cpu/cpu" + c + "/cpufreq/cpuinfo_max_freq");
        }
        return slowestMask(cap, freq);
    }

    private static long readLong(String path)
    {
        try
        {
            return Long.parseLong(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.US_ASCII).trim());
        }
        catch (IOException | RuntimeException e)
        {
            return -1;
        }
    }
}
