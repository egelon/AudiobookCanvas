package com.nimbusbg.audiobookcanvas.data.repository;

import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_CLOSE;
import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_OPEN;
import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.DASH;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.util.ParagraphBreaks;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/**
 * The paragraph starts the chunker reports beside each chunk: cutting the chunk there gives the book's
 * paragraphs back, although the chunk's text joins them. The text itself is {@link ChunkCompatibilityTest}'s.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChunkParagraphsTest
{
    private Application app;

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        ChunkTestSupport.setBudget(app, 500);
    }

    /** All chunks cut at their paragraph starts; text before a chunk's first start carries on a paragraph ("+"). */
    private List<String> paragraphs(String text, char open, char close) throws Exception
    {
        List<String> starts = new ArrayList<>(), out = new ArrayList<>();
        List<String> chunks = ChunkTestSupport.chunk(app, text, open, close, starts);
        assertEquals("one entry per chunk", chunks.size(), starts.size());
        for (int c = 0; c < chunks.size(); c++)
        {
            String chunk = chunks.get(c);
            int[] at = ParagraphBreaks.decode(starts.get(c));
            int first = at.length > 0 ? at[0] : chunk.length();
            if (first > 0) { out.add("+" + clean(chunk.substring(0, first))); }
            for (int k = 0; k < at.length; k++)
            {
                out.add(clean(chunk.substring(at[k], k + 1 < at.length ? at[k + 1] : chunk.length())));
            }
        }
        return out;
    }

    private static String clean(String s)
    {
        return s.replaceAll("\\s+", " ").trim();
    }

    private static List<String> linesOf(String text)
    {
        List<String> out = new ArrayList<>();
        for (String line : text.split("\\n")) { if (!line.trim().isEmpty()) { out.add(clean(line)); } }
        return out;
    }

    @Test
    public void joinedNarrationKeepsItsParagraphStarts() throws Exception
    {
        String text = "The road was empty.\nMira   stopped.\n“We rest here,” she said.\n\n“No.” Tobin walked on.\n“Why?”\n";
        List<String> starts = new ArrayList<>();
        List<String> chunks = ChunkTestSupport.chunk(app, text, CURLY_OPEN, CURLY_CLOSE, starts);
        assertEquals(List.of("The road was empty. Mira stopped.\n“We rest here,”\nshe said.\n“No.”\nTobin walked on.\n“Why?”"),
                chunks);
        assertEquals(List.of("0,20,34,60,83"), starts);
        assertEquals(linesOf(text), paragraphs(text, CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void longBook_everyParagraphIsFoundAcrossChunks() throws Exception
    {
        String text = ChunkTestSupport.story(60, "“", "”", "\n") + ChunkTestSupport.narrationOnly(30, "\n\n")
                + ChunkTestSupport.story(10, "“", "”", "\n");
        List<String> got = paragraphs(text, CURLY_OPEN, CURLY_CLOSE);
        assertEquals(String.join(" ", linesOf(text)), String.join(" ", got).replace("+", ""));
        List<String> whole = new ArrayList<>(got);
        whole.removeIf(p -> p.startsWith("+"));
        assertTrue("more than one chunk", whole.size() < linesOf(text).size() + 1 && got.size() >= linesOf(text).size());
        // a paragraph is only ever cut by the end of a chunk
        for (String p : whole) { assertTrue(p, linesOf(text).stream().anyMatch(l -> l.startsWith(p))); }
    }

    @Test
    public void narrationLargerThanAChunk_keepsItsParagraphs() throws Exception
    {
        String text = ChunkTestSupport.narrationOnly(80, "\n");
        assertEquals(linesOf(text), paragraphs(text, CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void dashLanguage_onlyTheFirstRunOfAParagraphOpensIt() throws Exception
    {
        String text = "Пътникът спря.\n— Да спрем тук — каза Мира. — Бурята идва.\n— Не.\nТобин продължи.\n";
        List<String> starts = new ArrayList<>();
        List<String> chunks = ChunkTestSupport.chunk(app, text, DASH, DASH, starts);
        assertEquals(List.of("Пътникът спря.\n— Да спрем тук\nказа Мира.\n— Бурята идва.\n— Не.\nТобин продължи."), chunks);
        assertEquals(List.of("0,15,56,62"), starts);
    }

    @Test
    public void aFileThatDoesNotShowItsParagraphs_reportsNone() throws Exception
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) { sb.append("the road went on and on and nobody\nwalked there. She sat\n"); }
        List<String> starts = new ArrayList<>();
        List<String> chunks = ChunkTestSupport.chunk(app, sb.toString(), CURLY_OPEN, CURLY_CLOSE, starts);
        assertEquals(chunks.size(), starts.size());
        for (String s : starts) { assertNull(s); }
    }
}
