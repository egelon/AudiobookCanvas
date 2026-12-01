package com.nimbusbg.audiobookcanvas.data.analysis;

import java.util.Arrays;

/**
 * Post-processing for a freshly generated sound, before it is written to disk: find the level part
 * of a bed, make a bed loop seamlessly, cut the dead air after a one-shot, and bring both to the
 * loudness of the bundled packs.
 *
 * <p>Clips are float PCM, one array per channel ({@code [2][n]} stereo at 44.1 kHz; any channel
 * count works), full scale = ±1.0. Every method is pure float math: it returns NEW arrays and
 * never modifies its input.</p>
 *
 * <p><b>Output is always finite.</b> A NaN or infinite input sample is read as 0, and a silent
 * clip is never divided by its own (zero) level: silence in, silence out. "Silent" means below
 * −120 dBFS, far under what the 16-bit output can hold, so numerical dust is not amplified into
 * noise. Loudness is measured over all channels together and applied as ONE gain, so the stereo
 * image is kept.</p>
 */
public final class SoundGenAudio {

    private SoundGenAudio() {
        // no instances
    }

    /** Whole-clip RMS target for beds: the median of the bundled packs' beds. */
    public static final float BED_TARGET_DBFS = -21f;

    /** Active-RMS target for one-shots: the median of the bundled packs' one-shots. */
    public static final float ONESHOT_TARGET_DBFS = -13f;

    /** No sample leaves a normalizer above this level. */
    public static final float PEAK_CEILING_DBFS = -1f;

    /** Bed loop crossfade: 2 s at 44.1 kHz. */
    public static final int LOOP_CROSSFADE_FRAMES = 88200;

    /** Block length a bed's level is judged over ({@link #steadyRegion}): 1 s at 44.1 kHz. */
    public static final int STEADY_BLOCK_FRAMES = 44100;

    /** A block is steady when its level is within this many dB of the clip's reference block. */
    public static final float STEADY_TOLERANCE_DB = 3f;

    /**
     * The reference block of {@link #steadyRegion}: the block at this percentile of the clip's block
     * levels, i.e. the level of the clip's loud, sounding part (its plateau).
     */
    public static final int STEADY_REFERENCE_PERCENT = 80;

    /**
     * A bed's steady part is looped by itself only when it is at least this long (20 s). A shorter
     * one is too short a cut to repeat (it once was used, with a warning: hence the name): that bed
     * loops its whole clip instead.
     */
    public static final int STEADY_WARN_FRAMES = 20 * 44100;

    /** One-shot fade-out: 50 ms at 44.1 kHz. */
    public static final int ONESHOT_FADE_FRAMES = 2205;

    /**
     * Trailing-silence threshold, in dB RELATIVE TO THE CLIP'S OWN PEAK (not dBFS) — see
     * {@link #trimTrailingSilence}.
     */
    public static final float SILENCE_DB = -50f;

    /** A frame is "active" when its RMS is at least this share of the loudest frame's RMS. */
    private static final double ACTIVE_FRAME_RATIO = 0.1;

    /** Linear level under which a clip counts as digital silence (−120 dBFS). */
    private static final double SILENCE_FLOOR = 1e-6;

    /** Block length the trailing-silence trim measures level over: 50 ms at 44.1 kHz. */
    private static final int TRIM_BLOCK_FRAMES = 2205;

