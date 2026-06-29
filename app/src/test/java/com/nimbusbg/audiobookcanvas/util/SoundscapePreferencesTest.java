package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure-JVM unit tests for {@link SoundscapePreferences}.
 *
 * <p>No Robolectric / Android — runs in {@code test/} without a device. The
 * {@code Context}-backed getters delegate to {@code PreferenceManager} (untestable
 * headlessly), so these tests pin the DEFAULT constants + the pure {@link
 * SoundscapePreferences#clampVolume(int)} parse/clamp (volumes 0..100), exactly the
 * way the {@code ChunkingPreferences} pattern is unit-tested.</p>
 */
public class SoundscapePreferencesTest {

    @Test
    public void defaults_matchTheXmlDefaults() {
        assertTrue(SoundscapePreferences.DEFAULT_SOUNDSCAPE_ENABLED);
        assertTrue(SoundscapePreferences.DEFAULT_ONESHOTS_ENABLED);
        assertEquals(15, SoundscapePreferences.DEFAULT_BED_VOLUME);
        assertEquals(25, SoundscapePreferences.DEFAULT_ONESHOT_VOLUME);
    }

    @Test
    public void clampVolume_passesThroughInRange() {
        assertEquals(0, SoundscapePreferences.clampVolume(0));
        assertEquals(15, SoundscapePreferences.clampVolume(15));
        assertEquals(50, SoundscapePreferences.clampVolume(50));
        assertEquals(100, SoundscapePreferences.clampVolume(100));
    }

    @Test
    public void clampVolume_clampsBelowZeroToZero() {
        assertEquals(0, SoundscapePreferences.clampVolume(-1));
        assertEquals(0, SoundscapePreferences.clampVolume(-1000));
    }

    @Test
    public void clampVolume_clampsAboveHundredToHundred() {
        assertEquals(100, SoundscapePreferences.clampVolume(101));
        assertEquals(100, SoundscapePreferences.clampVolume(9999));
    }

    @Test
    public void volumeBounds_areZeroToHundred() {
        assertEquals(0, SoundscapePreferences.MIN_VOLUME);
        assertEquals(100, SoundscapePreferences.MAX_VOLUME);
    }
}
