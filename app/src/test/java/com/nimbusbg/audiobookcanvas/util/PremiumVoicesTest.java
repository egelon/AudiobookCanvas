package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class PremiumVoicesTest
{
    @Test
    public void sonioxVoiceForGender_cyclesWithinPool()
    {
        List<String> f = SonioxVoices.FEMALE_VOICES;
        List<String> m = SonioxVoices.MALE_VOICES;
        for (int i = 0; i < 2 * f.size(); i++)
        {
            assertEquals(f.get(i % f.size()), SonioxVoices.voiceForGender("female", i));
        }
        for (int i = 0; i < 2 * m.size(); i++)
        {
            assertEquals(m.get(i % m.size()), SonioxVoices.voiceForGender("MALE", i));
        }
        assertTrue(SonioxVoices.ALL_VOICES.contains(SonioxVoices.voiceForGender("none", 3)));
        assertTrue(SonioxVoices.voiceForGender(null, -1) != null);
    }

    @Test
    public void elevenLabsVoiceForGender_cyclesWithinPool()
    {
        List<String> f = ElevenLabsVoices.FEMALE_VOICES;
        List<String> m = ElevenLabsVoices.MALE_VOICES;
        for (int i = 0; i < 2 * f.size(); i++)
        {
            assertEquals(f.get(i % f.size()), ElevenLabsVoices.voiceForGender("female", i));
        }
        for (int i = 0; i < 2 * m.size(); i++)
        {
            assertEquals(m.get(i % m.size()), ElevenLabsVoices.voiceForGender("male", i));
        }
        assertTrue(ElevenLabsVoices.ALL_VOICES.contains(ElevenLabsVoices.voiceForGender("unknown", 5)));
    }

    @Test
    public void prefixesAreRecognised()
    {
        assertTrue(SonioxVoices.isSonioxVoice("snx:Maya"));
        assertFalse(SonioxVoices.isSonioxVoice("Maya"));
        assertFalse(SonioxVoices.isSonioxVoice("snx:../x"));
        assertFalse(SonioxVoices.isSonioxVoice(null));
        assertFalse(SonioxVoices.isSonioxVoice("el:JBFqnCBsd6RMkjVDRZzb"));
        assertTrue(ElevenLabsVoices.isElevenLabsVoice("el:JBFqnCBsd6RMkjVDRZzb"));
        assertFalse(ElevenLabsVoices.isElevenLabsVoice("JBFqnCBsd6RMkjVDRZzb"));
        assertFalse(ElevenLabsVoices.isElevenLabsVoice("kit:Bella"));
        assertFalse(ElevenLabsVoices.isElevenLabsVoice(null));
    }

    @Test
    public void voiceNameStripsPrefix_andDisplayNameMapsIds()
    {
        assertEquals("JBFqnCBsd6RMkjVDRZzb", ElevenLabsVoices.voiceName("el:JBFqnCBsd6RMkjVDRZzb"));
        assertEquals("George", ElevenLabsVoices.displayName("el:JBFqnCBsd6RMkjVDRZzb"));
        assertEquals("cedar", ElevenLabsVoices.displayName("cedar"));
        assertEquals("Maya", SonioxVoices.voiceName("snx:Maya"));
        assertEquals("Maya", SonioxVoices.displayName("snx:Maya"));
    }

    @Test
    public void narratorIsInAllVoices_andPoolsHaveAtLeastThreePerGender()
    {
        assertTrue(SonioxVoices.ALL_VOICES.contains(SonioxVoices.NARRATOR_VOICE));
        assertTrue(ElevenLabsVoices.ALL_VOICES.contains(ElevenLabsVoices.NARRATOR_VOICE));
        assertEquals("snx:Daniel", SonioxVoices.NARRATOR_VOICE);
        assertEquals("el:JBFqnCBsd6RMkjVDRZzb", ElevenLabsVoices.NARRATOR_VOICE);
        assertTrue(SonioxVoices.FEMALE_VOICES.size() >= 3);
        assertTrue(SonioxVoices.MALE_VOICES.size() >= 3);
        assertTrue(ElevenLabsVoices.FEMALE_VOICES.size() >= 3);
        assertTrue(ElevenLabsVoices.MALE_VOICES.size() >= 3);
    }

    @Test
    public void defaultVoiceFor_isStablePerName_andNarratorGetsNarratorVoice()
    {
        assertEquals(SonioxVoices.NARRATOR_VOICE, SonioxVoices.defaultVoiceFor("x", "male", true));
        assertEquals(ElevenLabsVoices.NARRATOR_VOICE, ElevenLabsVoices.defaultVoiceFor(null, null, true));
        assertEquals(SonioxVoices.defaultVoiceFor("Anna", "female", false),
                SonioxVoices.defaultVoiceFor("Anna", "female", false));
        assertTrue(SonioxVoices.FEMALE_VOICES.contains(SonioxVoices.defaultVoiceFor("Anna", "female", false)));
        assertTrue(ElevenLabsVoices.MALE_VOICES.contains(ElevenLabsVoices.defaultVoiceFor("Bob", "male", false)));
    }
}
