package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.util.CooldownPolicy.Mode;
import com.nimbusbg.audiobookcanvas.util.CooldownPolicy.Settings;

import org.junit.Test;

/**
 * When a sound-generation batch waits for the phone to cool, and how many threads it gets
 * ({@link SoundGenPacing}). Times are plain numbers: a batch asked at {@link #START}.
 */
public class SoundGenPacingTest
{
    private static final long START = 5_000_000;
    private static final long LAST_END = START - 1_000;
    private static final double NO_TEMP = Double.NaN;

    private static final Settings OFF = new Settings(false, Mode.WARM, 30, 38, 3);
    private static final Settings WARM = new Settings(true, Mode.WARM, 30, 38, 3);
    private static final Settings FIXED_30 = new Settings(true, Mode.FIXED, 30, 38, 3);
    private static final Settings TEMPERATURE = new Settings(true, Mode.TEMPERATURE, 30, 38, 3);

    private static boolean waits(Settings s, long now, long lastEnd, int status)
    {
        return SoundGenPacing.keepWaiting(s, now, lastEnd, START, status, NO_TEMP, NO_TEMP);
    }

    @Test
    public void theFloorIsSevere_andTheLongestWaitTenMinutes()
    {
        assertEquals(3, SoundGenPacing.SAFETY_THERMAL_STATUS);
        assertEquals(600_000L, SoundGenPacing.MAX_WAIT_MS);
    }

    @Test
    public void severeWaitsEvenWithTheCooldownSettingOff()
    {
        assertTrue(waits(OFF, START, LAST_END, 3));
        assertTrue("critical too", waits(OFF, START, LAST_END, 4));
        assertTrue("and before the first batch of the process", waits(OFF, START, 0, 3));
    }

    @Test
    public void hotButNotSevere_withTheSettingOff_doesNotWait()
    {
        assertFalse(waits(OFF, START, LAST_END, 2));
        assertFalse(waits(OFF, START, LAST_END, 0));
    }

    @Test
    public void fixedMode_waitsUntilTheSecondsSinceTheLastBatchAreOver()
    {
        long lastEnd = START - 10_000;   // the pause began 10 s into the 30

        assertTrue(waits(FIXED_30, START, lastEnd, 0));
        assertTrue("one millisecond short", waits(FIXED_30, lastEnd + 29_999, lastEnd, 0));
        assertFalse(waits(FIXED_30, lastEnd + 30_000, lastEnd, 0));
        assertFalse("no batch before this one: nothing to rest from", waits(FIXED_30, START, 0, 0));
    }

    @Test
    public void warmMode_waitsWhileThePhoneIsWarm_butNotBeforeTheFirstBatch()
    {
        assertTrue(waits(WARM, START, LAST_END, 1));
        assertFalse(waits(WARM, START, LAST_END, 0));
        assertFalse("the setting rests the phone BETWEEN batches", waits(WARM, START, 0, 1));
    }

    @Test
    public void temperatureMode_waitsUntilTheBatteryHasDropped()
    {
        // 41 °C when the wait began, over the 38 °C limit: wait until it is 3 °C lower.
        assertTrue(SoundGenPacing.keepWaiting(TEMPERATURE, START, LAST_END, START, 0, 39.0, 41.0));
        assertFalse(SoundGenPacing.keepWaiting(TEMPERATURE, START, LAST_END, START, 0, 38.0, 41.0));
        assertFalse("not too hot when the wait began",
                SoundGenPacing.keepWaiting(TEMPERATURE, START, LAST_END, START, 0, 37.0, 37.0));
    }

    @Test
    public void neverWaitsPastTheLongestWait()
    {
        long lastMoment = START + SoundGenPacing.MAX_WAIT_MS - 1;
        long over = START + SoundGenPacing.MAX_WAIT_MS;

        assertTrue(waits(OFF, lastMoment, LAST_END, 4));
        assertFalse("a phone that stays critical is not waited for for ever", waits(OFF, over, LAST_END, 4));
        assertFalse(waits(WARM, over, LAST_END, 3));
        // A fixed pause longer than the limit cannot be set (600 s at most), but the limit is the rule.
        assertFalse(waits(new Settings(true, Mode.FIXED, 3600, 38, 3), over, over - 1, 0));
    }

    /** The cool-down setting belongs to the on-device analysis model: nobody else's sounds wait by it. */
    @Test
    public void theStoredSettingCountsOnlyWithTheOnDeviceAnalysisModel()
    {
        assertSame(FIXED_30, SoundGenPacing.settingFor(true, FIXED_30));
        assertSame(SoundGenPacing.FLOOR_ONLY, SoundGenPacing.settingFor(false, FIXED_30));
        assertFalse(SoundGenPacing.FLOOR_ONLY.enabled);
        assertFalse("warm, a batch has ended: the setting would wait, the floor does not",
                waits(SoundGenPacing.settingFor(false, WARM), START, LAST_END, 2));
        assertTrue(waits(SoundGenPacing.settingFor(true, WARM), START, LAST_END, 2));
        assertTrue("the floor is nobody's setting", waits(SoundGenPacing.settingFor(false, WARM), START, LAST_END, 3));
    }

    @Test
    public void twoThreadsBesideAnotherJob_elseFour()
    {
        assertEquals(2, SoundGenPacing.threads(true));
        assertEquals(4, SoundGenPacing.threads(false));
    }
}
