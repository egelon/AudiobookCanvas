package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.util.CooldownPolicy.Mode;
import com.nimbusbg.audiobookcanvas.util.CooldownPolicy.Settings;

import org.junit.Test;

public class CooldownPolicyTest
{
    private static final double NAN = Double.NaN;

    @Test
    public void oldSingleListMigrates()
    {
        assertEquals(Mode.WARM, CooldownPolicy.fromValues(null, null, null, 38, 3).mode);       // fresh install
        assertEquals(Mode.WARM, CooldownPolicy.fromValues(null, null, "hot", 38, 3).mode);
        Settings fifteen = CooldownPolicy.fromValues(null, null, "15", 38, 3);
        assertEquals(Mode.FIXED, fifteen.mode);
        assertEquals(15, fifteen.seconds);
        assertTrue(fifteen.enabled);
        assertFalse(CooldownPolicy.fromValues(null, null, "0", 38, 3).enabled);                // old "Off"
        assertEquals(Mode.TEMPERATURE, CooldownPolicy.fromValues(true, "temperature", "15", 99, 0).mode);
        assertEquals(50, CooldownPolicy.fromValues(true, "temperature", null, 99, 0).maxTempC);   // clamped
        assertEquals(1, CooldownPolicy.fromValues(true, "temperature", null, 99, 0).dropC);
    }

    @Test
    public void fixedWaitsUntilTheTimeSinceTheLastStepHasPassed()
    {
        Settings s = new Settings(true, Mode.FIXED, 30, 38, 3);
        assertTrue(CooldownPolicy.keepWaiting(s, 10_000, 1_000, 10_000, 0, NAN, NAN));
        assertFalse(CooldownPolicy.keepWaiting(s, 31_001, 1_000, 10_000, 0, NAN, NAN));
        assertFalse(CooldownPolicy.keepWaiting(s, 10_000, 0, 10_000, 3, NAN, NAN));   // nothing ran yet
    }

    @Test
    public void warmWaitsFromLightThermalStatusUpToTheCap()
    {
        Settings s = new Settings(true, Mode.WARM, 30, 38, 3);
        assertTrue(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 1, NAN, NAN));
        assertFalse(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 0, NAN, NAN));
        assertFalse(CooldownPolicy.keepWaiting(s, CooldownPolicy.MAX_WAIT_MS, 1, 0, 3, NAN, NAN));
    }

    @Test
    public void temperatureWaitsAboveTheLimitUntilItHasDropped()
    {
        Settings s = new Settings(true, Mode.TEMPERATURE, 30, 38, 3);
        assertFalse(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 2, 37.9, 37.9));   // under the limit: go on
        assertTrue(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 0, 39.5, 39.5));    // too hot: rest
        assertTrue(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 0, 37.0, 39.5));    // dropped 2.5 of 3
        assertFalse(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 0, 36.5, 39.5));   // dropped 3: resume
        assertFalse(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 0, NAN, NAN));     // no reading: never block
    }

    @Test
    public void switchedOffNeverWaits()
    {
        Settings s = new Settings(false, Mode.WARM, 30, 38, 3);
        assertFalse(CooldownPolicy.keepWaiting(s, 5_000, 1, 0, 4, 45, 45));
    }
}