    /**
     * Finds the part of a clip that holds the level of its plateau: the longest run of consecutive
     * blocks whose RMS is within {@code toleranceDb} of the REFERENCE block's, above or below.
     *
     * <p>It is the part of a generated bed that loops without a dip. The model often fades a sound in
     * over its first seconds and lets it die away over its last ones; looped whole, such a clip
     * nearly vanishes once per loop. How long the part must be to be looped by itself is the
     * caller's rule ({@link #STEADY_WARN_FRAMES}).</p>
     *
     * <p><b>The reference</b> is the block at the {@link #STEADY_REFERENCE_PERCENT}th percentile of
     * the block levels (nearest rank: the quietest block that at least 80 % of the blocks do not
     * exceed; always a real block's level). A fade is always quieter than the sound it leads to, so
     * the upper part of the levels is the plateau however long the fades are. The median is not: a
     * clip that fades in for 13 s, holds for 27 s and dies away over 25 s (measured) is mostly fade,
     * its median lies on the slope, and the plateau is then several dB away from it. Up to a fifth
     * of the blocks may be louder than the plateau (bursts) without moving the reference.</p>
     *
     * <p>Level is measured over all channels together, in whole blocks from the clip's start; frames
     * after the last whole block are never part of the region. Of two runs of the same length the
     * earlier one wins.</p>
     *
     * @param blockFrames frames per block (e.g. {@link #STEADY_BLOCK_FRAMES})
     * @param toleranceDb the allowed distance from the reference, in dB (its sign is ignored)
     * @return {@code {startFrame, endFrame}} (end exclusive), both multiples of {@code blockFrames};
     *         {@code {0, 0}} when there is nothing to be steady at: a clip shorter than one block, a
     *         block length of 0 or less, or a reference block that is silent (more than four fifths
     *         of the clip is)
     */
    public static int[] steadyRegion(float[][] clip, int blockFrames, float toleranceDb) {
        int blocks = blockFrames <= 0 ? 0 : frames(clip) / blockFrames;
        if (blocks == 0) {
            return new int[] {0, 0};
        }
        double[] meanSquare = blockMeanSquares(clip, blocks * blockFrames, blockFrames);
        double[] sorted = meanSquare.clone();
        Arrays.sort(sorted);
        // Nearest rank: ceil(percent/100 * blocks) blocks are at or under the reference.
        double reference = sorted[(blocks * STEADY_REFERENCE_PERCENT + 99) / 100 - 1];
        if (!(reference >= SILENCE_FLOOR * SILENCE_FLOOR)) {
            return new int[] {0, 0};
        }
        double ratio = Math.pow(10.0, Math.abs(toleranceDb) / 10.0); // mean squares: power, not amplitude
        double low = reference / ratio;
        double high = reference * ratio;
        int bestStart = 0;
        int bestBlocks = 0;
        int runStart = 0;
        for (int b = 0; b <= blocks; b++) {
            if (b < blocks && meanSquare[b] >= low && meanSquare[b] <= high) {
                continue;
            }
            if (b - runStart > bestBlocks) { // strictly longer: a tie keeps the earlier run
                bestStart = runStart;
                bestBlocks = b - runStart;
            }
            runStart = b + 1;
        }
        return new int[] {bestStart * blockFrames, (bestStart + bestBlocks) * blockFrames};
    }

    /**
     * Frames {@code [start, end)} of every channel, as a new clip.
     *
     * @param start first frame kept; clamped to the clip
     * @param end   frame after the last one kept; clamped to the clip, and an {@code end} at or
     *              before {@code start} gives an empty clip
     */
    public static float[][] crop(float[][] clip, int start, int end) {
        int n = frames(clip);
        int from = Math.max(0, Math.min(start, n));
        int to = Math.max(from, Math.min(end, n));
        float[][] out = new float[clip.length][to - from];
        for (int c = 0; c < clip.length; c++) {
            for (int i = from; i < to; i++) {
                out[c][i - from] = finite(clip[c][i]);
            }
        }
        return out;
    }

    /**
     * Turns a clip into one that loops without a seam when played end to start.
     *
     * <p>The clip's last {@code crossfadeFrames} are folded into its first ones with an
     * equal-power crossfade: {@code out[i] = head[i]·sin(π/2·i/X) + tail[i]·cos(π/2·i/X)} for
     * {@code i < X}, {@code tail[i] = clip[n−X+i]}; the rest of the clip up to {@code n−X} follows
     * unchanged. So the result starts on the sample that originally FOLLOWED its last one, and the
     * wrap is as smooth as the source was at that point.</p>
     *
     * @param crossfadeFrames the fade length {@code X}; clamped to {@code [0, n/2]} so head and
     *                        tail never overlap
     * @return a clip of length {@code n − X} ({@code X} after clamping)
     */
    public static float[][] makeLoop(float[][] clip, int crossfadeFrames) {
        int n = frames(clip);
        int x = Math.max(0, Math.min(crossfadeFrames, n / 2));
        int len = n - x;
        float[][] out = new float[clip.length][len];
        for (int i = 0; i < x; i++) {
            double angle = (Math.PI / 2) * i / x;
            double headGain = Math.sin(angle);
            double tailGain = Math.cos(angle);
            for (int c = 0; c < clip.length; c++) {
                out[c][i] = (float) (finite(clip[c][i]) * headGain
                        + finite(clip[c][n - x + i]) * tailGain);
            }
        }
        for (int c = 0; c < clip.length; c++) {
            for (int i = x; i < len; i++) {
                out[c][i] = finite(clip[c][i]);
            }
        }
        return out;
    }

