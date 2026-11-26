package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import org.junit.Test;

public class VoicePreferencesModeTest
{
    @Test
    public void explicitEngineWins()
    {
        assertEquals(VoiceMode.LOCAL_NEURAL, VoicePreferences.resolveMode("local_neural", false));
        assertEquals(VoiceMode.LOCAL_NEURAL, VoicePreferences.resolveMode("local_neural", true));
        assertEquals(VoiceMode.OPENAI, VoicePreferences.resolveMode("openai", false));
        assertEquals(VoiceMode.ON_DEVICE, VoicePreferences.resolveMode("system", true));
    }

    @Test
    public void unsetEngineFallsBackToLegacySwitch()
    {
        assertEquals(VoiceMode.OPENAI, VoicePreferences.resolveMode(null, true));
        assertEquals(VoiceMode.ON_DEVICE, VoicePreferences.resolveMode(null, false));
        assertEquals(VoiceMode.ON_DEVICE, VoicePreferences.resolveMode("bogus", false));
    }

    @Test
    public void engineValueRoundTrips()
    {
        for (VoiceMode mode : VoiceMode.values())
        {
            assertEquals(mode, VoicePreferences.resolveMode(VoicePreferences.engineValueFor(mode), false));
        }
    }

    @Test
    public void kittenEngineValueRoundTrips()
    {
        assertEquals(VoiceMode.KITTEN, VoicePreferences.resolveMode("kitten", false));
        assertEquals(VoiceMode.KITTEN, VoicePreferences.resolveMode("kitten", true));
        assertEquals("kitten", VoicePreferences.engineValueFor(VoiceMode.KITTEN));
    }
}
