package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM unit tests for {@link LineSpanMapper#mapSpans(long, String, List)}.
 *
 * <p>No Robolectric / Android — runs in {@code test/} without a device. The contract under
 * test: for each NER-echoed line, return its absolute UTF-8 BYTE span within the BookSource
 * file, matching forward through the block; misses degrade to best-effort spans at the cursor
 * without corrupting the following lines. Every test asserts the spans-within-bounds
 * post-condition via {@link #assertSpanInvariants(long[][], long, String, int)}.
 */
public class LineSpanMapperTest {

    // ---------------------------------------------------------------- helpers

    /** UTF-8 byte length the same way production code must count it. */
    private static long bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * The universal post-condition: non-null, one span per line, each span well-formed and
     * inside {@code [blockStartOffset, blockStartOffset + utf8Len(blockText)]}.
     */
    private static void assertSpanInvariants(long[][] result, long blockStartOffset,
                                             String blockText, int expectedCount) {
        assertNotNull("mapSpans must never return null", result);
        assertEquals("one span per NER line", expectedCount, result.length);
        long blockEnd = blockStartOffset + (blockText == null ? 0 : bytes(blockText));
        for (int i = 0; i < result.length; i++) {
            long[] span = result[i];
            assertNotNull("span " + i + " must not be null", span);
            assertEquals("span " + i + " must be a {start, end} pair", 2, span.length);
            assertTrue("span " + i + " start<=end: [" + span[0] + ", " + span[1] + ")",
                    span[0] <= span[1]);
            assertTrue("span " + i + " must start at/after the block start",
                    span[0] >= blockStartOffset);
            assertTrue("span " + i + " must end at/before the block end " + blockEnd
                    + ": [" + span[0] + ", " + span[1] + ")", span[1] <= blockEnd);
        }
    }

    private static void assertSpan(long[][] result, int i, long start, long end) {
        assertEquals("span " + i + " start", start, result[i][0]);
        assertEquals("span " + i + " end", end, result[i][1]);
    }

    // ------------------------------------------------------ exact match sequence

    @Test
    public void exactMatchSequence_mapsSuccessiveLines() {
        long base = 1000;
        String l1 = "Alpha beta.";
        String l2 = "Gamma delta.";
        String l3 = "Epsilon zeta.";
        String block = l1 + "\n" + l2 + "\n" + l3 + "\n";
        long[][] result = LineSpanMapper.mapSpans(base, block, Arrays.asList(l1, l2, l3));

        assertSpanInvariants(result, base, block, 3);
        long o1 = base;
        long o2 = o1 + bytes(l1) + 1; // +1 for the '\n' between lines
        long o3 = o2 + bytes(l2) + 1;
        assertSpan(result, 0, o1, o1 + bytes(l1));
        assertSpan(result, 1, o2, o2 + bytes(l2));
        assertSpan(result, 2, o3, o3 + bytes(l3));
    }

    // ------------------------------------------------ multi-byte UTF-8 (Bulgarian)

    @Test
    public void bulgarianCyrillic_byteOffsetsDifferFromCharOffsets() {
        // Cyrillic is 2 bytes/char; „ (U+201E), “ (U+201C) and — (U+2014) are 3 bytes each.
        long base = 5000;
        String l1 = "— Здравей — каза Иван.";
        String l2 = "„Добре съм“ — отвърна тя.";
        String l3 = "Той се усмихна.";
        String block = l1 + "\n" + l2 + "\n" + l3 + "\n";

        // The core risk under test: byte length != char length for this text.
        assertNotEquals("test text must be genuinely multi-byte", (long) l1.length(), bytes(l1));
        assertNotEquals((long) l2.length(), bytes(l2));

        long[][] result = LineSpanMapper.mapSpans(base, block, Arrays.asList(l1, l2, l3));
        assertSpanInvariants(result, base, block, 3);
        long o1 = base;
        long o2 = o1 + bytes(l1) + 1;
        long o3 = o2 + bytes(l2) + 1;
        assertSpan(result, 0, o1, o1 + bytes(l1));
        assertSpan(result, 1, o2, o2 + bytes(l2));
        assertSpan(result, 2, o3, o3 + bytes(l3));
    }

    @Test
    public void supplementaryPlaneCharacters_countFourBytes() {
        // Emoji are surrogate pairs in the String but 4 bytes in UTF-8.
        long base = 42;
        String l1 = "He grinned 😀 widely.";
        String l2 = "Then he left.";
        String block = l1 + "\n" + l2;
        long[][] result = LineSpanMapper.mapSpans(base, block, Arrays.asList(l1, l2));

        assertSpanInvariants(result, base, block, 2);
        assertSpan(result, 0, base, base + bytes(l1));
        assertSpan(result, 1, base + bytes(l1) + 1, base + bytes(l1) + 1 + bytes(l2));
    }

    // ------------------------------------------------------ duplicate identical lines

    @Test
    public void duplicateLines_bindToSuccessiveOccurrencesInOrder() {
        long base = 200;
        String dup = "He said yes.";
        String mid = "She left.";
        String block = dup + "\n" + mid + "\n" + dup + "\n";
        long[][] result = LineSpanMapper.mapSpans(base, block, Arrays.asList(dup, mid, dup));

        assertSpanInvariants(result, base, block, 3);
        long o1 = base;
        long o2 = o1 + bytes(dup) + 1;
        long o3 = o2 + bytes(mid) + 1;
        assertSpan(result, 0, o1, o1 + bytes(dup));
        assertSpan(result, 1, o2, o2 + bytes(mid));
        // The forward-only cursor must pick the SECOND occurrence, not rebind the first.
        assertSpan(result, 2, o3, o3 + bytes(dup));
    }

    // ------------------------------------------------------------ altered lines (misses)

    @Test
    public void alteredLine_getsBestEffortSpan_followingLinesStillMatch() {
        long base = 300;
        String l1 = "Alpha beta.";
        String l2 = "Gamma delta.";
        String l3 = "Epsilon zeta.";
        String block = l1 + "\n" + l2 + "\n" + l3 + "\n";
        // The model altered line 2 (doubled a space) — verbatim AND trimmed lookups miss.
        String altered = "Gamma  delta.";
        long[][] result = LineSpanMapper.mapSpans(base, block, Arrays.asList(l1, altered, l3));

        assertSpanInvariants(result, base, block, 3);
        assertSpan(result, 0, base, base + bytes(l1));
        // Best-effort: anchored at the cursor (just past line 1's match), needle-sized.
        long cursor = base + bytes(l1);
        assertSpan(result, 1, cursor, cursor + bytes(altered));
        // The cursor did NOT advance on the miss, so line 3 still matches exactly.
        long o3 = base + bytes(l1) + 1 + bytes(l2) + 1;
        assertSpan(result, 2, o3, o3 + bytes(l3));
    }

    @Test
    public void consecutiveMisses_mayOverlap_butStayInBounds() {
        long base = 10;
        String block = "hello world";
        long[][] result = LineSpanMapper.mapSpans(base, block, Arrays.asList("xxx", "yyyy"));

        assertSpanInvariants(result, base, block, 2);
        // Both misses anchor at the same (unadvanced) cursor — documented degradation.
        assertSpan(result, 0, base, base + 3);
        assertSpan(result, 1, base, base + 4);
    }

    @Test
    public void bestEffortSpan_isClampedToBlockByteLength() {
        long base = 7;
        String block = "abc";
        long[][] result = LineSpanMapper.mapSpans(base, block,
                Collections.singletonList("abcdefgh"));

        assertSpanInvariants(result, base, block, 1);
        // Needle (8 bytes) would overshoot the 3-byte block: end clamps to block end.
        assertSpan(result, 0, base, base + 3);
    }

    // ------------------------------------------------------ trim fallback

    @Test
    public void whitespacePaddedLine_matchesViaTrimFallback_andAdvancesCursor() {
        long base = 0;
        String l1 = "Alpha beta.";
        String l2 = "Gamma delta.";
        String block = l1 + "\n" + l2 + "\n";
        long[][] result = LineSpanMapper.mapSpans(base, block,
                Arrays.asList("  " + l1 + "  ", l2));

        assertSpanInvariants(result, base, block, 2);
        // Trim hit spans exactly the trimmed text in the source.
        assertSpan(result, 0, 0, bytes(l1));
        // And the cursor advanced past it, so line 2 matches in place.
        assertSpan(result, 1, bytes(l1) + 1, bytes(l1) + 1 + bytes(l2));
    }

    // ------------------------------------------------------ trailing newline stripping

    @Test
    public void trailingNewline_isStrippedBeforeMatching() {
        long base = 900;
        String l1 = "First line.";
        String l2 = "Second line.";
        String block = l1 + "\n" + l2 + "\n";
        long[][] result = LineSpanMapper.mapSpans(base, block,
                Arrays.asList(l1 + "\n", l2 + "\n"));

        assertSpanInvariants(result, base, block, 2);
        // Spans cover the line text only — the stripped '\n' is excluded.
        assertSpan(result, 0, base, base + bytes(l1));
        long o2 = base + bytes(l1) + 1;
        assertSpan(result, 1, o2, o2 + bytes(l2));
    }

    // ------------------------------------------------------ empty / null needles

    @Test
    public void emptyAndNullLines_yieldZeroWidthSpansAtCursor() {
        long base = 100;
        String l1 = "Alpha beta.";
        String l2 = "Gamma delta.";
        String block = l1 + "\n" + l2 + "\n";
        List<String> lines = new ArrayList<>();
        lines.add(l1);
        lines.add("");     // empty
        lines.add("\n");   // newline strip leaves it empty
        lines.add(null);   // defensive: null element
        lines.add(l2);
        long[][] result = LineSpanMapper.mapSpans(base, block, lines);

        assertSpanInvariants(result, base, block, 5);
        long cursor = base + bytes(l1);
        assertSpan(result, 0, base, cursor);
        assertSpan(result, 1, cursor, cursor); // zero-width at cursor
        assertSpan(result, 2, cursor, cursor);
        assertSpan(result, 3, cursor, cursor);
        long o2 = base + bytes(l1) + 1;
        assertSpan(result, 4, o2, o2 + bytes(l2));
    }

    // ------------------------------------------------------ degenerate block text

    @Test
    public void emptyBlockText_allSpansCollapseToBlockStart() {
        long base = 4444;
        long[][] result = LineSpanMapper.mapSpans(base, "", Arrays.asList("anything", ""));

        assertSpanInvariants(result, base, "", 2);
        assertSpan(result, 0, base, base); // best-effort clamped to the zero-byte block
        assertSpan(result, 1, base, base); // zero-width at cursor
    }

    @Test
    public void nullBlockText_isTreatedAsEmpty() {
        long base = 12;
        long[][] result = LineSpanMapper.mapSpans(base, null,
                Collections.singletonList("anything"));

        assertSpanInvariants(result, base, null, 1);
        assertSpan(result, 0, base, base);
    }

    @Test
    public void nullOrEmptyNerLines_returnEmptyResult() {
        long[][] fromNull = LineSpanMapper.mapSpans(0, "text", null);
        assertNotNull(fromNull);
        assertEquals(0, fromNull.length);

        long[][] fromEmpty = LineSpanMapper.mapSpans(0, "text", new ArrayList<String>());
        assertNotNull(fromEmpty);
        assertEquals(0, fromEmpty.length);
    }
}
