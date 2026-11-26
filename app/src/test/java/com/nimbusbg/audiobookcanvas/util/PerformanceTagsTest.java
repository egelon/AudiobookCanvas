package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PerformanceTagsTest
{
    @Test
    public void acceptsMarkupThatStripsToTheLine()
    {
        assertEquals("I suppose <sigh> we have no choice.",
                PerformanceTags.sanitize("I suppose <sigh> we have no choice.", "I suppose we have no choice."));
    }

    @Test
    public void rejectsChangedWords()
    {
        assertNull(PerformanceTags.sanitize("I guess <sigh> we have no choice.", "I suppose we have no choice."));
    }

    @Test
    public void rejectsUnbalancedEmphasis()
    {
        assertNull(PerformanceTags.sanitize("I told you (((never to open it.", "I told you never to open it."));
    }

    @Test
    public void rejectsNestedEmphasis()
    {
        assertNull(PerformanceTags.sanitize("I (((told (((you))) never)))", "I told you never"));
    }

    @Test
    public void rejectsStrayClosingEmphasis()
    {
        assertNull(PerformanceTags.sanitize("I told you))) never", "I told you never"));
    }

    @Test
    public void acceptsBalancedEmphasis()
    {
        assertEquals("I (((never))) did.", PerformanceTags.sanitize("I (((never))) did.", "I never did."));
    }

    @Test
    public void unknownTagsAreRemovedNotFatal()
    {
        assertEquals("Fine. <sigh> Go.", PerformanceTags.sanitize("Fine. <shrug> <sigh> Go.", "Fine. Go."));
    }

    @Test
    public void blankPerformanceIsNull()
    {
        assertNull(PerformanceTags.sanitize("  ", "Hi."));
        assertNull(PerformanceTags.sanitize(null, "Hi."));
    }

    @Test
    public void eventBeforePunctuationLeavesNoStraySpace()
    {
        assertEquals("I suppose <sigh>.", PerformanceTags.sanitize("I suppose <sigh>.", "I suppose."));
    }

    @Test
    public void literalBracketsInBookTextAreNotTags()
    {
        String line = "He typed <b> and [sic] into the box.";
        assertEquals("[sad] " + line, PerformanceTags.kittenText("sad", null, line, false));
        assertNull(PerformanceTags.sanitize("He typed and [sic] into the box.", line));
    }

    @Test
    public void kittenTranslatedGetsMoodOnly()
    {
        assertEquals("[sad] Предполагам.",
                PerformanceTags.kittenText("sad", "I suppose <sigh>.", "Предполагам.", true));
    }

    @Test
    public void kittenUsesPerformanceWhenPresent()
    {
        assertEquals("[sad] I suppose <sigh>.",
                PerformanceTags.kittenText("sad", "I suppose <sigh>.", "I suppose.", false));
    }

    @Test
    public void kittenNoMoodNoPrefix()
    {
        assertEquals("Hello.", PerformanceTags.kittenText(null, null, "Hello.", false));
    }

    @Test
    public void openAiNotesDescribeCues()
    {
        assertEquals("weary. Sigh after 'I suppose'. Stress 'never'.",
                PerformanceTags.openAiInstructions("weary", "I suppose <sigh> I said (((never)))."));
    }

    @Test
    public void openAiLineStartAndNulls()
    {
        assertEquals("Start with a pause.", PerformanceTags.openAiInstructions(null, "<pause> Well."));
        assertEquals("Hesitate ('um') after 'a b c'.", PerformanceTags.openAiInstructions("", "x a b c <um> d"));
        assertNull(PerformanceTags.openAiInstructions(" ", null));
        assertEquals("tired", PerformanceTags.openAiInstructions(" tired ", null));
    }

    @Test
    public void moodNormalisation()
    {
        assertEquals("sad", PerformanceTags.normalizeMood(" Sad "));
        assertNull(PerformanceTags.normalizeMood("melancholy"));
        assertNull(PerformanceTags.normalizeMood(""));
        assertNull(PerformanceTags.normalizeMood(null));
    }

    @Test
    public void stripRemovesEventsAndUnwrapsEmphasis()
    {
        assertEquals("I suppose, I said never.",
                PerformanceTags.strip("I suppose <sigh>, I said (((never)))."));
    }

    @Test
    public void unknownTagBeforePunctuationIsNotFatal()
    {
        assertEquals("so.", PerformanceTags.sanitize("so <shrug>.", "so."));
        assertEquals("I suppose <sigh>.", PerformanceTags.sanitize("I suppose <sigh> <shrug>.", "I suppose."));
    }

    @Test
    public void eventBeforeClosingQuoteOrBracket()
    {
        assertEquals("\"I suppose <sigh>\"", PerformanceTags.sanitize("\"I suppose <sigh>\"", "\"I suppose\""));
        assertEquals("(so <gasp>)", PerformanceTags.sanitize("(so <gasp>)", "(so)"));
        assertEquals("“Yes <laugh>”", PerformanceTags.sanitize("“Yes <laugh>”", "“Yes”"));
    }

    @Test
    public void whitespaceNormalisationIsUnicodeAware()
    {
        String line = "I suppose so. ";
        assertEquals("I suppose <sigh> so.", PerformanceTags.sanitize("I suppose <sigh> so.", line));
    }

    @Test
    public void openAiEventInsideEmphasisYieldsBothCues()
    {
        assertEquals("Sigh after 'I never'. Stress 'never'.",
                PerformanceTags.openAiInstructions(null, "I (((never <sigh>))) did."));
    }

    @Test
    public void openAiWordingForUmAndContext()
    {
        assertEquals("Start with a hesitation ('um').", PerformanceTags.openAiInstructions(null, "<um> well"));
        assertEquals("Pause after 'I suppose'.", PerformanceTags.openAiInstructions(null, "I suppose, <pause> so"));
    }
}