    /**
     * Cuts the silence after a sound and fades the end out.
     *
     * <p>Silence is judged on level over time, not on single samples: the clip is cut into
     * consecutive 50 ms blocks (2205 frames; a shorter last block is measured on its own) and a
     * block sounds when its RMS over all channels is at or above the threshold.
     * So a steady noise floor under the threshold is cut even though its single samples spike well
     * over it. The clip is kept up to the END of its last sounding block, plus
     * {@code fadeOutFrames} more (fewer if the clip ends first); the last {@code fadeOutFrames} of
     * the result ramp linearly to zero. A clip that ends mid-sound keeps its length and just gets
     * the fade, so it never ends on a click.</p>
     *
     * <p>The threshold is relative to the clip's own peak because this runs BEFORE normalization,
     * and a raw generation can be very quiet: an absolute dBFS gate would eat the decay of a quiet
     * clip, or all of it. The loudest block always sounds, whatever the threshold, so only a
     * silent clip comes back empty.</p>
     *
     * @param thresholdDb   dB below the clip's peak under which a block's RMS counts as silence
     *                      (e.g. {@link #SILENCE_DB}); values above 0 are read as 0
     * @param fadeOutFrames length of the fade-out; 0 or less for none
     * @return the trimmed clip; EMPTY (zero frames) when the whole clip is silent
     */
    public static float[][] trimTrailingSilence(float[][] clip, float thresholdDb, int fadeOutFrames) {
        int n = frames(clip);
        double peak = peak(clip, n);
        if (!(peak >= SILENCE_FLOOR)) {
            return new float[clip.length][0];
        }
        double[] meanSquare = blockMeanSquares(clip, n, TRIM_BLOCK_FRAMES);
        double loudest = 0;
        for (double ms : meanSquare) {
            loudest = Math.max(loudest, ms);
        }
        double threshold = peak * Math.min(1.0, dbToAmplitude(thresholdDb));
        double gate = Math.min(threshold * threshold, loudest);
        int end = 0;
        for (int b = meanSquare.length - 1; b >= 0 && end == 0; b--) {
            if (meanSquare[b] >= gate) {
                end = Math.min(n, (b + 1) * TRIM_BLOCK_FRAMES);
            }
        }
        if (end == 0) {
            return new float[clip.length][0];
        }
        int fade = Math.max(0, fadeOutFrames);
        int keep = (int) Math.min((long) n, (long) end + fade);
        int fadeLen = Math.min(fade, keep);
        int fadeStart = keep - fadeLen;
        float[][] out = new float[clip.length][keep];
        for (int c = 0; c < clip.length; c++) {
            for (int i = 0; i < keep; i++) {
                float v = finite(clip[c][i]);
                out[c][i] = i < fadeStart ? v : v * (keep - 1 - i) / fadeLen;
            }
        }
        return out;
    }

    /**
     * Scales a clip so its RMS over the WHOLE clip is {@code targetDbfs} — the measure for beds,
     * which sound all the time. If that would lift the peak over {@code peakCeilingDbfs}, the gain
     * stops at the ceiling and the clip ends up quieter than the target.
     *
     * @return the scaled clip; a silent clip is returned unchanged (as a copy)
     */
    public static float[][] normalizeRms(float[][] clip, float targetDbfs, float peakCeilingDbfs) {
        int n = frames(clip);
        double level = n == 0 ? 0 : Math.sqrt(energy(clip, 0, n) / ((double) n * clip.length));
        return scaled(clip, n, gainFor(level, peak(clip, n), targetDbfs, peakCeilingDbfs));
    }

