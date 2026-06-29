package com.nimbusbg.audiobookcanvas.data.analysis;

import java.nio.charset.StandardCharsets;

/**
 * Maps a scene's UTF-8 byte span onto a time window of the rendered page audio
 * (soundscape Phase C, task 15).
 *
 * <p>A block's page audio is the SEQUENTIAL concatenation of its per-line clips
 * ({@code AudioMixingRepository.stitchAudioFiles}), so the play order plus each
 * clip's duration define a cumulative timeline: line 0 occupies
 * {@code [0, d0)}, line 1 {@code [d0, d0+d1)}, etc. Each line also maps to a
 * contiguous UTF-8 BYTE sub-range of the block: cumulative byte lengths of the
 * block's lines, offset by the block's {@code start_offset}. Intersecting a
 * scene's byte span with the block selects a contiguous set of lines &rarr; a
 * time window.
 *
 * <p>This class is PURE: it never reads audio files. Durations are supplied by
 * the caller (task 16 obtains them from the rendered clips, e.g. via
 * {@code MediaExtractor}), so {@link #buildTimeline} stays unit-testable and
 * independent of how durations are measured.
 *
 * <h3>Conventions</h3>
 * <ul>
 *   <li>Byte ranges are half-open {@code [byteStart, byteEnd)} and ABSOLUTE
 *       (offset by {@code blockStartOffset}), consistent with
 *       {@code readSpan}/{@code ChunkOffsets}/{@code Scene}.</li>
 *   <li>Time ranges are half-open {@code [timeStart, timeEnd)} in microseconds,
 *       cumulative from {@code lineDurationsUs}.</li>
 *   <li>Line byte ranges are CONTIGUOUS (no separator bytes): line {@code i}'s
 *       {@code byteEnd} equals line {@code i+1}'s {@code byteStart}.</li>
 * </ul>
 */
public final class TimelineMapper {

    /**
     * Sentinel value filled into BOTH slots of the returned window when a scene
     * does not overlap the block (see
     * {@link #timeWindowForSpan(LineTimeline, long, long)}). Consumers (task 16)
     * detect "no overlap" by testing {@code window[0] == NO_OVERLAP_VALUE}.
     */
    public static final long NO_OVERLAP_VALUE = -1L;

    private TimelineMapper() {
        // pure static helper; no instances
    }

    /**
     * Per-line byte and time ranges for one block's page audio. Immutable.
     */
    public static final class LineTimeline {
        private final long[] byteStarts;
        private final long[] byteEnds;
        private final long[] timeStarts;
        private final long[] timeEnds;

        LineTimeline(long[] byteStarts, long[] byteEnds, long[] timeStarts, long[] timeEnds) {
            this.byteStarts = byteStarts;
            this.byteEnds = byteEnds;
            this.timeStarts = timeStarts;
            this.timeEnds = timeEnds;
        }

        /** Number of lines in the block. */
        public int lineCount() {
            return byteStarts.length;
        }

        /** Absolute byte start (inclusive) of line {@code i}. */
        public long byteStart(int i) {
            return byteStarts[i];
        }

        /** Absolute byte end (exclusive) of line {@code i}. */
        public long byteEnd(int i) {
            return byteEnds[i];
        }

        /** Time start (inclusive, µs) of line {@code i}. */
        public long timeStart(int i) {
            return timeStarts[i];
        }

        /** Time end (exclusive, µs) of line {@code i}. */
        public long timeEnd(int i) {
            return timeEnds[i];
        }

        /** Total page-audio duration (µs); {@code 0} for an empty block. */
        public long totalDurationUs() {
            return timeEnds.length == 0 ? 0L : timeEnds[timeEnds.length - 1];
        }

        /** Absolute byte start of the block ({@code blockStartOffset}). */
        public long blockByteStart() {
            return byteStarts.length == 0 ? 0L : byteStarts[0];
        }

        /** Absolute byte end (exclusive) of the block. */
        public long blockByteEnd() {
            return byteEnds.length == 0 ? 0L : byteEnds[byteEnds.length - 1];
        }
    }

    /**
     * Build the per-line byte + time timeline for a block.
     *
     * @param blockStartOffset absolute UTF-8 byte offset of the block's first
     *                         line in the immutable source file
     * @param lines            the block's lines, in play order
     * @param lineDurationsUs  each line clip's duration in microseconds, same
     *                         length and order as {@code lines}
     * @return an immutable {@link LineTimeline}; an empty timeline for an empty
     *         block (or {@code null} arrays)
     * @throws IllegalArgumentException if {@code lines.length != lineDurationsUs.length}
     */
    public static LineTimeline buildTimeline(long blockStartOffset, String[] lines,
                                             long[] lineDurationsUs) {
        if (lines == null || lineDurationsUs == null) {
            return new LineTimeline(new long[0], new long[0], new long[0], new long[0]);
        }
        if (lines.length != lineDurationsUs.length) {
            throw new IllegalArgumentException(
                    "lines.length (" + lines.length + ") != lineDurationsUs.length ("
                            + lineDurationsUs.length + ")");
        }

        int n = lines.length;
        long[] byteStarts = new long[n];
        long[] byteEnds = new long[n];
        long[] timeStarts = new long[n];
        long[] timeEnds = new long[n];

        long byteCursor = blockStartOffset;
        long timeCursor = 0L;
        for (int i = 0; i < n; i++) {
            int lineBytes = lines[i] == null
                    ? 0
                    : lines[i].getBytes(StandardCharsets.UTF_8).length;
            byteStarts[i] = byteCursor;
            byteCursor += lineBytes;
            byteEnds[i] = byteCursor;

            timeStarts[i] = timeCursor;
            timeCursor += lineDurationsUs[i];
            timeEnds[i] = timeCursor;
        }

        return new LineTimeline(byteStarts, byteEnds, timeStarts, timeEnds);
    }

    /**
     * Map a scene's byte span to the time window covering every line it overlaps,
     * clamped to the block.
     *
     * <p>A line overlaps the scene when its half-open byte range intersects the
     * scene's: {@code line.byteStart < sceneEndByte && line.byteEnd > sceneStartByte}.
     * Because lines are contiguous and ordered, the overlapping lines form a
     * contiguous run, so the window is {@code [timeStart(first), timeEnd(last)]}
     * &mdash; inherently clamped to the block's timeline even when the scene
     * extends beyond the block.
     *
     * @param t             the block's timeline ({@code null} tolerated)
     * @param sceneStartByte scene byte start (inclusive)
     * @param sceneEndByte   scene byte end (exclusive)
     * @return {@code {startUs, endUs}} covering the overlapping lines, or
     *         {@code {NO_OVERLAP_VALUE, NO_OVERLAP_VALUE}} when the scene does not
     *         overlap this block
     */
    public static long[] timeWindowForSpan(LineTimeline t, long sceneStartByte,
                                           long sceneEndByte) {
        if (t == null) {
            return noOverlap();
        }

        int first = -1;
        int last = -1;
        for (int i = 0; i < t.lineCount(); i++) {
            boolean overlaps = t.byteStart(i) < sceneEndByte && t.byteEnd(i) > sceneStartByte;
            if (overlaps) {
                if (first == -1) {
                    first = i;
                }
                last = i;
            }
        }

        if (first == -1) {
            return noOverlap();
        }
        return new long[]{t.timeStart(first), t.timeEnd(last)};
    }

    private static long[] noOverlap() {
        return new long[]{NO_OVERLAP_VALUE, NO_OVERLAP_VALUE};
    }
}
