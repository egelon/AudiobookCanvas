package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit tests for the chunk line -&gt; absolute byte-offset mapping in
 * {@link LlmSceneAnalyzer}.
 *
 * <p>The LLM reports scene line ranges as 0-based indices into the chunk's lines
 * (the {@code [Input]} fragment, one NER line per source line). We must turn those
 * into ABSOLUTE UTF-8 byte offsets into the immutable per-project source file:
 * {@code chunk.start_offset + cumulative UTF-8 byte length of the preceding lines}
 * (each line separated by a single {@code '\n'}; the final line has no trailing
 * separator). Cyrillic is 2 bytes/char, so naive char indexing would be wrong.
 *
 * <p>This test also PINS the {@code end_line} convention as <b>INCLUSIVE</b>: a
 * scene spanning lines {@code [start_line, end_line]} covers from the first byte of
 * {@code start_line} up to (and including) the {@code '\n'} that terminates
 * {@code end_line} — i.e. its byte end equals the start byte of {@code end_line+1}.
 * This keeps consecutive scenes contiguous and gap-free, consistent with
 * {@code readSpan}/{@code ChunkOffsets} half-open {@code [start, end)} spans.
 */
public class LineToByteOffsetTest {

    // line0 = ASCII (12 bytes), line1 = mixed Cyrillic+ASCII (18 bytes),
    // line2 = ASCII (4 bytes). Joined with '\n' between lines, no trailing newline.
    private static final List<String> LINES = Arrays.asList(
            "Hello there.",   // 12 bytes
            "Иван каза.",     // "Иван"=8 + " каза."=10 = 18 bytes
            "Bye.");          // 4 bytes

    private static final long CHUNK_START = 100L;

    private static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    public void byteOffsetOfLine_isCumulativeWithNewlineSeparators_coversCyrillic() {
        assertEquals("line[0] starts at chunk start",
                CHUNK_START, LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 0));

        long expected1 = CHUNK_START + bytes("Hello there.") + 1; // + '\n'
        assertEquals("line[1] starts after line0 + newline",
                expected1, LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 1));

        long expected2 = expected1 + bytes("Иван каза.") + 1; // Cyrillic is 2 bytes/char
        assertEquals("line[2] starts after line1 (Cyrillic) + newline",
                expected2, LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 2));

        // index == size returns the chunk's exclusive end (NO phantom trailing newline).
        long chunkEnd = expected2 + bytes("Bye.");
        assertEquals("offset(size) is the chunk's exclusive end",
                chunkEnd, LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, LINES.size()));
    }

    @Test
    public void sceneByteSpan_endLineIsInclusive() {
        long s0 = LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 0);
        long s1 = LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 1);
        long s2 = LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 2);
        long s3 = LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 3);

        // single line [0,0] -> covers line0 + its terminating '\n' (start of line1).
        assertArrayEquals(new long[]{s0, s1},
                LlmSceneAnalyzer.sceneByteSpan(CHUNK_START, LINES, 0, 0));
        // [0,1] -> through end of line1 + its '\n' (start of line2).
        assertArrayEquals(new long[]{s0, s2},
                LlmSceneAnalyzer.sceneByteSpan(CHUNK_START, LINES, 0, 1));
        // [1,2] -> last line is inclusive; ends at chunk end (no trailing newline).
        assertArrayEquals(new long[]{s1, s3},
                LlmSceneAnalyzer.sceneByteSpan(CHUNK_START, LINES, 1, 2));
    }

    @Test
    public void consecutiveScenesAreContiguous() {
        long[] a = LlmSceneAnalyzer.sceneByteSpan(CHUNK_START, LINES, 0, 0);
        long[] b = LlmSceneAnalyzer.sceneByteSpan(CHUNK_START, LINES, 1, 2);
        assertEquals("scene[a].end == scene[b].start (gap-free)", a[1], b[0]);
    }
}
