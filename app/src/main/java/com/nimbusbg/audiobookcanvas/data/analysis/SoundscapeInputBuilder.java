package com.nimbusbg.audiobookcanvas.data.analysis;

import com.nimbusbg.audiobookcanvas.data.analysis.TimelineMapper.LineTimeline;
import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeInput;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure assembly of "scenes + resolved layers + block timeline &rarr; per-scene
 * {@link SceneWindow}s" (scene-aligned baking): each overlapping scene's time window on
 * the page audio, its BED layers (pre-rendered downstream via {@code BedSegmentPlanner} +
 * {@code AmbienceRenderRepository}) and its deterministically scheduled ONESHOT
 * {@link SoundscapeInput}s. This is the non-trivial decision that ties the soundscape
 * engine together; the actual {@code AudioMixer} call + file moves are thin glue around
 * the output of this class.
 *
 * <p>PURE: no Android/Room/IO. It composes the already-pure {@link TimelineMapper}
 * (task 15, byte-span &rarr; time window) and {@link OneShotScheduler} (task 14,
 * window + frequency + seed &rarr; firing times).</p>
 *
 * <h3>Line-span newline convention (the task-16 CONSISTENCY GOTCHA)</h3>
 * Task 10's {@code LlmSceneAnalyzer.byteOffsetOfLine} computes scene byte spans by
 * appending the {@code '\n'} separator after every line EXCEPT the last, whereas
 * {@code TimelineMapper.buildTimeline} accumulates raw line byte lengths with NO
 * separator. To keep a scene's persisted {@code start/end_offset} consistent with the
 * timeline's byte coordinates, this builder STANDARDIZES on the <b>newline-INCLUSIVE</b>
 * convention: it feeds {@link #linesWithNewlines(String[])} (each line + {@code '\n'}
 * except the last) into {@code buildTimeline}, so each line's byte span includes its
 * trailing newline byte — matching the scene spans. (A line's duration is unaffected;
 * only the byte counting changes.) Pass {@code blockStartOffset = textBlock.start_offset}
 * and the block's own lines so byte coordinates share an origin.
 */
public final class SoundscapeInputBuilder {

    public static final String ROLE_BED = "BED";
    public static final String ROLE_ONESHOT = "ONESHOT";

    private SoundscapeInputBuilder() {
        // pure static helper; no instances
    }

    /**
     * Build the per-scene windows for one block (Phase 5, scene-aligned baking): one
     * {@link SceneWindow} per scene overlapping the block, carrying the scene's time
     * window on the page audio, its bed carry-over flags, its BED layers (kept as
     * {@link LayerSpec}s for the caller's bed pre-render pipeline) and its ONESHOT
     * layers already scheduled into {@link SoundscapeInput}s.
     *
     * <p>Uses the newline-INCLUSIVE line-span convention: the timeline is built over
     * {@link #linesWithNewlines(String[])} so each line's byte span includes its trailing
     * newline byte, matching Task 10's persisted scene byte spans — see the class-level
     * "Line-span newline convention" consistency gotcha.</p>
     *
     * @param blockStartOffset absolute UTF-8 byte offset of the block's first line
     * @param rawLines         the block's lines (block text split by {@code "\n"});
     *                         newline reconciliation is applied internally
     * @param lineDurationsUs  per-line clip durations (µs), same length/order as
     *                         {@code rawLines} (see {@link #durationsFromClips} for real
     *                         measured durations, {@link #proportionalDurationsUs} for
     *                         the approximation fallback)
     * @param scenes           scenes overlapping the block, each with its selected layers
     * @return one {@link SceneWindow} per overlapping scene, in scene input order; scenes
     *         that do not overlap the block are skipped; never null (empty list for
     *         null/empty scenes or an empty block)
     */
    public static List<SceneWindow> buildWindows(long blockStartOffset, String[] rawLines,
                                                 long[] lineDurationsUs, List<SceneSpec> scenes) {
        return buildWindows(blockStartOffset, rawLines, lineDurationsUs, scenes, null);
    }