    /**
     * Scales a clip so the RMS of its ACTIVE part is {@code targetDbfs} — the measure for
     * one-shots, where the silence around the sound must not count. The clip is cut into
     * consecutive frames of {@code frameSize}; a frame is active when its RMS is at least 10 % of
     * the loudest frame's. The same peak ceiling as {@link #normalizeRms} applies.
     *
     * @param frameSize frames per measuring block (a shorter last block is measured on its own);
     *                  0 or less, or more than the clip, measures the whole clip as one block
     * @return the scaled clip; a silent clip is returned unchanged (as a copy)
     */
    public static float[][] normalizeActiveRms(float[][] clip, float targetDbfs, float peakCeilingDbfs,
                                               int frameSize) {
        int n = frames(clip);
        if (n == 0) {
            return scaled(clip, 0, 1.0);
        }
        int size = (frameSize <= 0 || frameSize > n) ? n : frameSize;
        double[] meanSquare = blockMeanSquares(clip, n, size);
        double loudest = 0;
        for (double ms : meanSquare) {
            loudest = Math.max(loudest, ms);
        }
        double gate = loudest * ACTIVE_FRAME_RATIO * ACTIVE_FRAME_RATIO;
        double activeSum = 0;
        long activeFrames = 0;
        for (int b = 0; b < meanSquare.length; b++) {
            if (meanSquare[b] >= gate) {
                int length = Math.min(n, (b + 1) * size) - b * size;
                activeSum += meanSquare[b] * length;
                activeFrames += length;
            }
        }
        double level = Math.sqrt(activeSum / activeFrames);
        return scaled(clip, n, gainFor(level, peak(clip, n), targetDbfs, peakCeilingDbfs));
    }

    // ---- helpers -----------------------------------------------------------

    /** The gain that brings {@code level} to the target without the peak passing the ceiling. */
    private static double gainFor(double level, double peak, float targetDbfs, float peakCeilingDbfs) {
        if (!(level >= SILENCE_FLOOR)) {
            return 1.0; // silent (or nothing to measure): nothing to bring up
        }
        double gain = dbToAmplitude(targetDbfs) / level;
        double ceiling = dbToAmplitude(peakCeilingDbfs);
        if (peak * gain > ceiling) {
            gain = ceiling / peak; // peak >= level > 0
        }
        return Double.isFinite(gain) ? gain : 1.0;
    }

    private static float[][] scaled(float[][] clip, int n, double gain) {
        float[][] out = new float[clip.length][n];
        for (int c = 0; c < clip.length; c++) {
            for (int i = 0; i < n; i++) {
                out[c][i] = (float) (finite(clip[c][i]) * gain);
            }
        }
        return out;
    }

    /** Frame count: the shortest channel, so a ragged clip can never be read past an end. */
    private static int frames(float[][] clip) {
        if (clip.length == 0) {
            return 0;
        }
        int n = Integer.MAX_VALUE;
        for (float[] channel : clip) {
            n = Math.min(n, channel.length);
        }
        return n;
    }

    /**
     * Mean square (RMS squared) of each consecutive {@code size}-frame block, all channels pooled.
     * The last block may be shorter and is averaged over its own length. Needs {@code n > 0},
     * {@code size > 0} and at least one channel.
     */
    private static double[] blockMeanSquares(float[][] clip, int n, int size) {
        double[] out = new double[(n + size - 1) / size];
        for (int b = 0; b < out.length; b++) {
            int from = b * size;
            int to = Math.min(n, from + size);
            out[b] = energy(clip, from, to) / ((double) (to - from) * clip.length);
        }
        return out;
    }

    /** Sum of squares over all channels of frames {@code [from, to)}. */
    private static double energy(float[][] clip, int from, int to) {
        double sum = 0;
        for (float[] channel : clip) {
            for (int i = from; i < to; i++) {
                double v = finite(channel[i]);
                sum += v * v;
            }
        }
        return sum;
    }

    private static double peak(float[][] clip, int n) {
        double peak = 0;
        for (float[] channel : clip) {
            for (int i = 0; i < n; i++) {
                peak = Math.max(peak, Math.abs(finite(channel[i])));
            }
        }
        return peak;
    }

    private static float finite(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static double dbToAmplitude(float db) {
        return Math.pow(10.0, db / 20.0);
    }
}
