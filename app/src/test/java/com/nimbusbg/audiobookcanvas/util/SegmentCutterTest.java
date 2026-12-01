package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Pure-JVM tests of {@link SegmentCutter}. Unless a test says otherwise, size = number of words. */
public class SegmentCutterTest
{
    private static final SegmentCutter.Measure WORDS = text ->
    {
        String trimmed = text.trim();
        return trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
    };

    private static final SegmentCutter.Measure CHARACTERS = text -> text.trim().length();

    @Test
    public void textWithinTheBudget_isOnePiece()
    {
        String text = "One two three.\n\nFour five six.";
        assertEquals(Collections.singletonList(text), SegmentCutter.cut(text, 6, WORDS));
    }

    @Test
    public void textOverTheBudget_isCutAtEveryParagraphBreak()
    {
        // Two paragraphs would fit one piece (6 words), but a paragraph is the unit.
        assertEquals(
                Arrays.asList("A a a.\n\n", "B b b.\n \n", "C c c."),
                SegmentCutter.cut("A a a.\n\nB b b.\n \nC c c.", 6, WORDS));
    }

    @Test
    public void windowsLineEndings_areParagraphBreaksToo()
    {
        assertEquals(
                Arrays.asList("A a a.\r\n\r\n", "B b b.\r\n\r\n", "C c c.\r\n"),
                SegmentCutter.cut("A a a.\r\n\r\nB b b.\r\n\r\nC c c.\r\n", 4, WORDS));
    }

    @Test
    public void paragraphOverTheBudget_isCutAtLineBreaksThatEndASentence()
    {
        // A hard-wrapped paragraph: the breaks after "two" and "six" are only line wraps.
        assertEquals(
                Arrays.asList("One two\nthree four.\n", "Five six\nseven eight.\n\n", "Nine."),
                SegmentCutter.cut("One two\nthree four.\nFive six\nseven eight.\n\nNine.", 5, WORDS));
    }

    @Test
    public void textWithoutBlankLines_isCutAtLineBreaksThatEndASentence()
    {
        // One paragraph per line, no blank lines between them.
        assertEquals(
                Arrays.asList("A a a.\n", "B b b!\n", "C c c?\"\n", "D d d."),
                SegmentCutter.cut("A a a.\nB b b!\nC c c?\"\nD d d.", 6, WORDS));
    }

    @Test
    public void lineOverTheBudget_isCutIntoAsFewPiecesAsFit_atSentenceEnds()
    {
        assertEquals(
                Arrays.asList("A b. C d. ", "E f. G h."),
                SegmentCutter.cut("A b. C d. E f. G h.", 5, WORDS));
    }

    @Test
    public void aClosingQuoteAfterTheFullStop_belongsToItsSentence()
    {
        assertEquals(
                Arrays.asList("She said, \"Go.\" He went. ", "Then he came back."),
                SegmentCutter.cut("She said, \"Go.\" He went. Then he came back.", 5, WORDS));
    }

    @Test
    public void cyrillicSentences_areCutAtSentenceEnds()
    {
        assertEquals(
                Arrays.asList("Пътят беше празен. ", "Никой не идваше… ", "Тобин продължи напред."),
                SegmentCutter.cut("Пътят беше празен. Никой не идваше… Тобин продължи напред.", 4, WORDS));
    }

    @Test
    public void sentenceOverTheBudget_isCutAtWhitespace_neverInsideAWord()
    {
        assertEquals(
                Arrays.asList("one two three ", "four five six ", "seven"),
                SegmentCutter.cut("one two three four five six seven", 3, WORDS));
    }

    @Test
    public void wordOverTheBudget_staysWhole()
    {
        assertEquals(
                Arrays.asList("ab ", "abcdefghij ", "kl mn"),
                SegmentCutter.cut("ab abcdefghij kl mn", 5, CHARACTERS));
    }

    @Test
    public void aSizeThatGrowsWhenSentencesAreJoined_stillFitsTheBudget()
    {
        // Like tokens: the size of two joined sentences is not the sum of their sizes.
        SegmentCutter.Measure joinsCost = text ->
        {
            String trimmed = text.trim();
            int joins = trimmed.split("\\. ", -1).length - 1;
            return WORDS.of(trimmed) + joins;
        };
        List<String> pieces = SegmentCutter.cut("A b. C d. E f. G h.", 4, joinsCost);
        assertEquals(Arrays.asList("A b. ", "C d. ", "E f. ", "G h."), pieces);
    }

    @Test
    public void piecesJoinBackToTheText_fitTheBudget_andAreNeverBlank()
    {
        String[] texts = {
                "  Leading space. And more words here.\n\n\nThree breaks. Tab\there.\r\n\r\nEnd  ",
                "One two\nthree four.\nFive six\nseven eight.\n\nNine ten eleven twelve thirteen fourteen.",
                "Камък номер едно стоеше накриво. Никой не косеше тревата.\nВторият ред е тук.\n",
                "no punctuation at all just a long run of words without any end in sight\n",
                "\n\n\n",
                "",
        };
        for (String text : texts)
        {
            for (int budget = 1; budget <= 8; budget++)
            {
                List<String> pieces = SegmentCutter.cut(text, budget, WORDS);
                assertEquals("budget " + budget, text, String.join("", pieces));
                for (String piece : pieces)
                {
                    assertTrue("budget " + budget + " piece '" + piece + "'", WORDS.of(piece) <= budget);
                    if (!text.trim().isEmpty())
                    {
                        assertFalse("blank piece at budget " + budget, piece.trim().isEmpty());
                    }
                }
            }
        }
    }
}
