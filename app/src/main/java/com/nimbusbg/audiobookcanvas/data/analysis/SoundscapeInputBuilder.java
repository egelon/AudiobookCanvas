package com.nimbusbg.audiobookcanvas.data.analysis;

import com.nimbusbg.audiobookcanvas.data.analysis.TimelineMapper.LineTimeline;
import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeInput;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure assembly of "scenes + selected layers + block timeline + one-shot schedule
 * &rarr; {@code List<SoundscapeInput>}" (soundscape Phase C, task 16). This is the
 * non-trivial decision that ties the soundscape engine together; the actual
 * {@code AudioMixer} call + file moves are thin glue around the output of this class.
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
     * Build the soundscape inputs for one block.
     *
     * @param blockStartOffset absolute UTF-8 byte offset of the block's first line
     * @param rawLines         the block's lines (block text split by {@code "\n"});
     *                         newline reconciliation is applied internally
     * @param lineDurationsUs  per-line clip durations (µs), same length/order as
     *                         {@code rawLines} (task 16 supplies these from the rendered
     *                         page audio; see {@link #proportionalDurationsUs})
     * @param scenes           scenes overlapping the block, each with its selected layers
     * @return one {@link SoundscapeInput} per layer of every overlapping scene; scenes
     *         that do not overlap the block are skipped; never null
     */
    public static List<SoundscapeInput> build(long blockStartOffset, String[] rawLines,
                                              long[] lineDurationsUs, List<SceneSpec> scenes) {
        List<SoundscapeInput> out = new ArrayList<>();
        if (scenes == null || scenes.isEmpty()) {
            return out;
        }

        LineTimeline timeline =
                TimelineMapper.buildTimeline(blockStartOffset, linesWithNewlines(rawLines), lineDurationsUs);

        for (SceneSpec scene : scenes) {
            if (scene == null || scene.getLayers() == null) {
                continue;
            }
            long[] window =
                    TimelineMapper.timeWindowForSpan(timeline, scene.getStartByte(), scene.getEndByte());
            if (window[0] == TimelineMapper.NO_OVERLAP_VALUE) {
                continue; // scene does not overlap this block
            }
            long startUs = window[0];
            long endUs = window[1];

            for (LayerSpec layer : scene.getLayers()) {
                if (layer == null) {
                    continue;
                }
                File file = layer.getFilePath() == null ? null : new File(layer.getFilePath());
                if (ROLE_ONESHOT.equals(layer.getRole())) {
                    int freq = layer.getOneshotFrequencyPerMin() == null
                            ? 0 : layer.getOneshotFrequencyPerMin();
                    long[] times = OneShotScheduler.schedule(startUs, endUs, freq, layer.getSeed());
                    out.add(new SoundscapeInput(
                            file, ROLE_ONESHOT, layer.getVolume(), startUs, endUs, false, times));
                } else {
                    // BED (and any non-one-shot role): wants to loop-to-fill its window.
                    out.add(new SoundscapeInput(
                            file, layer.getRole(), layer.getVolume(), startUs, endUs, true, new long[0]));
                }
            }
        }
        return out;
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
     * the lines in proportion to their UTF-8 byte length (v1 helper: the per-line clip
     * files are deleted after stitching, so exact per-clip durations are unavailable at
     * bake time — see the task-16 handoff entry). The last line absorbs any rounding
     * remainder so the durations sum EXACTLY to {@code totalUs}.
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
        durations[n - 1] = totalUs - assigned; // remainder -> exact total
        return durations;
    }

    // ======================================================================
    // Value types (plain POJOs — no Android/Room).
    // ======================================================================

    /**
     * One selected layer of a scene: the resolved asset {@code filePath}, its
     * {@code role} ({@code "BED"}/{@code "ONESHOT"}), {@code volume} (0..100), the
     * one-shot {@code oneshotFrequencyPerMin} (null for a bed) and the deterministic
     * {@code seed}. Built by task 16's glue from a {@code SoundscapeSelector.SceneLayerSpec}
     * + the resolved {@code AmbienceAsset.file_path}.
     */
    public static final class LayerSpec {
        private final String filePath;
        private final String role;
        private final int volume;
        private final Integer oneshotFrequencyPerMin; // null for a bed
        private final long seed;

        public LayerSpec(String filePath, String role, int volume,
                         Integer oneshotFrequencyPerMin, long seed) {
            this.filePath = filePath;
            this.role = role;
            this.volume = volume;
            this.oneshotFrequencyPerMin = oneshotFrequencyPerMin;
            this.seed = seed;
        }

        public String getFilePath() { return filePath; }
        public String getRole() { return role; }
        public int getVolume() { return volume; }
        public Integer getOneshotFrequencyPerMin() { return oneshotFrequencyPerMin; }
        public long getSeed() { return seed; }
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
}
