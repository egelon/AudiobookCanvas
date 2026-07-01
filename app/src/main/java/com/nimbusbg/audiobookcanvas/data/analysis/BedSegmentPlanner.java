package com.nimbusbg.audiobookcanvas.data.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure planner for PRE-RENDERED ambience-bed segments: scene-aligned bed windows
 * in &rarr; renderable clips with baked piecewise-linear gain envelopes out.
 *
 * <p><b>Why pre-rendered:</b> the bundled {@code android_audio_mixer} library
 * (wrapped by {@code AudioMixingRepository}) has NO per-input looping, fades,
 * end times or crossfades &mdash; a mixer input only supports {@code setVolume}
 * + {@code setStartTimeUs}. Fade-ins/outs, scene&rarr;scene crossfades and
 * volume ramps therefore cannot happen at mix time. Instead, each bed is
 * pre-rendered into a clip of exact length whose gain envelope is baked into
 * the samples: an Android-side renderer consumes each {@link BedSegment}
 * (loop-filling the source asset to {@code durationUs}, multiplying by the
 * envelope, writing a WAV) and drops the result into the mix as a plain static
 * input at {@code startUs}. This class is the PURE half of that split: it only
 * decides <i>what</i> to render. No Android/Room/IO, no RNG, no clock &mdash;
 * the plan is a deterministic function of its inputs.</p>
 *
 * <h3>Carry-over (why merging exists)</h3>
 * Consecutive windows of the SAME bed file merge into ONE segment (a "run")
 * whenever the next window starts within {@link #CROSSFADE_US} of the run's
 * end, so a bed shared by adjacent scenes (e.g. rain continuing across a scene
 * cut) never re-triggers, dips, or double-renders at the cut &mdash; it plays
 * through with at most a {@link #VOLUME_RAMP_US} volume ramp where the two
 * scenes chose different volumes. A real gap (wider than the
 * {@link #MERGE_EPSILON_US} jitter tolerance but at most {@link #CROSSFADE_US})
 * is bridged by holding the previous volume through it: two separately faded
 * copies of the SAME file would otherwise overlap around the gap at different
 * loop phases (flange/echo). Only gaps STRICTLY wider than {@link #CROSSFADE_US}
 * split into two segments, whose head/tail extensions then can no longer
 * overlap. Additionally, {@code openAtStart}/{@code openAtEnd} mark windows
 * whose OWNING SCENE extends beyond this block's text: when the window that
 * establishes the run's start (resp. bounds the run's end) carries the flag and
 * the run touches the page head (resp. tail), the bed is conceptually already
 * playing (resp. keeps playing), so the fade-in (resp. fade-out) is skipped and
 * the bed audibly continues across the page boundary. Windows fully contained
 * inside the run never decide these flags.
 *
 * <h3>Crossfade mechanics</h3>
 * A segment extends {@link #CROSSFADE_US}{@code /2} BEFORE its first window
 * start and AFTER its last window end (clamped to the page), and its fade spans
 * the full {@link #CROSSFADE_US}, centered on the raw scene boundary. At a cut
 * between two DIFFERENT beds, the outgoing and incoming segments therefore
 * overlap in time around the cut &mdash; one fading out while the other fades
 * in. The mixer simply plays both in parallel; the overlap of the two baked
 * fades IS the crossfade. No extra mixer feature is needed.
 *
 * <h3>Conventions</h3>
 * <ul>
 *   <li>All times are MICROSECONDS on the rendered page-audio timeline; ranges
 *       are half-open {@code [startUs, endUs)}, consistent with
 *       {@link TimelineMapper} (whose scene time windows are the usual source
 *       of {@link BedWindow}s).</li>
 *   <li>{@link BedSegment#getStartUs()} is the ABSOLUTE placement on the page;
 *       {@link GainPoint#getTUs()} is RELATIVE to the segment start.</li>
 *   <li>{@link GainPoint#getGain()} is the ABSOLUTE amplitude factor in
 *       {@code [0, 1]} &mdash; the window's {@code volume/100} is already baked
 *       in. The renderer applies the envelope directly (linear interpolation
 *       between breakpoints) and must NOT scale by the window volume again.</li>
 *   <li>Envelope invariants (degenerate short segments may collapse ramps, but
 *       these always hold): first point at {@code tUs == 0}; last point at
 *       {@code tUs == durationUs}; {@code tUs} non-decreasing; every gain in
 *       {@code [0, 1]}.</li>
 *   <li>Output is sorted by {@code (startUs, sourceFilePath)} and is identical
 *       for any ordering of the input windows.</li>
 * </ul>
 */
public final class BedSegmentPlanner {

    /**
     * Total crossfade span at a scene cut (µs): a segment extends
     * {@code CROSSFADE_US/2} past its raw boundary and fades over the full span,
     * so two different beds meeting at a cut overlap by exactly this long.
     */
    public static final long CROSSFADE_US = 1_500_000L;

    /** Ramp length for a volume change WITHIN a merged segment (µs). */
    public static final long VOLUME_RAMP_US = 500_000L;

    /** Two windows of the same file merge when the gap between them is at most this (µs). */
    static final long MERGE_EPSILON_US = 50_000L;

    private BedSegmentPlanner() {
        // pure static helper; no instances
    }

    /**
     * Plan the renderable bed segments for one page.
     *
     * <p>Pipeline:</p>
     * <ol>
     *   <li><b>Sanitize:</b> drop null windows, null file paths, non-positive
     *       volumes, and windows that are empty ({@code endUs <= startUs}) after
     *       clamping both times to {@code [0, pageDurationUs]}.</li>
     *   <li><b>Group &amp; merge:</b> group by exact {@code filePath}; sort each
     *       group by {@code startUs} (ties: shorter first). Consecutive windows
     *       merge into one run while {@code next.startUs <= runEnd +}
     *       {@link #MERGE_EPSILON_US}. A run keeps its ordered sub-spans
     *       {@code (spanStart, spanEnd, volume)}, each sub-span's start clamped
     *       to the previous sub-span's end so they never overlap; a window fully
     *       swallowed by the previous span contributes no audible sub-span.</li>
     *   <li><b>Place:</b> one segment per run, extended by
     *       {@link #CROSSFADE_US}{@code /2} at the head/tail unless the matching
     *       fade is skipped by page-boundary carry-over (window
     *       {@code openAtStart} at the page head / {@code openAtEnd} at the page
     *       tail, within {@link #MERGE_EPSILON_US}), clamped to the page.</li>
     *   <li><b>Envelope:</b> head fade-in from silence (centered on the raw run
     *       start), one {@link #VOLUME_RAMP_US}-long ramp centered on every
     *       sub-span boundary whose volume changes (the boundary is the midpoint
     *       of {@code [prevSpan.end, nextSpan.start]}; the two coincide for
     *       adjacent windows), tail fade-out to silence (centered on the raw run
     *       end). Ramp points are clamped between the fade-in end and the
     *       fade-out start, and any clamp collision bumps a point just past the
     *       previous one so {@code tUs} stays non-decreasing.</li>
     * </ol>
     *
     * @param windows        bed windows on the page timeline (null tolerated;
     *                       null or unusable entries are skipped)
     * @param pageDurationUs total rendered page duration (µs)
     * @return the render plan, sorted by {@code (startUs, sourceFilePath)};
     *         empty for null/empty input or a non-positive page duration;
     *         never null
     */
    public static List<BedSegment> plan(List<BedWindow> windows, long pageDurationUs) {
        List<BedSegment> out = new ArrayList<>();
        if (windows == null || windows.isEmpty() || pageDurationUs <= 0) {
            return out;
        }

        // (1) Sanitize + (2a) group by exact file path. TreeMap gives a
        // deterministic group order independent of the input ordering.
        Map<String, List<BedWindow>> byFile = new TreeMap<>();
        for (BedWindow w : windows) {
            if (w == null || w.getFilePath() == null || w.getVolume() <= 0) {
                continue;
            }
            long start = clamp(w.getStartUs(), 0L, pageDurationUs);
            long end = clamp(w.getEndUs(), 0L, pageDurationUs);
            if (end <= start) {
                continue;
            }
            List<BedWindow> group = byFile.get(w.getFilePath());
            if (group == null) {
                group = new ArrayList<>();
                byFile.put(w.getFilePath(), group);
            }
            group.add(new BedWindow(w.getFilePath(), w.getVolume(), start, end,
                    w.isOpenAtStart(), w.isOpenAtEnd()));
        }

        // (2b) Merge each group's windows into runs and plan one segment per run.
        for (Map.Entry<String, List<BedWindow>> entry : byFile.entrySet()) {
            List<BedWindow> group = entry.getValue();
            group.sort(BedSegmentPlanner::compareWindows);

            int i = 0;
            while (i < group.size()) {
                BedWindow first = group.get(i);
                BedWindow last = first;
                List<Span> spans = new ArrayList<>();
                spans.add(new Span(first.getStartUs(), first.getEndUs(), first.getVolume()));
                long runEnd = first.getEndUs();

                int j = i + 1;
                while (j < group.size()
                        && group.get(j).getStartUs() <= runEnd + MERGE_EPSILON_US) {
                    BedWindow next = group.get(j);
                    last = next;
                    long spanStart = Math.max(next.getStartUs(), runEnd);
                    if (next.getEndUs() > spanStart) {
                        spans.add(new Span(spanStart, next.getEndUs(), next.getVolume()));
                        runEnd = next.getEndUs();
                    }
                    // else: fully swallowed by the previous span; nothing audible to add.
                    j++;
                }

                BedSegment segment = planRun(entry.getKey(), spans, first, last, pageDurationUs);
                if (segment != null) {
                    out.add(segment);
                }
                i = j;
            }
        }

        // (6) Deterministic order. List.sort is stable, and segments tying on
        // (startUs, sourceFilePath) can only come from the same group, whose run
        // order is already input-order-independent.
        out.sort((a, b) -> {
            int c = Long.compare(a.getStartUs(), b.getStartUs());
            return c != 0 ? c : a.getSourceFilePath().compareTo(b.getSourceFilePath());
        });
        return out;
    }

    /**
     * Deterministic, input-order-independent window ordering within one file
     * group: by start, then end (ties: shorter first), then volume, then the
     * open flags. Windows equal on every field are interchangeable.
     */
    private static int compareWindows(BedWindow a, BedWindow b) {
        int c = Long.compare(a.getStartUs(), b.getStartUs());
        if (c != 0) {
            return c;
        }
        c = Long.compare(a.getEndUs(), b.getEndUs());
        if (c != 0) {
            return c;
        }
        c = Integer.compare(a.getVolume(), b.getVolume());
        if (c != 0) {
            return c;
        }
        c = Boolean.compare(a.isOpenAtStart(), b.isOpenAtStart());
        if (c != 0) {
            return c;
        }
        return Boolean.compare(a.isOpenAtEnd(), b.isOpenAtEnd());
    }

    /**
     * Turn one merged run into a placed segment with its baked envelope; null
     * when the run degenerates to nothing renderable.
     */
    private static BedSegment planRun(String filePath, List<Span> spans, BedWindow first,
                                      BedWindow last, long pageDurationUs) {
        if (spans.isEmpty()) {
            return null; // defensive: the first window always contributes a span
        }
        long s0 = spans.get(0).startUs;
        long e0 = spans.get(spans.size() - 1).endUs;

        // Page-boundary carry-over: the owning scene extends past the block AND
        // the run touches the page edge -> the bed is conceptually continuous,
        // so do not re-trigger a fade at this edge.
        boolean fadeInSkipped = first.isOpenAtStart() && s0 <= MERGE_EPSILON_US;
        boolean fadeOutSkipped = last.isOpenAtEnd() && e0 >= pageDurationUs - MERGE_EPSILON_US;

        long half = CROSSFADE_US / 2;
        long segStart = fadeInSkipped ? s0 : Math.max(0L, s0 - half);
        long segEnd = fadeOutSkipped ? e0 : Math.min(pageDurationUs, e0 + half);
        long durationUs = segEnd - segStart;
        if (durationUs <= 0) {
            return null;
        }

        float gFirst = gainOf(spans.get(0).volume);
        float gLast = gainOf(spans.get(spans.size() - 1).volume);

        // Fade bounds, relative to segStart. When a fade is skipped, its bound
        // collapses to the segment edge so ramp clamping degrades gracefully.
        long fadeInEndT = fadeInSkipped ? 0L : Math.min(durationUs, (s0 - segStart) + half);
        long fadeOutStartT = fadeOutSkipped ? durationUs : Math.max(0L, (e0 - segStart) - half);

        List<GainPoint> envelope = new ArrayList<>();

        // Head: silence -> gFirst, centered on the raw run start s0 (full
        // CROSSFADE_US when the whole head extension was available).
        if (fadeInSkipped) {
            envelope.add(new GainPoint(0L, gFirst));
        } else {
            envelope.add(new GainPoint(0L, 0f));
            appendPoint(envelope, fadeInEndT, gFirst, durationUs);
        }

        // Internal volume changes: a VOLUME_RAMP_US ramp centered on each
        // sub-span boundary whose volume differs, clamped between the fades.
        long rampHalf = VOLUME_RAMP_US / 2;
        for (int k = 1; k < spans.size(); k++) {
            Span prev = spans.get(k - 1);
            Span cur = spans.get(k);
            if (prev.volume == cur.volume) {
                continue;
            }
            // Midpoint of [prev.end, cur.start]; identical to the shared
            // boundary for adjacent windows (gaps are <= MERGE_EPSILON_US).
            long boundary = (prev.endUs + cur.startUs) / 2;
            long t1 = clamp(boundary - rampHalf - segStart, fadeInEndT, fadeOutStartT);
            long t2 = clamp(boundary + rampHalf - segStart, fadeInEndT, fadeOutStartT);
            appendPoint(envelope, t1, gainOf(prev.volume), durationUs);
            appendPoint(envelope, t2, gainOf(cur.volume), durationUs);
        }

        // Tail: gLast -> silence, centered on the raw run end e0; or carried out
        // across the page boundary at full gain.
        if (fadeOutSkipped) {
            appendPoint(envelope, durationUs, gLast, durationUs);
        } else {
            appendPoint(envelope, fadeOutStartT, gLast, durationUs);
            appendPoint(envelope, durationUs, 0f, durationUs);
        }

        return new BedSegment(filePath, segStart, durationUs, envelope);
    }

    /**
     * Append an envelope breakpoint, enforcing the invariants: {@code t} never
     * decreases (a clamp collision bumps the point to {@code prevT + 1}) and
     * never leaves {@code [0, durationUs]}. Because every appended point is
     * capped at {@code durationUs}, appending the final point at
     * {@code durationUs} always lands exactly on the segment end.
     */
    private static void appendPoint(List<GainPoint> envelope, long tUs, float gain,
                                    long durationUs) {
        long t = tUs;
        if (!envelope.isEmpty()) {
            long prevT = envelope.get(envelope.size() - 1).getTUs();
            if (t <= prevT) {
                t = prevT + 1;
            }
        }
        if (t > durationUs) {
            t = durationUs;
        }
        if (t < 0) {
            t = 0;
        }
        envelope.add(new GainPoint(t, gain));
    }

    /** Window volume (0..100) &rarr; absolute gain, clamped into {@code [0, 1]}. */
    private static float gainOf(int volume) {
        float g = volume / 100f;
        return Math.max(0f, Math.min(1f, g));
    }

    private static long clamp(long value, long lo, long hi) {
        return Math.max(lo, Math.min(hi, value));
    }

    /** One audible sub-span of a run: {@code [startUs, endUs)} at a constant volume. */
    private static final class Span {
        final long startUs;
        final long endUs;
        final int volume;

        Span(long startUs, long endUs, int volume) {
            this.startUs = startUs;
            this.endUs = endUs;
            this.volume = volume;
        }
    }

    // ======================================================================
    // Value types (plain POJOs — no Android/Room).
    // ======================================================================

    /**
     * One bed layer's presence in one scene window on the page timeline
     * (half-open {@code [startUs, endUs)}, µs). {@code volume} is 0..100
     * (values above 100 clamp to full scale at gain time).
     * {@code openAtStart}/{@code openAtEnd} flag that the OWNING SCENE extends
     * beyond the block's start/end &mdash; i.e. the bed is carried across the
     * page boundary and must not re-trigger a fade there.
     */
    public static final class BedWindow {
        private final String filePath;
        private final int volume;
        private final long startUs;
        private final long endUs;
        private final boolean openAtStart;
        private final boolean openAtEnd;

        public BedWindow(String filePath, int volume, long startUs, long endUs,
                         boolean openAtStart, boolean openAtEnd) {
            this.filePath = filePath;
            this.volume = volume;
            this.startUs = startUs;
            this.endUs = endUs;
            this.openAtStart = openAtStart;
            this.openAtEnd = openAtEnd;
        }

        public String getFilePath() { return filePath; }
        public int getVolume() { return volume; }
        public long getStartUs() { return startUs; }
        public long getEndUs() { return endUs; }
        public boolean isOpenAtStart() { return openAtStart; }
        public boolean isOpenAtEnd() { return openAtEnd; }
    }

    /**
     * One envelope breakpoint. {@code tUs} is RELATIVE to the segment start;
     * {@code gain} is the ABSOLUTE amplitude factor in {@code [0, 1]} (the
     * window's {@code volume/100} is baked in). The envelope is piecewise
     * LINEAR: interpolate linearly between consecutive points.
     */
    public static final class GainPoint {
        private final long tUs;
        private final float gain;

        public GainPoint(long tUs, float gain) {
            this.tUs = tUs;
            this.gain = gain;
        }

        public long getTUs() { return tUs; }
        public float getGain() { return gain; }
    }

    /**
     * One renderable clip: loop-fill {@code sourceFilePath} to
     * {@code durationUs}, multiply by the piecewise-linear {@code envelope},
     * and place the result statically on the page at ABSOLUTE {@code startUs}.
     * The envelope list is unmodifiable and satisfies the class-doc invariants.
     */
    public static final class BedSegment {
        private final String sourceFilePath;
        private final long startUs;
        private final long durationUs;
        private final List<GainPoint> envelope;

        public BedSegment(String sourceFilePath, long startUs, long durationUs,
                          List<GainPoint> envelope) {
            this.sourceFilePath = sourceFilePath;
            this.startUs = startUs;
            this.durationUs = durationUs;
            this.envelope = envelope == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(envelope));
        }

        public String getSourceFilePath() { return sourceFilePath; }
        public long getStartUs() { return startUs; }
        public long getDurationUs() { return durationUs; }
        public List<GainPoint> getEnvelope() { return envelope; }
    }
}
