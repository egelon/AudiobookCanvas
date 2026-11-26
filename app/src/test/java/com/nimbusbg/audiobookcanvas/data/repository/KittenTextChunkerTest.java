package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.util.PerformanceTags;

import org.junit.Test;

import java.util.List;

public class KittenTextChunkerTest
{
    @Test
    public void longParagraphSplitsAtSentencesAndKeepsMood()
    {
        String s = "[sad] " + "This is a sentence that goes on. ".repeat(20).trim();
        List<String> parts = KittenTextChunker.split(s, 380);
        assertTrue(parts.size() > 1);
        for (String p : parts)
        {
            assertTrue(p.startsWith("[sad] "));
            assertTrue(p.length() <= 380 + 6);
            assertTrue("cut at a sentence end: " + p, p.endsWith("."));
        }
        assertEquals(PerformanceTags.strip(s.substring(6)), String.join(" ", parts).replace("[sad] ", "").trim());
    }

    @Test
    public void neverSplitsInsideMarkup()
    {
        // Apart from index 370, the only space at or before index 380 is inside (((two words))).
        String s = "y".repeat(370) + " (((two words))) end.";
        assertTrue(s.length() > 380);
        List<String> parts = KittenTextChunker.split(s, 380);
        assertEquals(List.of("y".repeat(370), "(((two words))) end."), parts);
    }

    @Test
    public void neverSplitsInsideEventTag()
    {
        String s = "y".repeat(375) + " <long sigh> and then more words follow.";
        List<String> parts = KittenTextChunker.split(s, 380);
        assertTrue(parts.size() > 1);
        for (String p : parts)
        {
            assertEquals(p, p.indexOf('<') >= 0, p.indexOf('>') >= 0);
        }
    }

    @Test
    public void fallsBackToClauseThenSpace()
    {
        String clause = "word ".repeat(50).trim() + ", " + "more ".repeat(40).trim();
        List<String> parts = KittenTextChunker.split(clause, 380);
        assertTrue(parts.get(0).endsWith(","));

        String noPunct = "word ".repeat(100).trim();
        List<String> parts2 = KittenTextChunker.split(noPunct, 380);
        assertTrue(parts2.size() > 1);
        for (String p : parts2)
        {
            assertTrue(p.length() <= 380);
            assertFalse(p.startsWith(" ") || p.endsWith(" "));
        }
        assertEquals(noPunct, String.join(" ", parts2));
    }

    @Test
    public void shortTextIsOneChunk()
    {
        assertEquals(List.of("Hi."), KittenTextChunker.split("Hi.", 380));
        assertEquals(List.of("[joyful] Hi."), KittenTextChunker.split("[joyful] Hi.", 380));
    }

    @Test
    public void onlyKnownMoodsAreRePrefixed()
    {
        String s = "[sic] " + "This is a sentence that goes on. ".repeat(20).trim();
        List<String> parts = KittenTextChunker.split(s, 380);
        assertTrue(parts.get(0).startsWith("[sic] "));
        assertFalse(parts.get(1).startsWith("[sic]"));
    }
}
