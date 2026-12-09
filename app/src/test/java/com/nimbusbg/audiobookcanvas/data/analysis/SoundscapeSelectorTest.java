package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Pins {@link SoundscapeSelector}'s surviving package-private tunables and helpers
 * against an accidental retune. The resolver path itself ({@code parseCues} /
 * {@code resolveLayers}) is covered by {@link ResolveLayersTest}.
 */
public class SoundscapeSelectorTest {

    // ---- oneshotFrequencyFor: linear pack-level scaling + floor -----------

    @Test
    public void oneshotFrequency_scalesLinearlyWithPackLevel() {
        // ONESHOT_FREQ_PER_LEVEL per pack level: levels 1..4 fire 2,4,6,8 times per minute.
        // The argument is a cue intensity (1..10); 1, 3, 6 and 9 are the first of each level.
        assertEquals(2, SoundscapeSelector.oneshotFrequencyFor(1));
        assertEquals(4, SoundscapeSelector.oneshotFrequencyFor(3));
        assertEquals(6, SoundscapeSelector.oneshotFrequencyFor(6));
        assertEquals(8, SoundscapeSelector.oneshotFrequencyFor(9));
    }

    @Test
    public void oneshotFrequency_floorsLevelsBelowOneToLevelOne() {
        assertEquals(SoundscapeSelector.oneshotFrequencyFor(1),
                SoundscapeSelector.oneshotFrequencyFor(0));
        assertEquals(SoundscapeSelector.oneshotFrequencyFor(1),
                SoundscapeSelector.oneshotFrequencyFor(-5));
    }

    @Test
    public void defaultFrequencyUsesPackLevel() {
        // Cue intensity 10 is pack level 4 -> 2 * 4, not 2 * 10.
        assertEquals(8, SoundscapeSelector.oneshotFrequencyFor(10));
    }

    // ---- cue scale: intensity and prominence arrive as 1..10 --------------

    @Test
    public void packIntensityLevelMap() {
        int[] cueIntensity = {1, 2, 3, 5, 6, 8, 9, 10, 0, 11};
        int[] packLevel = {1, 1, 2, 2, 3, 3, 4, 4, 1, 4};
        for (int i = 0; i < cueIntensity.length; i++) {
            assertEquals("cue intensity " + cueIntensity[i],
                    packLevel[i], SoundscapeSelector.packIntensityLevel(cueIntensity[i]));
        }
    }

    @Test
    public void prominenceFiveOneshotIsAudible() {
        assertEquals(13, SoundscapeSelector.oneshotVolume(5));
    }

    @Test
    public void prominenceTenOneshotIsFullOneshotVolume() {
        assertEquals(25, SoundscapeSelector.oneshotVolume(10));
    }

    @Test
    public void prominenceOneOneshotNotDropped() {
        assertEquals(3, SoundscapeSelector.oneshotVolume(1));
    }

    // ---- resolver tunables: guard against accidental retune ---------------

    @Test
    public void resolverCapsAndBudget_holdTheirRecordedValues() {
        assertEquals(4, SoundscapeSelector.MAX_BEDS);
        assertEquals(6, SoundscapeSelector.MAX_ONESHOT_POOLS);
        assertEquals(1, SoundscapeSelector.UNTIMED_ONESHOT_MAX_PER_MIN);
        assertEquals(15, SoundscapeSelector.BED_BUS_BUDGET);
    }
}
