package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Pins {@link SoundscapeSelector}'s surviving package-private tunables and helpers
 * against an accidental retune. The resolver path itself ({@code parseCues} /
 * {@code resolveLayers}) is covered by {@link ResolveLayersTest}.
 */
public class SoundscapeSelectorTest {

    // ---- oneshotFrequencyFor: linear level scaling + floor ----------------

    @Test
    public void oneshotFrequency_scalesLinearlyWithIntensityLevel() {
        // ONESHOT_FREQ_PER_LEVEL per level: levels 1..4 fire 2,4,6,8 times per minute.
        assertEquals(2, SoundscapeSelector.oneshotFrequencyFor(1));
        assertEquals(4, SoundscapeSelector.oneshotFrequencyFor(2));
        assertEquals(6, SoundscapeSelector.oneshotFrequencyFor(3));
        assertEquals(8, SoundscapeSelector.oneshotFrequencyFor(4));
    }

    @Test
    public void oneshotFrequency_floorsLevelsBelowOneToLevelOne() {
        assertEquals(SoundscapeSelector.oneshotFrequencyFor(1),
                SoundscapeSelector.oneshotFrequencyFor(0));
        assertEquals(SoundscapeSelector.oneshotFrequencyFor(1),
                SoundscapeSelector.oneshotFrequencyFor(-5));
    }

    // ---- resolver tunables: guard against accidental retune ---------------

    @Test
    public void resolverCapsAndBudget_holdTheirRecordedValues() {
        assertEquals(3, SoundscapeSelector.MAX_BEDS);
        assertEquals(3, SoundscapeSelector.MAX_ONESHOT_POOLS);
        assertEquals(15, SoundscapeSelector.BED_BUS_BUDGET);
    }
}
