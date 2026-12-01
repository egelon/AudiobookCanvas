package com.nimbusbg.audiobookcanvas.data.repository;

import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_CLOSE;
import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_OPEN;
import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.DASH;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;

/**
 * Texts whose segments all fit the chunk size must chunk exactly as they did before oversized
 * segments were cut: the same chunk strings, byte for byte (the canonical source file and every
 * stored byte offset are derived from them).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChunkCompatibilityTest
{
    private static final int BUDGET = 500;

    private Application app;

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        ChunkTestSupport.setBudget(app, BUDGET);
    }

    // ---- hand-written anchors (they also pin the copy of the old chunker) -------------------

    @Test
    public void curlyQuotes_smallText_isOneLinePerSpeechAndNarrationRun()
    {
        String text = "The road was empty.\n\nMira stopped. “We rest here,” she said.\n"
                + "“No.” Tobin walked on.\n";
        List<String> expected = Arrays.asList(
                "The road was empty. Mira stopped.",
                "“We rest here,”",
                "she said.",
                "“No.”",
                "Tobin walked on.");
        assertEquals(expected, new TextFileRepository(app).processText(text, CURLY_OPEN, CURLY_CLOSE));
        assertEquals(expected, ChunkTestSupport.Legacy.segments(text, CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void emDash_smallText_isOneLinePerParagraphAndDashRun()
    {
        String text = "Пътят беше празен.\n— Спираме тук — каза Мира. — Бурята идва.\n"
                + "Тобин продължи.\n";
        List<String> expected = Arrays.asList(
                "Пътят беше празен.",
                "— Спираме тук",
                "каза Мира.",
                "— Бурята идва.",
                "Тобин продължи.");
        assertEquals(expected, new TextFileRepository(app).processText(text, DASH, DASH));
        assertEquals(expected, ChunkTestSupport.Legacy.segments(text, DASH, DASH));
    }

    // ---- whole books, compared with the old chunker byte for byte ---------------------------

    @Test
    public void curlyQuoteBook_chunksAsBefore() throws Exception
    {
        assertChunksAsBefore(ChunkTestSupport.story(40, "“", "”", "\n\n"), CURLY_OPEN, CURLY_CLOSE);
    }

    @Test
    public void curlyQuoteBook_withWindowsLineEndingsAndTabs_chunksAsBefore() throws Exception
    {
        assertChunksAsBefore(ChunkTestSupport.story(40, "“", "”", "\r\n\t"), CURLY_OPEN, CURLY_CLOSE);
    }

    @Test
    public void curlyQuoteBook_hardWrapped_chunksAsBefore() throws Exception
    {
        assertChunksAsBefore(
                ChunkTestSupport.hardWrap(ChunkTestSupport.story(40, "“", "”", "\n\n"), 70),
                CURLY_OPEN, CURLY_CLOSE);
    }

    @Test
    public void curlyQuoteBook_thatAlsoHoldsStraightQuotes_chunksAsBefore() throws Exception
    {
        // The language's marks are in the text, so straight quotes are NOT read as dialogue.
        String text = ChunkTestSupport.story(20, "“", "”", "\n\n")
                + "They called it the \"lantern road\". \"Nobody knows why,\" said the innkeeper.\n\n"
                + ChunkTestSupport.story(20, "“", "”", "\n\n");
        assertChunksAsBefore(text, CURLY_OPEN, CURLY_CLOSE);
    }

    @Test
    public void emDashBook_chunksAsBefore() throws Exception
    {
        assertChunksAsBefore(ChunkTestSupport.bulgarianStory(40, "\n"), DASH, DASH);
    }

    @Test
    public void emDashBook_withWindowsLineEndingsAndBlankLines_chunksAsBefore() throws Exception
    {
        assertChunksAsBefore(ChunkTestSupport.bulgarianStory(40, "\r\n\r\n"), DASH, DASH);
    }

    @Test
    public void emDashBook_withoutDialogue_inParagraphs_chunksAsBefore() throws Exception
    {
        assertChunksAsBefore(ChunkTestSupport.bulgarianNarration(120, "\n"), DASH, DASH);
    }

    @Test
    public void emDashBook_thatHoldsStraightQuotes_chunksAsBefore() throws Exception
    {
        // Straight quotes are never read as dialogue in a dash language.
        assertChunksAsBefore(ChunkTestSupport.story(40, "\"", "\"", "\n"), DASH, DASH);
    }

    private void assertChunksAsBefore(String text, char start, char end) throws Exception
    {
        List<String> before = ChunkTestSupport.Legacy.chunks(text, start, end, BUDGET);
        assertTrue("the fixture must need several chunks, got " + before.size(), before.size() > 2);
        for (String chunk : before)
        {
            assertTrue("the fixture must fit the budget", ChunkTestSupport.chunkTokens(chunk) <= BUDGET);
        }
        assertEquals(before, ChunkTestSupport.chunk(app, text, start, end));
    }
}
