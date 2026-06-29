package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit tests for {@link ChunkOffsets#byteSpans(List)}.
 *
 * <p>No Robolectric / Android — runs in {@code test/} without a device. The
 * contract under test: given an ordered list of chunk strings whose
 * concatenation equals the source, {@code byteSpans} returns contiguous
 * {@code [startByte, endByte)} UTF-8 byte spans into that source such that
 * <ul>
 *   <li>slicing the source UTF-8 bytes by each span and concatenating
 *       reproduces the source byte-for-byte (reconstruction),</li>
 *   <li>the spans are contiguous, gap-free and cover {@code [0, totalBytes)}
 *       (contiguity),</li>
 *   <li>each span decodes individually without producing the U+FFFD
 *       replacement char, i.e. no boundary split a multibyte sequence
 *       (char-boundary safety).</li>
 * </ul>
 *
 * Both chunker strategies are represented: {@code dialogueStartChar !=
 * dialogueEndChar} (English-style, quote-delimited speech) and {@code
 * dialogueStartChar == dialogueEndChar} (Bulgarian-style, em-dash speech). The
 * offset accumulation is identical for both; the fixtures differ only in how
 * the source was partitioned, and both carry ASCII + Cyrillic + an emoji +
 * several paragraphs with multibyte chars adjacent to chunk boundaries.
 */
public class ChunkOffsetsTest {

    // English-style: dialogueStartChar ('"') != dialogueEndChar ('"') in spirit;
    // narration / quoted-speech alternation. Cyrillic word ends chunk[1]; the
    // emoji sits right before the paragraph-break newline in chunk[2].
    private static final List<String> ENGLISH_CHUNKS = Arrays.asList(
            "The dragon roared. ",
            "\"Бягай, Иван!\" ",
            "He fled. 🔥\n",
            "Глава втора\nThe end.");

    // Bulgarian-style: dialogueStartChar == dialogueEndChar (em dash '—').
    // Speech opens chunk[0]; emoji ends chunk[2] before the newline.
    private static final List<String> BULGARIAN_CHUNKS = Arrays.asList(
            "— Здравей! ",
            "каза той.\n",
            "Слънцето грееше 🔥\n",
            "Fin.");

    private static byte[] sourceBytes(List<String> chunks) {
        return String.join("", chunks).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void reconstructsSourceByteForByte_englishStrategy() throws Exception {
        assertReconstructs(ENGLISH_CHUNKS);
    }

    @Test
    public void reconstructsSourceByteForByte_bulgarianStrategy() throws Exception {
        assertReconstructs(BULGARIAN_CHUNKS);
    }

    @Test
    public void spansAreContiguousAndCoverWholeSource_englishStrategy() {
        assertContiguous(ENGLISH_CHUNKS);
    }

    @Test
    public void spansAreContiguousAndCoverWholeSource_bulgarianStrategy() {
        assertContiguous(BULGARIAN_CHUNKS);
    }

    @Test
    public void eachSpanDecodesWithoutReplacementChar_englishStrategy() {
        assertNoMidCharacterSplit(ENGLISH_CHUNKS);
    }

    @Test
    public void eachSpanDecodesWithoutReplacementChar_bulgarianStrategy() {
        assertNoMidCharacterSplit(BULGARIAN_CHUNKS);
    }

    private static void assertReconstructs(List<String> chunks) throws Exception {
        byte[] source = sourceBytes(chunks);
        List<long[]> spans = ChunkOffsets.byteSpans(chunks);

        ByteArrayOutputStream rebuilt = new ByteArrayOutputStream();
        for (long[] span : spans) {
            int start = (int) span[0];
            int end = (int) span[1];
            rebuilt.write(Arrays.copyOfRange(source, start, end));
        }
        assertEquals("reconstruction must equal the source byte-for-byte",
                Arrays.toString(source), Arrays.toString(rebuilt.toByteArray()));
    }

    private static void assertContiguous(List<String> chunks) {
        byte[] source = sourceBytes(chunks);
        List<long[]> spans = ChunkOffsets.byteSpans(chunks);

        assertEquals("first span must start at 0", 0L, spans.get(0)[0]);
        assertEquals("last span must end at totalBytes",
                (long) source.length, spans.get(spans.size() - 1)[1]);
        for (int i = 0; i < spans.size() - 1; i++) {
            assertEquals("span[" + i + "].end must equal span[" + (i + 1) + "].start",
                    spans.get(i)[1], spans.get(i + 1)[0]);
        }
    }

    private static void assertNoMidCharacterSplit(List<String> chunks) {
        byte[] source = sourceBytes(chunks);
        List<long[]> spans = ChunkOffsets.byteSpans(chunks);

        List<String> decoded = new ArrayList<>();
        for (long[] span : spans) {
            byte[] slice = Arrays.copyOfRange(source, (int) span[0], (int) span[1]);
            String text = new String(slice, StandardCharsets.UTF_8);
            assertFalse("a span boundary split a multibyte sequence (U+FFFD found)",
                    text.indexOf('�') >= 0);
            decoded.add(text);
        }
        // Sanity: decoded spans rejoin to the original source string.
        assertEquals(String.join("", chunks), String.join("", decoded));
    }
}
