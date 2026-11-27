package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The sound-generation device gate: Kitten's criteria (arm64-v8a, dotprod + i8mm, ~8 GB RAM). */
public class SoundGenSupportTest
{
    private static final String[] ARM64 = {"arm64-v8a"};
    private static final String FEATURES = "fp asimd asimddp i8mm";

    @Test
    public void arm64WithDotprodI8mmAndEightGigabytesIsSupported()
    {
        assertTrue(SoundGenSupport.isSupported(ARM64, FEATURES, 8_000_000_000L));
        assertTrue(SoundGenSupport.isSupported(new String[]{"arm64-v8a", "armeabi-v7a"}, FEATURES, 8_000_000_000L));
    }

    @Test
    public void needsBothDotprodAndI8mm()
    {
        assertFalse(SoundGenSupport.isSupported(ARM64, "fp asimd asimddp", 8_000_000_000L));
        assertFalse(SoundGenSupport.isSupported(ARM64, "fp asimd i8mm", 8_000_000_000L));
        assertFalse(SoundGenSupport.isSupported(ARM64, "", 8_000_000_000L));
        assertFalse(SoundGenSupport.isSupported(ARM64, null, 8_000_000_000L));
    }

    @Test
    public void featuresMatchWholeTokens()
    {
        assertFalse(SoundGenSupport.isSupported(ARM64, "asimddpx i8mmx", 8_000_000_000L));
    }

    @Test
    public void ramFloorIsSevenAndAHalfGigabytes()
    {
        assertFalse(SoundGenSupport.isSupported(ARM64, FEATURES, 7_000_000_000L));
        assertFalse(SoundGenSupport.isSupported(ARM64, FEATURES, 7_499_999_999L));
        assertTrue(SoundGenSupport.isSupported(ARM64, FEATURES, 7_500_000_000L));
    }

    @Test
    public void needsTheArm64Abi()
    {
        assertFalse(SoundGenSupport.isSupported(new String[]{"x86_64"}, FEATURES, 8_000_000_000L));
        assertFalse(SoundGenSupport.isSupported(new String[]{"armeabi-v7a"}, FEATURES, 8_000_000_000L));
        assertFalse(SoundGenSupport.isSupported(new String[0], FEATURES, 8_000_000_000L));
        assertFalse(SoundGenSupport.isSupported(null, FEATURES, 8_000_000_000L));
    }
}