    /**
     * {@link #buildWindows(long, String[], long[], List)} with timed one-shots: a ONESHOT layer whose
     * {@link CueTiming} has moments fires once at each, at the time {@code clock} gives the END of its
     * sentence (right after the narration says it), clamped into the scene window; two fires of one layer
     * closer than {@link OneShotScheduler#MIN_GAP_US} keep the first. Without a clock, or for a one-shot
     * without moments, the scheduler places it as before.
     */
    public static List<SceneWindow> buildWindows(long blockStartOffset, String[] rawLines,
                                                 long[] lineDurationsUs, List<SceneSpec> scenes,
                                                 AnchorClock clock) {
        List<SceneWindow> out = new ArrayList<>();
        if (scenes == null || scenes.isEmpty()) {
            return out;
        }

        LineTimeline timeline =
                TimelineMapper.buildTimeline(blockStartOffset, linesWithNewlines(rawLines), lineDurationsUs);
        if (timeline.lineCount() == 0) {
            return out; // empty block: no windows (block byte bounds would be meaningless)
        }

        for (SceneSpec scene : scenes) {
            if (scene == null) {
                continue;
            }
            long[] window =
                    TimelineMapper.timeWindowForSpan(timeline, scene.getStartByte(), scene.getEndByte());
            if (window[0] == TimelineMapper.NO_OVERLAP_VALUE) {
                continue; // scene does not overlap this block
            }
            long startUs = window[0];
            long endUs = window[1];
            boolean openAtStart = scene.getStartByte() < timeline.blockByteStart();
            boolean openAtEnd = scene.getEndByte() > timeline.blockByteEnd();

            List<LayerSpec> bedLayers = new ArrayList<>();
            List<SoundscapeInput> oneshots = new ArrayList<>();
            if (scene.getLayers() != null) {
                for (LayerSpec layer : scene.getLayers()) {
                    if (layer == null) {
                        continue;
                    }
                    if (ROLE_ONESHOT.equals(layer.getRole())) {
                        File file = layer.getFilePath() == null ? null : new File(layer.getFilePath());
                        int freq = layer.getOneshotFrequencyPerMin() == null
                                ? 0 : layer.getOneshotFrequencyPerMin();
                        CueTiming timing = layer.getTiming();
                        long[] times = clock != null && timing != null && !timing.getAt().isEmpty()
                                ? timedFires(timing, clock, startUs, endUs)
                                : OneShotScheduler.schedule(startUs, endUs, freq, layer.getSeed());
                        oneshots.add(new SoundscapeInput(
                                file, ROLE_ONESHOT, layer.getVolume(), startUs, endUs, false, times));
                    } else {
                        // BED (and any non-one-shot role): kept as the LayerSpec itself —
                        // the caller resolves it into pre-rendered bed segments.
                        bedLayers.add(layer);
                    }
                }
            }
            out.add(new SceneWindow(startUs, endUs, openAtStart, openAtEnd, bedLayers, oneshots));
        }
        return out;
    }

    /** The fire times of a timed one-shot: the end of each moment's sentence, in the window, gaps kept. */
    static long[] timedFires(CueTiming timing, AnchorClock clock, long startUs, long endUs) {
        List<Long> times = new ArrayList<>();
        for (long[] at : timing.getAt()) {
            times.add(Math.max(startUs, Math.min(endUs - 1, clock.timeOf(at[1]))));
        }
        Collections.sort(times);
        List<Long> kept = new ArrayList<>();
        for (long t : times) {
            if (kept.isEmpty() || t - kept.get(kept.size() - 1) >= OneShotScheduler.MIN_GAP_US) {
                kept.add(t);
            }
        }
        long[] out = new long[kept.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = kept.get(i);
        }
        return out;
    }

    /**
     * The window a BED layer of {@code window} plays in: the scene window, except that a layered bed
     * with a {@link CueTiming} {@code from} starts at its sentence's start and one with {@code until}
     * stops at its sentence's end (times from {@code clock}); a bound outside the window is ignored. A
     * bed that starts or stops inside the scene does not carry over from / into the neighbour page there,
     * so {@link BedSegmentPlanner} fades it in / out at that point.
     */
    public static BedSegmentPlanner.BedWindow bedWindowFor(LayerSpec bed, SceneWindow window, AnchorClock clock) {
        long start = window.getStartUs(), end = window.getEndUs();
        boolean openAtStart = window.isOpenAtStart(), openAtEnd = window.isOpenAtEnd();
        CueTiming timing = bed.getTiming();
        if (clock != null && timing != null) {
            if (timing.getFrom() != null) {
                long f = clock.timeOf(timing.getFrom()[0]);
                if (f > start && f < end) {
                    start = f;
                    openAtStart = false;
                }
            }
            if (timing.getUntil() != null) {
                long u = clock.timeOf(timing.getUntil()[1]);
                if (u > start && u < end) {
                    end = u;
                    openAtEnd = false;
                }
            }
        }
        return new BedSegmentPlanner.BedWindow(bed.getFilePath(), bed.getVolume(), start, end,
                openAtStart, openAtEnd);
    }

