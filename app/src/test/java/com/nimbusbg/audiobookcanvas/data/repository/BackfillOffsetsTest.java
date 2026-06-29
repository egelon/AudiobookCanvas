package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.util.ChunkOffsets;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM coverage of the back-fill / writeSource MATH (no Context, no Room).
 *
 * <p>The whole offset index relies on a single invariant: the immutable source
 * file is the byte-exact concatenation of the (cleaned) block/chunk strings, and
 * {@link ChunkOffsets#byteSpans} over those same strings yields spans that read
 * back each string exactly via {@link BookSourceRepository#readSpan(File, long, long)}.
 * These tests assert that round-trip, including multibyte (Cyrillic + emoji)
 * content placed adjacent to span boundaries.
 */
public class BackfillOffsetsTest
{
    /**
     * Back-fill: an ordered list of block texts, concatenated and written as the
     * source file, must read back byte-identically per block using the computed
     * byte spans. Covers Cyrillic + emoji.
     */
    @Test
    public void backfillSpansReconstructEachBlockExactly() throws IOException
    {
        List<String> blocks = Arrays.asList(
                "Hello, world.\n",
                "Иван каза: — Здравей! 🔥\n",
                "The end.");

        String source = BookSourceRepository.concatSource(blocks);
        File file = newTempFile();
        long byteLength = BookSourceRepository.writeSourceFile(file, source);

        // file length on disk equals the reported UTF-8 byte length
        assertEquals(source.getBytes(StandardCharsets.UTF_8).length, byteLength);
        assertEquals(byteLength, file.length());

        List<long[]> spans = ChunkOffsets.byteSpans(blocks);
        assertEquals(blocks.size(), spans.size());

        for (int i = 0; i < blocks.size(); i++)
        {
            String readBack = BookSourceRepository.readSpan(file, spans.get(i)[0], spans.get(i)[1]);
            assertEquals("block " + i + " must round-trip", blocks.get(i), readBack);
        }

        // the spans tile [0, byteLength) contiguously
        assertEquals(0L, spans.get(0)[0]);
        assertEquals(byteLength, spans.get(spans.size() - 1)[1]);
    }

    /**
     * writeSource round-trip: the bytes written to disk are exactly the UTF-8
     * encoding of the supplied text (no BOM, no separators, no mutation).
     */
    @Test
    public void writeSourceFileWritesExactUtf8Bytes() throws IOException
    {
        String source = "ASCII + Кирилица + 🔥 + fin";
        File file = newTempFile();
        long byteLength = BookSourceRepository.writeSourceFile(file, source);

        byte[] expected = source.getBytes(StandardCharsets.UTF_8);
        byte[] onDisk = Files.readAllBytes(file.toPath());
        assertArrayEquals(expected, onDisk);
        assertEquals(expected.length, byteLength);
    }

    /** concatSource joins with no separator, in order. */
    @Test
    public void concatSourceJoinsWithoutSeparators()
    {
        List<String> parts = Arrays.asList("aa", "", "ббб", "🔥");
        assertEquals("aaббб🔥", BookSourceRepository.concatSource(parts));
    }

    /** Empty blocks produce zero-length spans without breaking the round-trip. */
    @Test
    public void emptyBlocksAreToleratedInBackfill() throws IOException
    {
        List<String> blocks = Arrays.asList("Алфа", "", "Бета");
        String source = BookSourceRepository.concatSource(blocks);
        File file = newTempFile();
        BookSourceRepository.writeSourceFile(file, source);

        List<long[]> spans = ChunkOffsets.byteSpans(blocks);
        for (int i = 0; i < blocks.size(); i++)
        {
            String readBack = BookSourceRepository.readSpan(file, spans.get(i)[0], spans.get(i)[1]);
            assertEquals(blocks.get(i), readBack);
        }
        // empty middle block is a zero-length span
        assertEquals(spans.get(1)[0], spans.get(1)[1]);
    }

    private static File newTempFile() throws IOException
    {
        File file = File.createTempFile("backfill_source_", ".txt");
        file.deleteOnExit();
        return file;
    }
}
