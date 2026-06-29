package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

/**
 * Pure-logic tests for {@link TimelineMapper} (soundscape Phase C, task 15).
 *
 * <p>A block's page audio is the SEQUENTIAL concatenation of per-line clips, so
 * line {@code i} occupies a cumulative time slot. Each line also maps to a
 * contiguous UTF-8 BYTE sub-range of the block (offset by the block's
 * {@code start_offset}). The mapper translates a scene's byte span into the
 * audio time window that covers the lines it overlaps.
 */
public class TimelineMapperTest {

    private static final long US = 1_000_000L;

    private static int utf8Len(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    // ---- RED #1: byte + time ranges contiguous and cumulative ------------

    @Test
    public void buildTimeline_rangesAreContiguousAndCumulative() {
        long blockStart = 100L;
        String[] lines = {"Hello", "World", "End"};
        long[] durations = {1 * US, 2 * US, 3 * US};

        TimelineMapper.LineTimeline t =
                TimelineMapper.buildTimeline(blockStart, lines, durations);

        assertEquals(3, t.lineCount());

        // Byte ranges: absolute, contiguous, cumulative UTF-8 lengths.
        assertEquals(100L, t.byteStart(0));
        assertEquals(105L, t.byteEnd(0));   // +5 ("Hello")
        assertEquals(105L, t.byteStart(1)); // contiguous with line 0
        assertEquals(110L, t.byteEnd(1));   // +5 ("World")
        assertEquals(110L, t.byteStart(2)); // contiguous with line 1
        assertEquals(113L, t.byteEnd(2));   // +3 ("End")

        // Time ranges: cumulative from per-line durations, contiguous.
        assertEquals(0L, t.timeStart(0));
        assertEquals(1 * US, t.timeEnd(0));
        assertEquals(1 * US, t.timeStart(1)); // contiguous with line 0
        assertEquals(3 * US, t.timeEnd(1));
        assertEquals(3 * US, t.timeStart(2)); // contiguous with line 1
        assertEquals(6 * US, t.timeEnd(2));

        assertEquals(6 * US, t.totalDurationUs());
    }

    // ---- RED #2: scene covering exactly line 1 -> line 1's time window ----

    @Test
    public void timeWindowForSpan_exactlyLine1_returnsLine1Window() {
        long blockStart = 100L;
        String[] lines = {"Hello", "World", "End"};
        long[] durations = {1 * US, 2 * US, 3 * US};

        TimelineMapper.LineTimeline t =
                TimelineMapper.buildTimeline(blockStart, lines, durations);

        // Line 1 occupies bytes [105, 110).
        long[] window = TimelineMapper.timeWindowForSpan(t, 105L, 110L);

        assertEquals(1 * US, window[0]); // line 1 timeStart
        assertEquals(3 * US, window[1]); // line 1 timeEnd
    }

    // ---- RED #3: scene straddling lines 0-1 -> [0, end-of-line-1] ---------

    @Test
    public void timeWindowForSpan_straddlingLines0and1() {
        long blockStart = 100L;
        String[] lines = {"Hello", "World", "End"};
        long[] durations = {1 * US, 2 * US, 3 * US};

        TimelineMapper.LineTimeline t =
                TimelineMapper.buildTimeline(blockStart, lines, durations);

        // Bytes [102, 107) overlap line 0 (100-105) and line 1 (105-110).
        long[] window = TimelineMapper.timeWindowForSpan(t, 102L, 107L);

        assertEquals(0L, window[0]);     // line 0 timeStart
        assertEquals(3 * US, window[1]); // line 1 timeEnd
    }

    // ---- RED #4: scene fully outside the block -> sentinel ----------------

    @Test
    public void timeWindowForSpan_fullyOutside_returnsSentinel() {
        long blockStart = 100L;
        String[] lines = {"Hello", "World", "End"};
        long[] durations = {1 * US, 2 * US, 3 * US};

        TimelineMapper.LineTimeline t =
                TimelineMapper.buildTimeline(blockStart, lines, durations);

        // After the block (block bytes are [100, 113)).
        long[] after = TimelineMapper.timeWindowForSpan(t, 200L, 250L);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, after[0]);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, after[1]);

        // Before the block.
        long[] before = TimelineMapper.timeWindowForSpan(t, 0L, 50L);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, before[0]);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, before[1]);
    }

    // ---- RED #5: multibyte (Cyrillic) safety -----------------------------

    @Test
    public void buildTimeline_cyrillicMapsByBytesNotChars() {
        long blockStart = 0L;
        String[] lines = {"Здравей", "мир"};
        long[] durations = {2 * US, 3 * US};

        // Sanity: byte lengths differ from char counts (2 bytes per Cyrillic char).
        assertEquals(14, utf8Len("Здравей")); // 7 chars * 2 bytes
        assertEquals(6, utf8Len("мир"));      // 3 chars * 2 bytes

        TimelineMapper.LineTimeline t =
                TimelineMapper.buildTimeline(blockStart, lines, durations);

        assertEquals(0L, t.byteStart(0));
        assertEquals(14L, t.byteEnd(0));   // 14 bytes, not 7 chars
        assertEquals(14L, t.byteStart(1)); // contiguous
        assertEquals(20L, t.byteEnd(1));   // +6 bytes

        // A scene span over the second (Cyrillic) line picks line 1's window.
        long[] window = TimelineMapper.timeWindowForSpan(t, 14L, 20L);
        assertEquals(2 * US, window[0]); // line 1 timeStart
        assertEquals(5 * US, window[1]); // line 1 timeEnd
    }

    // ---- Extra: clamps a scene that spills past the block end ------------

    @Test
    public void timeWindowForSpan_sceneSpillingPastBlock_isClampedToBlock() {
        long blockStart = 100L;
        String[] lines = {"Hello", "World", "End"};
        long[] durations = {1 * US, 2 * US, 3 * US};

        TimelineMapper.LineTimeline t =
                TimelineMapper.buildTimeline(blockStart, lines, durations);

        // Scene starts inside line 2 and runs way past the block end.
        long[] window = TimelineMapper.timeWindowForSpan(t, 111L, 9_999L);
        assertEquals(3 * US, window[0]); // line 2 timeStart
        assertEquals(6 * US, window[1]); // clamped to block end (line 2 timeEnd)
    }

    // ---- Extra: null timeline -> sentinel (total) ------------------------

    @Test
    public void timeWindowForSpan_nullTimeline_returnsSentinel() {
        long[] window = TimelineMapper.timeWindowForSpan(null, 0L, 10L);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, window[0]);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, window[1]);
    }

    // ---- Extra: mismatched array lengths -> IllegalArgumentException ------

    @Test
    public void buildTimeline_mismatchedLengths_throws() {
        try {
            TimelineMapper.buildTimeline(0L, new String[]{"a", "b"}, new long[]{1L});
            fail("expected IllegalArgumentException for mismatched lines/durations");
        } catch (IllegalArgumentException expected) {
            assertTrue(true);
        }
    }

    // ---- Extra: empty block -> empty timeline, sentinel window -----------

    @Test
    public void buildTimeline_emptyBlock_isTotal() {
        TimelineMapper.LineTimeline t =
                TimelineMapper.buildTimeline(42L, new String[0], new long[0]);
        assertEquals(0, t.lineCount());
        assertEquals(0L, t.totalDurationUs());

        long[] window = TimelineMapper.timeWindowForSpan(t, 0L, 100L);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, window[0]);
        assertEquals(TimelineMapper.NO_OVERLAP_VALUE, window[1]);
    }
}
