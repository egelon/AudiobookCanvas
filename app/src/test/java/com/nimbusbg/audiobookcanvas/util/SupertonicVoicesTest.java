package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SupertonicVoicesTest
{
    @Test
    public void sidOrderIsFemaleThenMale()
    {
        assertEquals(0, SupertonicVoices.sidFor("st3:F1"));
        assertEquals(4, SupertonicVoices.sidFor("st3:F5"));
        assertEquals(5, SupertonicVoices.sidFor("st3:M1"));
        assertEquals(9, SupertonicVoices.sidFor("st3:M5"));
        assertEquals(-1, SupertonicVoices.sidFor("alloy"));
        assertEquals(-1, SupertonicVoices.sidFor(null));
    }

    @Test
    public void recognisesOnlyCatalogVoices()
    {
        assertTrue(SupertonicVoices.isSupertonicVoice("st3:M2"));
        assertTrue(SupertonicVoices.isSupertonicVoice(" st3:F3 "));
        assertFalse(SupertonicVoices.isSupertonicVoice("st3:M6"));
        assertFalse(SupertonicVoices.isSupertonicVoice("cedar"));
        assertFalse(SupertonicVoices.isSupertonicVoice("en-us-x-tpd-network"));
        assertFalse(SupertonicVoices.isSupertonicVoice(null));
    }

    @Test
    public void genderPoolsRoundRobin()
    {
        assertEquals("st3:M1", SupertonicVoices.voiceForGender("male", 0));
        assertEquals("st3:M2", SupertonicVoices.voiceForGender("Male", 1));
        assertEquals("st3:M1", SupertonicVoices.voiceForGender("male", 5));
        assertEquals("st3:F3", SupertonicVoices.voiceForGender("female", 2));
        assertEquals("st3:M1", SupertonicVoices.voiceForGender("unknown", 5));
        assertEquals("st3:F1", SupertonicVoices.voiceForGender(null, -10));
    }

    @Test
    public void defaultVoiceIsStableAndGenderAppropriate()
    {
        String first = SupertonicVoices.defaultVoiceFor("Elena", "female", false);
        assertEquals(first, SupertonicVoices.defaultVoiceFor("Elena", "female", false));
        assertTrue(SupertonicVoices.FEMALE_VOICES.contains(first));
        assertTrue(SupertonicVoices.MALE_VOICES.contains(
                SupertonicVoices.defaultVoiceFor("Ivan", "male", false)));
        assertEquals(SupertonicVoices.NARRATOR_VOICE,
                SupertonicVoices.defaultVoiceFor("Narrator", "none", true));
    }

    @Test
    public void mapsAppLanguageCodes()
    {
        assertEquals("bg", SupertonicVoices.langFor("bg_BG"));
        assertEquals("en", SupertonicVoices.langFor("en_US"));
        assertEquals("en", SupertonicVoices.langFor("en-GB"));
        assertEquals("en", SupertonicVoices.langFor("EN"));
        assertEquals("pt", SupertonicVoices.langFor("pt_BR"));
        assertNull(SupertonicVoices.langFor("zh_CN"));
        assertNull(SupertonicVoices.langFor(""));
        assertNull(SupertonicVoices.langFor(null));
    }

    @Test
    public void displayNames()
    {
        assertEquals("Female 2", SupertonicVoices.displayName("st3:F2"));
        assertEquals("Male 5", SupertonicVoices.displayName("st3:M5"));
        assertEquals("alloy", SupertonicVoices.displayName("alloy"));
    }
}
