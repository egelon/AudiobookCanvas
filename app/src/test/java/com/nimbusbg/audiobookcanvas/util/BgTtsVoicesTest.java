package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.bgtts.BgTtsEngine;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class BgTtsVoicesTest
{
    @Test
    public void catalog_isTheModelsFiveVoices_inItsOrder()
    {
        assertEquals(BgTtsEngine.VOICES.size(), BgTtsVoices.ALL_VOICES.size());
        for (int i = 0; i < BgTtsVoices.ALL_VOICES.size(); i++)
        {
            String id = BgTtsVoices.ALL_VOICES.get(i);
            assertTrue(id.startsWith(BgTtsVoices.PREFIX));
            assertEquals(i, BgTtsEngine.voiceIndex(BgTtsVoices.voiceName(id)));
        }
        Set<String> pools = new HashSet<>(BgTtsVoices.FEMALE_VOICES);
        pools.addAll(BgTtsVoices.MALE_VOICES);
        assertEquals(new HashSet<>(BgTtsVoices.ALL_VOICES), pools);
        assertTrue(BgTtsVoices.isBgVoice(BgTtsVoices.NARRATOR_VOICE));
    }

    @Test
    public void onlyCatalogIdsAreVoices()
    {
        assertTrue(BgTtsVoices.isBgVoice(" bg2:man2 "));
        assertFalse(BgTtsVoices.isBgVoice("man2"));
        assertFalse(BgTtsVoices.isBgVoice("bg2:../man"));
        assertFalse(BgTtsVoices.isBgVoice("kit:Bella"));
        assertFalse(BgTtsVoices.isBgVoice(null));
    }

    @Test
    public void displayNames()
    {
        assertEquals("Woman 1", BgTtsVoices.displayName("bg2:woman"));
        assertEquals("Man 1", BgTtsVoices.displayName("bg2:man"));
        assertEquals("Woman 3", BgTtsVoices.displayName("bg2:woman3"));
        assertEquals("Man 2", BgTtsVoices.displayName("bg2:man2"));
        assertEquals("alloy", BgTtsVoices.displayName("alloy"));
    }

    @Test
    public void defaults_followGender_andAreStable()
    {
        assertEquals(BgTtsVoices.NARRATOR_VOICE, BgTtsVoices.defaultVoiceFor("Narrator", "none", true));
        String ivan = BgTtsVoices.defaultVoiceFor("Иван", "male", false);
        assertTrue(BgTtsVoices.MALE_VOICES.contains(ivan));
        assertEquals(ivan, BgTtsVoices.defaultVoiceFor(" Иван ", "male", false));
        assertTrue(BgTtsVoices.FEMALE_VOICES.contains(BgTtsVoices.defaultVoiceFor("Мария", "Female", false)));
        assertTrue(BgTtsVoices.isBgVoice(BgTtsVoices.voiceForGender("unknown", -7)));
    }

    @Test
    public void bulgarianOnly()
    {
        assertTrue(BgTtsVoices.supportsLanguage("bg_BG"));
        assertTrue(BgTtsVoices.supportsLanguage("bg-BG"));
        assertTrue(BgTtsVoices.supportsLanguage("BG"));
        assertFalse(BgTtsVoices.supportsLanguage("en_US"));
        assertFalse(BgTtsVoices.supportsLanguage(null));
    }
}
