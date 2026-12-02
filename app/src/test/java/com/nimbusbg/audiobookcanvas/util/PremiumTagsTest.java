package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PremiumTagsTest
{
    @Test
    public void sonioxText_moodAndEvents()
    {
        assertEquals("[angry] Stop [gasps] it!",
                PerformanceTags.sonioxText("angry", "Stop <gasp> it!", "Stop it!", false));
    }

    @Test
    public void sonioxText_droppedEvent_leavesNoGap()
    {
        assertEquals("Fine.", PerformanceTags.sonioxText(null, "Fine <scoff>.", "Fine.", false));
        assertEquals("Fine, really.",
                PerformanceTags.sonioxText(null, "Fine, <growl> really.", "Fine, really.", false));
        assertEquals("Er so.", PerformanceTags.sonioxText(null, "Er <um> so.", "Er so.", false));
    }

    @Test
    public void tagBetweenWordsWithNoSpaces_isAWordBreak()
    {
        assertEquals("Stop it", PerformanceTags.sonioxText(null, "Stop<scoff>it", "Stop it", false));
        assertEquals("Stop [gasps] it",
                PerformanceTags.elevenLabsText(null, "Stop<gasp>it", "Stop it", false));
        assertEquals("Stop [gasps] it.",
                PerformanceTags.elevenLabsText(null, "Stop<gasp>it.", "Stop it.", false));
    }

    @Test
    public void elevenLabsText_emphasisRemoved()
    {
        assertEquals("[warmly] I love you [sighs]",
                PerformanceTags.elevenLabsText("tender", "I (((love))) you <sigh>", "I love you", false));
    }

    @Test
    public void elevenLabsText_pauseIsShortPause_andScoffKept()
    {
        assertEquals("Well [short pause] no [scoffs].",
                PerformanceTags.elevenLabsText(null, "Well <pause> no <scoff>.", "Well no.", false));
    }

    @Test
    public void translated_moodOnly()
    {
        assertEquals("[sad] Върви",
                PerformanceTags.elevenLabsText("sad", "Go <sob>", "Върви", true));
        assertEquals("[sad] Върви",
                PerformanceTags.sonioxText("sad", "Go <sob>", "Върви", true));
    }

    @Test
    public void mundane_noTag()
    {
        assertEquals("Hi.", PerformanceTags.sonioxText("mundane", null, "Hi.", false));
        assertEquals("Hi.", PerformanceTags.elevenLabsText("mundane", null, "Hi.", false));
    }

    @Test
    public void unknownOrNullMood_noPrefix_andNullPerformanceUsesSpokenText()
    {
        assertEquals("Hi.", PerformanceTags.sonioxText("giddy", null, "Hi.", false));
        assertEquals("Hi.", PerformanceTags.elevenLabsText(null, null, "Hi.", false));
    }

    @Test
    public void moodsMapToTheTableTags()
    {
        assertEquals("[calm] x", PerformanceTags.sonioxText("contemplative", null, "x", false));
        assertEquals("[thoughtful] x", PerformanceTags.elevenLabsText("contemplative", null, "x", false));
        assertEquals("[warm] x", PerformanceTags.sonioxText("tender", null, "x", false));
        assertEquals("[happy] x", PerformanceTags.elevenLabsText("joyful", null, "x", false));
    }

    @Test
    public void leadingSonioxMoodTag_isTheMoodTagSonioxTextPutsInFront()
    {
        for (String mood : PerformanceTags.MOODS)
        {
            String tag = PerformanceTags.SONIOX_MOODS.get(mood);
            String text = PerformanceTags.sonioxText(mood, "Hi <sigh> there.", "Hi there.", false);
            assertEquals("mood " + mood, tag.isEmpty() ? null : tag,
                    PerformanceTags.leadingSonioxMoodTag(text));
        }
    }

    @Test
    public void leadingSonioxMoodTag_neverAnEventTag_norOneInsideTheText()
    {
        assertNull(PerformanceTags.leadingSonioxMoodTag("[sighs] Hi."));
        assertNull(PerformanceTags.leadingSonioxMoodTag("[pause] Hi."));
        assertNull(PerformanceTags.leadingSonioxMoodTag("Hi [calm] there."));
        assertNull(PerformanceTags.leadingSonioxMoodTag("[calm]"));
        assertNull(PerformanceTags.leadingSonioxMoodTag("Hi."));
        assertNull(PerformanceTags.leadingSonioxMoodTag(""));
    }

    @Test
    public void everyMoodAndEventIsMapped()
    {
        for (String mood : PerformanceTags.MOODS)
        {
            assertTrue("soniox mood " + mood, PerformanceTags.SONIOX_MOODS.containsKey(mood));
            assertTrue("elevenlabs mood " + mood, PerformanceTags.ELEVENLABS_MOODS.containsKey(mood));
        }
        for (String event : PerformanceTags.EVENTS)
        {
            assertTrue("soniox event " + event, PerformanceTags.SONIOX_EVENTS.containsKey(event));
            assertTrue("elevenlabs event " + event, PerformanceTags.ELEVENLABS_EVENTS.containsKey(event));
        }
    }
}
