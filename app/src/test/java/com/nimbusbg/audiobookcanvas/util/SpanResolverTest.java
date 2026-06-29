package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-JVM unit tests for {@link SpanResolver#prevSpanFor(List, int)}.
 *
 * <p>No Robolectric / Android — runs in {@code test/} without a device.
 * {@link TextBlock} is a plain POJO (its Room/AndroidX annotations carry no
 * runtime behaviour) so it is constructible on the JVM.
 *
 * <p>Contract: for a list of blocks sorted in ascending id (= chunk) order,
 * {@code prevSpanFor(blocks, i)} returns the previous block's byte span
 * {@code [blocks[i-1].start, blocks[i-1].end)}, and {@code [0, 0)} for
 * {@code i == 0} (no previous context — equivalent to the old {@code prev = ""}).
 */
public class SpanResolverTest {

    private static TextBlock block(int projectId, long start, long end) {
        TextBlock b = new TextBlock(projectId, "audio.mp3", "text");
        b.setStartOffset(start);
        b.setEndOffset(end);
        return b;
    }

    private static List<TextBlock> blocks() {
        List<TextBlock> list = new ArrayList<>();
        list.add(block(1, 0L, 100L));    // index 0
        list.add(block(1, 100L, 250L));  // index 1
        list.add(block(1, 250L, 400L));  // index 2
        return list;
    }

    @Test
    public void firstBlockHasEmptyPrevSpan() {
        assertArrayEquals(new long[]{0L, 0L}, SpanResolver.prevSpanFor(blocks(), 0));
    }

    @Test
    public void secondBlockResolvesToFirstBlockSpan() {
        assertArrayEquals(new long[]{0L, 100L}, SpanResolver.prevSpanFor(blocks(), 1));
    }

    @Test
    public void thirdBlockResolvesToSecondBlockSpan() {
        assertArrayEquals(new long[]{100L, 250L}, SpanResolver.prevSpanFor(blocks(), 2));
    }

    @Test
    public void emptyPrevSpanDecodesToZeroLength() {
        long[] span = SpanResolver.prevSpanFor(blocks(), 0);
        assertEquals(0L, span[1] - span[0]);
    }

    @Test
    public void outOfRangeOrNullIsTreatedAsNoPrev() {
        assertArrayEquals(new long[]{0L, 0L}, SpanResolver.prevSpanFor(null, 5));
        assertArrayEquals(new long[]{0L, 0L}, SpanResolver.prevSpanFor(blocks(), 99));
        assertArrayEquals(new long[]{0L, 0L}, SpanResolver.prevSpanFor(blocks(), -1));
    }
}