    /**
     * Newline reconciliation: append {@code '\n'} to every line except the last so the
     * per-line byte spans built by {@code TimelineMapper} INCLUDE the inter-line newline
     * byte, matching Task 10's persisted scene byte-span convention.
     */
    static String[] linesWithNewlines(String[] rawLines) {
        if (rawLines == null) {
            return new String[0];
        }
        String[] out = new String[rawLines.length];
        for (int i = 0; i < rawLines.length; i++) {
            String s = rawLines[i] == null ? "" : rawLines[i];
            out[i] = (i < rawLines.length - 1) ? s + "\n" : s;
        }
        return out;
    }

    /**
     * Approximate per-line durations by distributing a known total page duration across
     * the lines in proportion to their UTF-8 byte length. <b>FALLBACK only</b>: the
     * primary path measures each clip's REAL duration before stitching and expands it via
     * {@link #durationsFromClips}; this approximation is used only when that capture is
     * unavailable or untrusted (e.g. process death between stitch and bake, or foreign
     * files polluting the clip folder). The last line absorbs any rounding remainder so
     * the durations sum EXACTLY to {@code totalUs}.
     */
    public static long[] proportionalDurationsUs(String[] rawLines, long totalUs) {
        if (rawLines == null) {
            return new long[0];
        }
        int n = rawLines.length;
        long[] durations = new long[n];
        if (n == 0 || totalUs <= 0) {
            return durations; // all zeros
        }
        long[] byteLens = new long[n];
        long totalBytes = 0;
        for (int i = 0; i < n; i++) {
            byteLens[i] = rawLines[i] == null
                    ? 0 : rawLines[i].getBytes(StandardCharsets.UTF_8).length;
            totalBytes += byteLens[i];
        }
        if (totalBytes <= 0) {
            return durations; // all zeros (nothing to weight by)
        }
        long assigned = 0;
        for (int i = 0; i < n - 1; i++) {
            durations[i] = Math.round((double) totalUs * byteLens[i] / totalBytes);
            assigned += durations[i];
        }
        // Remainder -> exact total, floored at 0: rounding the first n-1 lines UP (≤ +0.5µs
        // each) can push `assigned` past totalUs when the last line is tiny/empty (split
        // with -1 keeps a trailing "" line) — a negative duration would invert the last
        // line's time span. The sub-µs shortfall is irrelevant; never go negative.
        durations[n - 1] = Math.max(0L, totalUs - assigned);
        return durations;
    }

    /**
     * Expand sparse per-CLIP durations into the dense per-LINE durations array
     * {@code TimelineMapper} needs (Phase 5: the ViewModel measures each per-line clip's
     * real duration BEFORE stitching, replacing the {@link #proportionalDurationsUs}
     * approximation). Clip {@code i} starts at raw line {@code clipStartIndices[i]} (the
     * {@code CharacterLine.startIndex} of the line it STARTS at) and covers every line up
     * to the next clip's start line; its whole duration is assigned to its START line and
     * the covered follow-on lines get {@code 0} — time only advances at clip boundaries,
     * which is exactly where the stitched audio advances.
     *
     * @param clipStartIndices raw-line start index of each clip, in stitch (filename) order
     * @param clipDurationsUs  each clip's measured duration (µs), same length/order
     * @param lineCount        number of raw lines in the block
     * @return dense per-line durations (µs) of length {@code lineCount}; duplicate start
     *         indices accumulate onto the same line, and empty clip arrays yield an
     *         all-zeros array. Returns {@code null} — trust the capture fully or not at
     *         all — when the inputs are unusable (null arrays, length mismatch, negative
     *         {@code lineCount}) OR any entry is out of range / negative: a clip that WAS
     *         stitched into the page but dropped here would silently shorten the timeline
     *         and misalign every scene window, so the caller must fall back to
     *         {@link #proportionalDurationsUs} instead.
     */
    public static long[] durationsFromClips(int[] clipStartIndices, long[] clipDurationsUs,
                                            int lineCount) {
        if (clipStartIndices == null || clipDurationsUs == null
                || clipStartIndices.length != clipDurationsUs.length || lineCount < 0) {
            return null;
        }
        long[] durations = new long[lineCount];
        for (int i = 0; i < clipStartIndices.length; i++) {
            int idx = clipStartIndices[i];
            long durationUs = clipDurationsUs[i];
            if (idx < 0 || idx >= lineCount || durationUs < 0) {
                // The clip is IN the stitched audio but can't be placed on the timeline —
                // a partial timeline would misalign everything after it. All or nothing.
                return null;
            }
            durations[idx] += durationUs; // accumulate: duplicate start indices tolerated
        }
        return durations;
    }

