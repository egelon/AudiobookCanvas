package com.nimbusbg.audiobookcanvas.data.analysis;

/**
 * Where a byte of the book is heard on a scene's page: maps an absolute UTF-8 byte offset to µs on the
 * page timeline, so a timed sound ({@link CueTiming}) plays when the narration reaches its sentence.
 *
 * <p>Built from the scene's voiced lines ({@link #fromLines}): line {@code i} spans its bytes
 * {@code [start, end)} and plays for its clip's measured duration, the clips back to back from 0 (the page
 * is their concatenation). Inside a line the time is interpolated by bytes; a byte in a gap between lines
 * is heard when the next line starts; one past the last line, at the page's end. When the clips cannot be
 * matched to the lines one to one, {@link #proportional} spreads the scene's bytes evenly over the page
 * instead. Pure, no Android types.</p>
 *
 * <p>{@link #withSnaps}: where a sentence inside a line was found to end in its clip ({@link PauseFinder}); a byte
 * within {@link #SNAP_TOLERANCE_BYTES} of such a sentence cut is heard at that time instead of the interpolated
 * one (a sound's anchor is its sentence's whitespace-trimmed span, the cut is after the whitespace).</p>
 */
public final class AnchorClock {

    private final long[] starts;
    private final long[] ends;
    private final long[] t0;
    private final long[] dur;
    private final long totalUs;
    /** Sentence cuts (absolute bytes, ascending) and the page µs each is heard at; empty = none. */
    private final long[] snapBytes;
    private final long[] snapUs;

    /** How far from a sentence cut a byte still means that cut (whitespace, never a 40-character sentence). */
    public static final long SNAP_TOLERANCE_BYTES = 8;

    private AnchorClock(long[] starts, long[] ends, long[] t0, long[] dur, long totalUs) {
        this(starts, ends, t0, dur, totalUs, new long[0], new long[0]);
    }

    private AnchorClock(long[] starts, long[] ends, long[] t0, long[] dur, long totalUs, long[] snapBytes,
                        long[] snapUs) {
        this.starts = starts;
        this.ends = ends;
        this.t0 = t0;
        this.dur = dur;
        this.totalUs = totalUs;
        this.snapBytes = snapBytes;
        this.snapUs = snapUs;
    }

    /**
     * This clock with sentence cuts heard at measured times: {@code bytes[k]} (absolute) at {@code timesUs[k]}
     * (page µs). Pairs are sorted by byte; a time outside {@code [0, total]} is clamped. Unusable arrays (null,
     * different lengths) give this clock back.
     */
    public AnchorClock withSnaps(long[] bytes, long[] timesUs) {
        if (bytes == null || timesUs == null || bytes.length != timesUs.length || bytes.length == 0) {
            return this;
        }
        Integer[] order = new Integer[bytes.length];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, (a, b) -> Long.compare(bytes[a], bytes[b]));
        long[] sb = new long[bytes.length], st = new long[bytes.length];
        for (int i = 0; i < order.length; i++) {
            sb[i] = bytes[order[i]];
            st[i] = Math.max(0, Math.min(totalUs, timesUs[order[i]]));
        }
        return new AnchorClock(starts, ends, t0, dur, totalUs, sb, st);
    }

    /** How many lines the clock was built from (1 for {@link #proportional}). */
    public int lineCount() {
        return t0.length;
    }

    /** Where line {@code i} starts on the page (µs), or -1 for no such line. */
    public long lineStartUs(int i) {
        return i >= 0 && i < t0.length ? t0[i] : -1;
    }

    /**
     * @param lineStarts  each voiced line's first byte, in reading order
     * @param lineEnds    each line's end byte (exclusive), same order
     * @param durationsUs each line's clip duration (µs), same order
     * @return the clock, or null when the arrays are unusable (null, different lengths, a negative
     *         duration, an empty or backwards line, lines out of order): use {@link #proportional} then
     */
    public static AnchorClock fromLines(long[] lineStarts, long[] lineEnds, long[] durationsUs) {
        if (lineStarts == null || lineEnds == null || durationsUs == null
                || lineStarts.length != lineEnds.length || lineStarts.length != durationsUs.length
                || lineStarts.length == 0) {
            return null;
        }
        int n = lineStarts.length;
        long[] t0 = new long[n];
        long t = 0;
        for (int i = 0; i < n; i++) {
            if (durationsUs[i] < 0 || lineEnds[i] <= lineStarts[i]
                    || (i > 0 && lineStarts[i] < lineEnds[i - 1])) {
                return null;
            }
            t0[i] = t;
            t += durationsUs[i];
        }
        return new AnchorClock(lineStarts.clone(), lineEnds.clone(), t0, durationsUs.clone(), t);
    }

    /** The scene's bytes {@code [sceneStart, sceneEnd)} spread evenly over {@code totalUs}. */
    public static AnchorClock proportional(long sceneStart, long sceneEnd, long totalUs) {
        long end = Math.max(sceneStart + 1, sceneEnd);
        long total = Math.max(0, totalUs);
        return new AnchorClock(new long[]{sceneStart}, new long[]{end}, new long[]{0}, new long[]{total}, total);
    }

    /** µs on the page at which {@code byteOffset} is heard, in {@code [0, total]}. */
    public long timeOf(long byteOffset) {
        long best = SNAP_TOLERANCE_BYTES + 1;
        long snapped = -1;
        for (int k = 0; k < snapBytes.length; k++) {
            long d = Math.abs(snapBytes[k] - byteOffset);
            if (d < best) {
                best = d;
                snapped = snapUs[k];
            }
        }
        if (snapped >= 0) {
            return snapped;
        }
        for (int i = 0; i < starts.length; i++) {
            if (byteOffset < starts[i]) {
                return t0[i];
            }
            if (byteOffset < ends[i]) {
                return t0[i] + Math.round((double) dur[i] * (byteOffset - starts[i]) / (ends[i] - starts[i]));
            }
        }
        return totalUs;
    }

    public long getTotalUs() {
        return totalUs;
    }
}
