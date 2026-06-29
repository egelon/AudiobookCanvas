package com.nimbusbg.audiobookcanvas.util;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure, Context/IO-free offset math for the chunker.
 *
 * <p>The book is the canonical immutable UTF-8 source; chunks and scenes are
 * expressed as <b>UTF-8 byte offsets</b> into it (never character offsets — a
 * Cyrillic char is 2 bytes and this app supports non-ASCII books). This helper
 * turns an ordered list of chunk strings into the contiguous
 * {@code [startByte, endByte)} byte spans those chunks occupy in the source.
 *
 * <p>It relies on the fact that the UTF-8 encoding of a concatenation of
 * strings equals the concatenation of their individual encodings, so a running
 * byte cursor over each chunk's encoded length yields exact boundaries. When
 * the supplied chunks form a partition of the source (their concatenation
 * equals the source), the returned spans:
 * <ul>
 *   <li>are contiguous and gap-free, covering {@code [0, totalBytes)};</li>
 *   <li>reconstruct the source byte-for-byte when sliced and rejoined;</li>
 *   <li>fall on whole-character boundaries (a chunk string is always a whole
 *       number of characters, so no boundary ever splits a multibyte
 *       sequence).</li>
 * </ul>
 *
 * <p>Deriving offsets from chunk <i>byte length</i> rather than character
 * length is the load-bearing detail — see the coordinate decision in the
 * soundscape handoff. The DB insert that stores these offsets lives in a later
 * task; this class only computes them.
 */
public final class ChunkOffsets
{
    private ChunkOffsets()
    {
        // static-only helper
    }

    /**
     * Compute contiguous {@code [startByte, endByte)} UTF-8 byte spans for an
     * ordered list of chunk strings.
     *
     * <p>Span {@code i} covers the bytes that chunk {@code i} occupies in the
     * concatenation of all chunks: {@code spans[0].start == 0},
     * {@code spans[i].end == spans[i+1].start}, and the final span ends at the
     * total UTF-8 byte length. Each returned element is a {@code long[2]} of
     * {@code {startByte, endByte}} (end exclusive).
     *
     * @param chunks ordered chunk strings (typically a partition of the
     *               source). Must not be {@code null}; individual chunks must
     *               not be {@code null}. Empty chunks are allowed and produce
     *               zero-length spans without breaking contiguity.
     * @return an ordered list of {@code [startByte, endByte)} spans, one per
     *         chunk, in input order.
     */
    public static List<long[]> byteSpans(List<String> chunks)
    {
        List<long[]> spans = new ArrayList<>(chunks.size());
        long cursor = 0;
        for (String chunk : chunks)
        {
            long length = chunk.getBytes(StandardCharsets.UTF_8).length;
            spans.add(new long[]{cursor, cursor + length});
            cursor += length;
        }
        return spans;
    }
}