    // ======================================================================
    // Value types (plain POJOs — no Android/Room).
    // ======================================================================

    /**
     * One selected layer of a scene: the resolved asset {@code filePath}, its
     * {@code role} ({@code "BED"}/{@code "ONESHOT"}), {@code volume} (0..100), the
     * one-shot {@code oneshotFrequencyPerMin} (null for a bed) and the deterministic
     * {@code seed}. Built by the bake's glue from a resolved {@code SceneLayer} row + the
     * resolved {@code AmbienceAsset.file_path}.
     */
    public static final class LayerSpec {
        private final String filePath;
        private final String role;
        private final int volume;
        private final Integer oneshotFrequencyPerMin; // null for a bed
        private final long seed;
        private final CueTiming timing;               // where it is heard; null = untimed

        public LayerSpec(String filePath, String role, int volume,
                         Integer oneshotFrequencyPerMin, long seed) {
            this(filePath, role, volume, oneshotFrequencyPerMin, seed, null);
        }

        public LayerSpec(String filePath, String role, int volume,
                         Integer oneshotFrequencyPerMin, long seed, CueTiming timing) {
            this.filePath = filePath;
            this.role = role;
            this.volume = volume;
            this.oneshotFrequencyPerMin = oneshotFrequencyPerMin;
            this.seed = seed;
            this.timing = timing;
        }

        public String getFilePath() { return filePath; }
        public String getRole() { return role; }
        public int getVolume() { return volume; }
        public Integer getOneshotFrequencyPerMin() { return oneshotFrequencyPerMin; }
        public long getSeed() { return seed; }
        public CueTiming getTiming() { return timing; }
    }

    /**
     * A scene overlapping the block: its absolute byte span (same convention as
     * {@code Scene.start_offset}/{@code end_offset}) + its selected layers.
     */
    public static final class SceneSpec {
        private final long startByte;
        private final long endByte;
        private final List<LayerSpec> layers;

        public SceneSpec(long startByte, long endByte, List<LayerSpec> layers) {
            this.startByte = startByte;
            this.endByte = endByte;
            this.layers = layers;
        }

        public long getStartByte() { return startByte; }
        public long getEndByte() { return endByte; }
        public List<LayerSpec> getLayers() { return layers; }
    }

    /**
     * One scene's presence on the block's page audio (Phase 5, scene-aligned baking):
     * its time window, whether the scene extends beyond the block on either side (bed
     * carry-over across pages), its BED layers (to be pre-rendered by the bed pipeline)
     * and its already-scheduled ONESHOT inputs. Built by {@link #buildWindows}.
     */
    public static final class SceneWindow {
        private final long startUs;
        private final long endUs;
        private final boolean openAtStart;
        private final boolean openAtEnd;
        private final List<LayerSpec> bedLayers;
        private final List<SoundscapeInput> oneshots;

        public SceneWindow(long startUs, long endUs, boolean openAtStart, boolean openAtEnd,
                           List<LayerSpec> bedLayers, List<SoundscapeInput> oneshots) {
            this.startUs = startUs;
            this.endUs = endUs;
            this.openAtStart = openAtStart;
            this.openAtEnd = openAtEnd;
            this.bedLayers = bedLayers == null
                    ? Collections.emptyList() : Collections.unmodifiableList(bedLayers);
            this.oneshots = oneshots == null
                    ? Collections.emptyList() : Collections.unmodifiableList(oneshots);
        }

        /** Window start (inclusive, µs) on the block's page audio. */
        public long getStartUs() { return startUs; }

        /** Window end (exclusive, µs) on the block's page audio. */
        public long getEndUs() { return endUs; }

        /** True when the scene's byte span starts before this block (bed carries in from the previous page). */
        public boolean isOpenAtStart() { return openAtStart; }

        /** True when the scene's byte span ends after this block (bed carries out to the next page). */
        public boolean isOpenAtEnd() { return openAtEnd; }

        /** The scene's BED (non-one-shot) layers, unscheduled — the caller pre-renders them. Unmodifiable. */
        public List<LayerSpec> getBedLayers() { return bedLayers; }

        /** The scene's ONESHOT layers, already scheduled into {@code SoundscapeInput}s. Unmodifiable. */
        public List<SoundscapeInput> getOneshots() { return oneshots; }
    }
}
