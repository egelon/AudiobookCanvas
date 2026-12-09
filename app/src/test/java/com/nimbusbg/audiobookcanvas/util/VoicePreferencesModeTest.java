package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
            if (mode == VoiceMode.BG_NEURAL)
            {
                continue;   // never a Settings choice: what an on-device model choice means for Bulgarian
            }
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

    @Test
    public void premiumEnginesResolveAndRoundTrip()
    {
        assertEquals(VoiceMode.SONIOX, VoicePreferences.resolveMode("soniox", false));
        assertEquals(VoiceMode.SONIOX, VoicePreferences.resolveMode("soniox", true));
        assertEquals(VoiceMode.ELEVENLABS, VoicePreferences.resolveMode("elevenlabs", false));
        assertEquals("soniox", VoicePreferences.engineValueFor(VoiceMode.SONIOX));
        assertEquals("elevenlabs", VoicePreferences.engineValueFor(VoiceMode.ELEVENLABS));
    }

    @Test
    public void isPremium_onlyTheTwoCloudProviders()
    {
        assertTrue(VoicePreferences.isPremium(VoiceMode.SONIOX));
        assertTrue(VoicePreferences.isPremium(VoiceMode.ELEVENLABS));
        assertFalse(VoicePreferences.isPremium(VoiceMode.KITTEN));
        assertFalse(VoicePreferences.isPremium(VoiceMode.OPENAI));
        assertFalse(VoicePreferences.isPremium(VoiceMode.ON_DEVICE));
        assertFalse(VoicePreferences.isPremium(VoiceMode.LOCAL_NEURAL));
    }
}
