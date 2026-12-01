package com.nimbusbg.audiobookcanvas.data.repository;

import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_CLOSE;
import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_OPEN;
import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.DASH;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.util.ChunkOffsets;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The chunker's budget rule (finding F8: a straight-quote English book became ONE chunk at chunk
 * size 500). No chunk is larger than the chunk size from Settings, also when the text holds none
 * of the dialogue marks its language implies; the one exception is a single dialogue span (or a
 * single word) that is larger than the budget by itself, which is never cut.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChunkBudgetTest
{
    private static final int BUDGET = 500;

    private Application app;

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        ChunkTestSupport.setBudget(app, BUDGET);
    }

    // ---- F8: no dialogue marks of the language in the text ---------------------------------

    @Test
    public void straightQuoteBook_inACurlyQuoteLanguage_staysWithinTheBudget() throws Exception
    {
        String book = ChunkTestSupport.story(40, "\"", "\"", "\n\n");
        List<String> chunks = chunk(book, CURLY_OPEN, CURLY_CLOSE);
        System.out.println("F8 straight quotes: segments=" + segments(book, CURLY_OPEN, CURLY_CLOSE).size()
                + " chunks=" + chunks.size() + " tokens=" + ChunkTestSupport.tokensPerChunk(chunks));
        assertTrue("more than one chunk", chunks.size() > 1);
        assertSound(book, chunks, CURLY_OPEN, CURLY_CLOSE);
    }

    @Test
    public void bookWithoutDialogue_inACurlyQuoteLanguage_isCutAtItsParagraphs() throws Exception
    {
        String book = ChunkTestSupport.narrationOnly(60, "\n\n");
        List<String> chunks = chunk(book, CURLY_OPEN, CURLY_CLOSE);
        System.out.println("F8 no dialogue: segments=" + segments(book, CURLY_OPEN, CURLY_CLOSE).size()
                + " chunks=" + chunks.size() + " tokens=" + ChunkTestSupport.tokensPerChunk(chunks));
        assertTrue("more than one chunk", chunks.size() > 1);
        assertSound(book, chunks, CURLY_OPEN, CURLY_CLOSE);
        assertEquals(Arrays.asList(book.trim().split("\n\n")), lines(chunks));
    }

    @Test
    public void hardWrappedBookWithoutDialogue_keepsAParagraphOnOneLine() throws Exception
    {
        String book = ChunkTestSupport.narrationOnly(60, "\n\n");
        String wrapped = ChunkTestSupport.hardWrap(book, 70);
        assertTrue("the fixture wraps its paragraphs", wrapped.split("\n").length > 200);
        List<String> chunks = chunk(wrapped, CURLY_OPEN, CURLY_CLOSE);
        assertSound(wrapped, chunks, CURLY_OPEN, CURLY_CLOSE);
        assertEquals(Arrays.asList(book.trim().split("\n\n")), lines(chunks));
    }

    @Test
    public void bookWithoutDialogueOrBlankLines_isCutAtItsLineBreaks() throws Exception
    {
        // One paragraph per line, as an EPUB or DOCX import gives it.
        String book = ChunkTestSupport.narrationOnly(60, "\n");
        List<String> chunks = chunk(book, CURLY_OPEN, CURLY_CLOSE);
        assertSound(book, chunks, CURLY_OPEN, CURLY_CLOSE);
        assertEquals(Arrays.asList(book.trim().split("\n")), lines(chunks));
    }

    @Test
    public void bookThatIsOneLongLine_isCutAtSentenceEnds() throws Exception
    {
        String book = ChunkTestSupport.narrationOnly(60, " ");
        List<String> chunks = chunk(book, CURLY_OPEN, CURLY_CLOSE);
        assertTrue("more than one chunk", chunks.size() > 1);
        assertSound(book, chunks, CURLY_OPEN, CURLY_CLOSE);
        for (String line : lines(chunks))
        {
            assertTrue("a line ends a sentence: " + line, line.endsWith("."));
            assertTrue("a line starts a sentence: " + line,
                    line.startsWith("Milestone") || line.startsWith("Nobody") || line.startsWith("The traveller"));
        }
    }

    // ---- the same failure in the dash branch ------------------------------------------------

    @Test
    public void emDashBook_thatIsOneLongLine_isCutAtSentenceEnds() throws Exception
    {
        String book = ChunkTestSupport.bulgarianNarration(120, " ");
        List<String> chunks = chunk(book, DASH, DASH);
        System.out.println("em-dash, one line: segments=" + segments(book, DASH, DASH).size()
                + " chunks=" + chunks.size() + " tokens=" + ChunkTestSupport.tokensPerChunk(chunks));
        assertTrue("more than one chunk", chunks.size() > 1);
        assertSound(book, chunks, DASH, DASH);
        for (String line : lines(chunks))
        {
            assertTrue("a line starts a sentence: " + line, line.startsWith("Камък номер"));
            assertTrue("a line ends a sentence: " + line, line.endsWith("."));
        }
    }

    @Test
    public void emDashBook_withAnOversizedParagraph_cutsOnlyThatParagraph() throws Exception
    {
        String longParagraph = ChunkTestSupport.bulgarianNarration(60, " ").trim();
        String book = ChunkTestSupport.bulgarianStory(10, "\n") + longParagraph + "\n"
                + ChunkTestSupport.bulgarianStory(10, "\n");
        List<String> chunks = chunk(book, DASH, DASH);
        assertSound(book, chunks, DASH, DASH);

        List<String> before = ChunkTestSupport.Legacy.segments(book, DASH, DASH);
        List<String> now = lines(chunks);
        int at = before.indexOf(longParagraph);
        assertTrue(at > 0);
        assertEquals("the lines before the long paragraph", before.subList(0, at), now.subList(0, at));
        int tail = before.size() - at - 1;
        assertEquals("the lines after the long paragraph",
                before.subList(at + 1, before.size()), now.subList(now.size() - tail, now.size()));
        assertEquals("the long paragraph, cut", longParagraph,
                String.join(" ", now.subList(at, now.size() - tail)));
    }

    // ---- an oversized narration run between dialogue ---------------------------------------

    @Test
    public void oversizedNarrationBetweenDialogue_isCutAtItsParagraphs_theRestIsUntouched() throws Exception
    {
        String description = ChunkTestSupport.narrationOnly(20, "\n\n");
        String book = ChunkTestSupport.story(5, "“", "”", "\n\n") + description
                + ChunkTestSupport.story(5, "“", "”", "\n\n");
        List<String> chunks = chunk(book, CURLY_OPEN, CURLY_CLOSE);
        assertSound(book, chunks, CURLY_OPEN, CURLY_CLOSE);

        // Before the fix: the lines, with the whole description as ONE of them.
        List<String> expected = new ArrayList<>();
        for (String segment : ChunkTestSupport.Legacy.segments(book, CURLY_OPEN, CURLY_CLOSE))
        {
            if (ChunkTestSupport.countTokens(segment) > BUDGET)
            {
                // "... walked on. Milestone 1 stood ... walked on. The traveller reached milestone 1 ..."
                String tail = "Tobin shook his head and walked on.";
                String head = "The traveller reached milestone 1 on the lantern road as the wind turned cold.";
                assertTrue(segment.startsWith(tail) && segment.endsWith(head));
                expected.add(tail);
                expected.addAll(Arrays.asList(description.trim().split("\n\n")));
                expected.add(head);
            }
            else
            {
                expected.add(segment);
            }
        }
        assertEquals(expected, lines(chunks));
    }

    // ---- what is never cut ------------------------------------------------------------------

    @Test
    public void dialogueSpanLargerThanTheBudget_isNeverCut() throws Exception
    {
        String speech = "“" + ChunkTestSupport.narrationOnly(20, " ").trim() + "”";
        assertTrue(ChunkTestSupport.countTokens(speech) > BUDGET);
        String book = ChunkTestSupport.story(3, "“", "”", "\n\n") + "Mira took a breath. " + speech
                + " Nobody answered.\n\n" + ChunkTestSupport.story(3, "“", "”", "\n\n");
        List<String> chunks = chunk(book, CURLY_OPEN, CURLY_CLOSE);
        assertEquals(ChunkTestSupport.Legacy.chunks(book, CURLY_OPEN, CURLY_CLOSE, BUDGET), chunks);
        assertTrue("the speech is one line", lines(chunks).contains(speech));
    }

    @Test
    public void dashSpeechLargerThanTheBudget_isNeverCut() throws Exception
    {
        String speech = "— " + ChunkTestSupport.bulgarianNarration(60, " ").trim();
        assertTrue(ChunkTestSupport.countTokens(speech) > BUDGET);
        String book = ChunkTestSupport.bulgarianStory(3, "\n") + speech + "\n" + ChunkTestSupport.bulgarianStory(3, "\n");
        List<String> chunks = chunk(book, DASH, DASH);
        assertEquals(ChunkTestSupport.Legacy.chunks(book, DASH, DASH, BUDGET), chunks);
        assertTrue("the speech is one line", lines(chunks).contains(speech));
    }

    // ---- straight quotes as dialogue marks --------------------------------------------------

    @Test
    public void straightQuotes_areDialogueMarks_whenTheTextHasNoneOfTheLanguagesMarks()
    {
        String text = "The road was empty.\n\nMira stopped. \"We rest here,\" she said.\n"
                + "\"No.\" Tobin walked on.\n";
        assertEquals(
                Arrays.asList(
                        "The road was empty. Mira stopped.",
                        "\"We rest here,\"",
                        "she said.",
                        "\"No.\"",
                        "Tobin walked on."),
                segments(text, CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void straightQuoteCopyOfABook_isSegmentedLikeItsCurlyQuoteCopy()
    {
        List<String> curly = segments(ChunkTestSupport.story(40, "“", "”", "\n\n"), CURLY_OPEN, CURLY_CLOSE);
        List<String> straight = segments(ChunkTestSupport.story(40, "\"", "\"", "\n\n"), CURLY_OPEN, CURLY_CLOSE);
        List<String> curlyAsStraight = new ArrayList<>();
        for (String s : curly)
        {
            curlyAsStraight.add(s.replace('“', '"').replace('”', '"'));
        }
        assertEquals(curlyAsStraight, straight);
    }

    @Test
    public void straightQuotes_inAHardWrappedBook_pairAcrossTheLineWraps()
    {
        String book = ChunkTestSupport.story(40, "\"", "\"", "\n\n");
        // Width 30 wraps inside the speeches: a line can hold one quote mark only.
        assertEquals(segments(book, CURLY_OPEN, CURLY_CLOSE),
                segments(ChunkTestSupport.hardWrap(book, 30), CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void strayStraightQuote_doesNotTurnTheRestOfTheBookIntoSpeech()
    {
        String text = "He bought a 6\" plank and a 3 \" nail.\n\n\"Hello,\" she said. \"Goodbye.\"\n";
        assertEquals(
                Arrays.asList(
                        "He bought a 6\" plank and a 3 \" nail.",
                        "\"Hello,\"",
                        "she said.",
                        "\"Goodbye.\""),
                segments(text, CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void straightQuotes_areReadByTheirPlace_anOpeningOneStartsAWord_aClosingOneEndsOne()
    {
        String text = "He cried—\"Stop!\"—and ran. (\"Why?\") \"Because,\"she said.\n";
        assertEquals(
                Arrays.asList(
                        "He cried—",
                        "\"Stop!\"",
                        "—and ran. (",
                        "\"Why?\"",
                        ")",
                        "\"Because,\"",
                        "she said."),
                segments(text, CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void straightQuoteSpeech_overSeveralParagraphs_isOneSpeechLikeACurlyOne()
    {
        // Each paragraph of a long speech opens with a mark; only the last one closes.
        String straight = "\"First paragraph of a long speech.\n\n\"Second paragraph.\" He sat down.\n";
        String curly = "“First paragraph of a long speech.\n\n“Second paragraph.” He sat down.\n";
        assertEquals(
                Arrays.asList("\"First paragraph of a long speech. \"Second paragraph.\"", "He sat down."),
                segments(straight, CURLY_OPEN, CURLY_CLOSE));
        assertEquals(
                Arrays.asList("“First paragraph of a long speech. “Second paragraph.”", "He sat down."),
                segments(curly, CURLY_OPEN, CURLY_CLOSE));
    }

    @Test
    public void straightQuotes_inAGuillemetLanguage_areDialogueMarksToo()
    {
        assertEquals(
                Arrays.asList("\"Bonjour,\"", "dit-elle."),
                segments("\"Bonjour,\" dit-elle.\n", '«', '»'));
    }

    // ---- helpers ----------------------------------------------------------------------------

    private List<String> chunk(String text, char start, char end) throws Exception
    {
        return ChunkTestSupport.chunk(app, text, start, end);
    }

    private List<String> segments(String text, char start, char end)
    {
        return new TextFileRepository(app).processText(text, start, end);
    }

    private static List<String> lines(List<String> chunks)
    {
        List<String> lines = new ArrayList<>();
        for (String chunk : chunks)
        {
            lines.addAll(Arrays.asList(chunk.split("\n", -1)));
        }
        return lines;
    }

    /**
     * What must hold for every chunked text: the budget, nothing lost / added / cut inside a
     * word, no empty line or chunk, and byte offsets that tile the canonical source.
     */
    private void assertSound(String text, List<String> chunks, char start, char end)
    {
        // 1. The budget, as the chunker counts it, and for every single line too.
        for (int i = 0; i < chunks.size(); i++)
        {
            int tokens = ChunkTestSupport.chunkTokens(chunks.get(i));
            assertTrue("chunk " + i + " has " + tokens + " tokens, budget " + BUDGET, tokens <= BUDGET);
        }
        // 2. No empty chunk, no empty line.
        assertFalse(chunks.isEmpty());
        for (String line : lines(chunks))
        {
            assertFalse("empty line", line.trim().isEmpty());
            assertEquals("a line is cleaned", line.replaceAll("\\s+", " ").trim(), line);
        }
        // 3. Nothing lost, added or reordered, and no word cut in two: the words of the chunks
        //    are the words of the segments as they were before the fix.
        String before = String.join("\n", ChunkTestSupport.Legacy.segments(text, start, end));
        String now = String.join("\n", chunks);
        assertEquals(Arrays.asList(before.trim().split("\\s+")), Arrays.asList(now.trim().split("\\s+")));
        // 4. Byte offsets: contiguous spans over the canonical source that read back each chunk.
        byte[] source = BookSourceRepository.concatSource(chunks).getBytes(StandardCharsets.UTF_8);
        List<long[]> spans = ChunkOffsets.byteSpans(chunks);
        long cursor = 0;
        for (int i = 0; i < chunks.size(); i++)
        {
            assertEquals("span " + i + " starts where the last one ended", cursor, spans.get(i)[0]);
            cursor = spans.get(i)[1];
            assertEquals("span " + i + " reads back its chunk", chunks.get(i),
                    new String(source, (int) spans.get(i)[0], (int) (spans.get(i)[1] - spans.get(i)[0]),
                            StandardCharsets.UTF_8));
        }
        assertEquals("the spans cover the source", source.length, cursor);
    }
}
