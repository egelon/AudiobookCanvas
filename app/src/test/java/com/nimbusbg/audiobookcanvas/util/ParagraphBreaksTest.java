package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Where a book's paragraphs start, for the layouts the importers produce ({@link ParagraphBreaks}). */
public class ParagraphBreaksTest
{
    /** The paragraphs' first words, which are easier to read than offsets. */
    private static List<String> openings(String text)
    {
        List<String> out = new ArrayList<>();
        for (int s : ParagraphBreaks.starts(text)) { out.add(text.substring(s).split("\\s", 2)[0]); }
        return out;
    }

    @Test
    public void oneParagraphPerLine_everyLineIsAParagraph()
    {
        // EPUB and DOCX: a line per paragraph, a blank line between two documents, a heading now and then
        String text = "Chapter One\nMira sat down. The road was empty.\n“We rest here,” she said.\n“No.”\n\n"
                + "Tobin walked on.\n   “Wait!”\n";
        assertEquals(List.of("Chapter", "Mira", "“We", "“No.”", "Tobin", "“Wait!”"), openings(text));
    }

    @Test
    public void hardWrappedText_onlyBlankLinesCount()
    {
        String text = "Mira sat down on the wall because the\nroad was empty and the wind had turned.\nShe was cold.\n\n"
                + "“We rest here,” she said, and\nTobin shook his\r\nhead.\r\n\r\nThen it rained on\nthem both.\n";
        assertEquals(List.of("Mira", "“We", "Then"), openings(text));
    }

    @Test
    public void hardWrappedTextWithoutBlankLines_isNotKnown()
    {
        // a PDF: the lines of the page, nothing between two paragraphs
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 100; i++) { sb.append("the road went on and on and nobody\nwalked there. She sat\n"); }
        assertNull(ParagraphBreaks.starts(sb.toString()));
    }

    @Test
    public void bulgarianDialogue_linesAreParagraphs()
    {
        assertEquals(List.of("Пътникът", "—", "—", "Тобин"), openings("Пътникът спря.\n— Да спрем тук — каза Мира.\n"
                + "— Не.\nТобин продължи.\n"));
    }

    @Test
    public void emptyAndOneLineTexts()
    {
        assertArrayEquals(new int[0], ParagraphBreaks.starts(" \n \n"));
        assertArrayEquals(new int[]{2}, ParagraphBreaks.starts("  One line"));
    }

    @Test
    public void storedForm_roundTrips_andRefusesWhatIsNotARisingList()
    {
        for (int[] starts : new int[][]{{}, {0}, {0, 57, 190}})
        {
            assertArrayEquals(starts, ParagraphBreaks.decode(ParagraphBreaks.encode(starts)));
        }
        assertNull(ParagraphBreaks.encode(null));
        for (String bad : new String[]{null, "a", "1,,2", "5,5", "7,3", "-1"}) { assertNull(bad, ParagraphBreaks.decode(bad)); }
    }
}
