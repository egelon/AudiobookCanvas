package com.nimbusbg.audiobookcanvas.util;

import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import java.util.List;

/**
 * Pure helper for the sequential processing pipeline: resolves the byte span of
 * the block that precedes index {@code i} so its text can be read (via
 * {@code BookSourceRepository.readSpan}) and supplied to the NER pass as read-only
 * {@code prev} context.
 *
 * <p>Extracted from {@code ProcessTextFileViewModel.processChunk} so the
 * prev-span decision is unit-testable without Android/Room/OkHttp. Keeps the
 * exact {@code prev} semantics of the old code: the previous chunk for
 * {@code i > 0}, and an empty span (equivalent to {@code prev = ""}) for the
 * first block.
 */
public final class SpanResolver
{
    private SpanResolver() {}

    /**
     * Returns the {@code [startByte, endByte)} span of the previous block.
     *
     * @param blocks blocks in ascending id (chunk) order
     * @param i      index of the block currently being processed
     * @return {@code {blocks[i-1].startOffset, blocks[i-1].endOffset}} when a
     *         previous block exists, otherwise {@code {0, 0}} (empty span — no
     *         previous context, as for the first block or invalid input)
     */
    public static long[] prevSpanFor(List<TextBlock> blocks, int i)
    {
        if (blocks == null || i <= 0 || (i - 1) >= blocks.size())
        {
            return new long[]{0L, 0L};
        }
        TextBlock prev = blocks.get(i - 1);
        return new long[]{prev.getStartOffset(), prev.getEndOffset()};
    }
}
