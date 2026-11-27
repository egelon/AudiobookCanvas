package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.annotation.Nullable;

import com.nimbusbg.kittentts.KittenSupport;

import java.util.Arrays;

/**
 * The on-device sound-generation device gate. It is Kitten's gate: arm64-v8a, a CPU with
 * dotprod + i8mm, and at least ~8 GB of RAM (the T5 stage peaks near 1.9 GB next to the app).
 */
public final class SoundGenSupport
{
    /** Same floor as {@code KittenSupport.MIN_TOTAL_RAM_BYTES}: an "8 GB" phone reports a little less than 8e9. */
    static final long MIN_TOTAL_RAM_BYTES = 7_500_000_000L;

    private SoundGenSupport()
    {
    }

    /** The verdict for this phone: {@link KittenSupport#isDeviceSupported}, cached there. */
    public static boolean isDeviceSupported(Context ctx)
    {
        return KittenSupport.isDeviceSupported(ctx);
    }

    /**
     * The same rule on plain values: {@code abis} as {@code Build.SUPPORTED_ABIS},
     * {@code cpuinfoFeatures} the space-separated tokens of a {@code /proc/cpuinfo} "Features"
     * line, {@code totalMemBytes} the phone's total RAM.
     */
    public static boolean isSupported(@Nullable String[] abis, @Nullable String cpuinfoFeatures, long totalMemBytes)
    {
        return abis != null && Arrays.asList(abis).contains("arm64-v8a")
                && cpuinfoFeatures != null && KittenSupport.cpuSupports("Features\t: " + cpuinfoFeatures)
                && totalMemBytes >= MIN_TOTAL_RAM_BYTES;
    }
}
