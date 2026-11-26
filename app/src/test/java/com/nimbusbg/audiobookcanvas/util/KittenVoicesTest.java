package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KittenVoicesTest
{
    @Test
    public void kittenEnglishOnly()
    {
        assertTrue(KittenVoices.supportsLanguage("en_US"));
        assertTrue(KittenVoices.supportsLanguage("en-GB"));
        assertTrue(KittenVoices.supportsLanguage("en"));
        assertFalse(KittenVoices.supportsLanguage("bg_BG"));
        assertFalse(KittenVoices.supportsLanguage(null));
    }

    @Test
    public void catalogSizesAndNarrator()
    {
        assertEquals(8, KittenVoices.FEMALE_VOICES.size());
        assertEquals(8, KittenVoices.MALE_VOICES.size());
        assertEquals("kit:AudiobookNarratorFemale", KittenVoices.NARRATOR_VOICE);
        assertTrue(KittenVoices.isKittenVoice(KittenVoices.NARRATOR_VOICE));
    }

    @Test
    public void recognisesOnlyCatalogVoices()
    {
        assertTrue(KittenVoices.isKittenVoice("kit:Bella"));
        assertTrue(KittenVoices.isKittenVoice(" kit:Bruno "));
        assertFalse(KittenVoices.isKittenVoice("kit:../../etc"));
        assertFalse(KittenVoices.isKittenVoice("Bella"));
        assertFalse(KittenVoices.isKittenVoice("st3:F1"));
        assertFalse(KittenVoices.isKittenVoice(null));
    }

    @Test
    public void voiceNameStripsPrefixAndDisplayName()
    {
        assertEquals("Bella", KittenVoices.voiceName("kit:Bella"));
        assertEquals("Bella", KittenVoices.voiceName(" kit:Bella "));
        assertEquals("Bella", KittenVoices.displayName("kit:Bella"));
        assertEquals("cedar", KittenVoices.displayName("cedar"));
    }

    @Test
    public void voiceForGenderRotatesWithinPool()
    {
        assertEquals(KittenVoices.MALE_VOICES.get(0), KittenVoices.voiceForGender("male", 0));
        assertEquals(KittenVoices.MALE_VOICES.get(1), KittenVoices.voiceForGender("Male", 9));
        assertEquals(KittenVoices.FEMALE_VOICES.get(7), KittenVoices.voiceForGender("female", -1));
        assertTrue(KittenVoices.isKittenVoice(KittenVoices.voiceForGender("unknown", 5)));
    }

    @Test
    public void defaultVoiceIsStableAndNarratorSpecial()
    {
        assertEquals(KittenVoices.NARRATOR_VOICE, KittenVoices.defaultVoiceFor("Narrator", "none", true));
        assertEquals(KittenVoices.defaultVoiceFor("Anna", "female", false),
                KittenVoices.defaultVoiceFor("Anna", "female", false));
        assertTrue(KittenVoices.FEMALE_VOICES.contains(KittenVoices.defaultVoiceFor("Anna", "female", false)));
    }
}
