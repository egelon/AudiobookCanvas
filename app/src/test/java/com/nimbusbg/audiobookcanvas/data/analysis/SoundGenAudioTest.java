package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

/**
 * Pure-math tests for {@link SoundGenAudio}: the loop crossfade, the trailing-silence trim and the
 * two loudness normalizers. All signals are synthetic and seeded, so every run is identical.
 */
public class SoundGenAudioTest {

    private static final int SR = 44100;
    private static final int MS100 = SR / 10;
    /** The trim measures silence in 50 ms blocks; its cut lands on a block edge. */
    private static final int BLOCK = 2205;

    // ---- signal helpers ----------------------------------------------------

    /** Stereo seeded Gaussian noise (independent channels) with the given standard deviation. */
    private static float[][] noise(int frames, double sigma, long seed) {
        Random r = new Random(seed);
        float[][] out = new float[2][frames];
        for (int i = 0; i < frames; i++) {
            out[0][i] = (float) (r.nextGaussian() * sigma);
            out[1][i] = (float) (r.nextGaussian() * sigma);
        }
        return out;
    }

    /** Stereo 440 Hz sine of {@code toneFrames} frames at {@code amp}, then zeros up to {@code totalFrames}. */
    private static float[][] toneThenSilence(int toneFrames, int totalFrames, double amp) {
        float[][] out = new float[2][totalFrames];
        for (int i = 0; i < toneFrames; i++) {
            float v = (float) (amp * Math.sin(2 * Math.PI * 440.0 * i / SR));
            out[0][i] = v;
            out[1][i] = v;
        }
        return out;
    }

    private static float[][] zeros(int frames) {
        return new float[2][frames];
    }

    private static float[][] deepCopy(float[][] clip) {
        float[][] out = new float[clip.length][];
        for (int c = 0; c < clip.length; c++) {
            out[c] = clip[c].clone();
        }
        return out;
    }

    /** RMS in dBFS pooled over both channels of frames {@code [from, to)}. */
    private static double rmsDb(float[][] clip, int from, int to) {
        double sum = 0;
        for (float[] ch : clip) {
            for (int i = from; i < to; i++) {
                sum += (double) ch[i] * ch[i];
            }
        }
        return 20 * Math.log10(Math.sqrt(sum / ((double) (to - from) * clip.length)));
    }

    private static double rmsDb(float[][] clip) {
        return rmsDb(clip, 0, clip[0].length);
    }

    private static double peak(float[][] clip) {
        double p = 0;
        for (float[] ch : clip) {
            for (float v : ch) {
                p = Math.max(p, Math.abs(v));
            }
        }
        return p;
    }

    private static void assertAllFinite(float[][] clip) {
        for (float[] ch : clip) {
            for (float v : ch) {
                assertTrue("non-finite sample " + v, !Float.isNaN(v) && !Float.isInfinite(v));
            }
        }
    }

    private static void assertAllZero(float[][] clip) {
        for (float[] ch : clip) {
            for (float v : ch) {
                assertEquals(0f, v, 0f);
            }
        }
    }

    private static double ceilingAmp() {
        return Math.pow(10, SoundGenAudio.PEAK_CEILING_DBFS / 20.0);
    }

    // ---- constants -----------------------------------------------------------

    @Test
    public void constantsMatchTheMeasuredTargets() {
        assertEquals(-21f, SoundGenAudio.BED_TARGET_DBFS, 0f);
        assertEquals(-13f, SoundGenAudio.ONESHOT_TARGET_DBFS, 0f);
        assertEquals(-1f, SoundGenAudio.PEAK_CEILING_DBFS, 0f);
        assertEquals(88200, SoundGenAudio.LOOP_CROSSFADE_FRAMES);
        assertEquals(2205, SoundGenAudio.ONESHOT_FADE_FRAMES);
        assertEquals(-50f, SoundGenAudio.SILENCE_DB, 0f);
    }

    // ---- makeLoop ------------------------------------------------------------

    /** 10 s of noise whose level drops 6 dB halfway: the raw wrap point is an audible step. */
    private static float[][] steppedNoise() {
        int n = 10 * SR;
        float[][] clip = noise(n, 0.2, 42L);
        for (float[] ch : clip) {
            for (int i = n / 2; i < n; i++) {
                ch[i] *= 0.5f;
            }
        }
        return clip;
    }

    @Test
    public void loopSeamIsContinuous() {
        float[][] clip = steppedNoise();
        int n = clip[0].length;

        // Control: looping the raw clip jumps ~6 dB at the wrap.
        double rawStep = Math.abs(rmsDb(clip, n - MS100, n) - rmsDb(clip, 0, MS100));
        assertTrue("fixture should have a ~6 dB seam, was " + rawStep, rawStep > 4.5);

        float[][] loop = SoundGenAudio.makeLoop(clip, SoundGenAudio.LOOP_CROSSFADE_FRAMES);
        int len = loop[0].length;
        double seam = Math.abs(rmsDb(loop, len - MS100, len) - rmsDb(loop, 0, MS100));
        assertTrue("seam differs by " + seam + " dB", seam < 1.5);
    }

    @Test
    public void loopLengthAndSampleExactWrap() {
        float[][] clip = steppedNoise();
        int n = clip[0].length;
        int x = SoundGenAudio.LOOP_CROSSFADE_FRAMES;

        float[][] loop = SoundGenAudio.makeLoop(clip, x);

        assertEquals(2, loop.length);
        for (int c = 0; c < 2; c++) {
            int len = loop[c].length;
            assertEquals(n - x, len);
            // The wrap len-1 -> 0 replays two samples that were neighbours in the source.
            assertEquals(clip[c][n - x], loop[c][0], 0f);
            assertEquals(clip[c][n - x - 1], loop[c][len - 1], 0f);
            // Past the crossfade the body is the clip untouched.
            for (int i = x; i < len; i += 997) {
                assertEquals(clip[c][i], loop[c][i], 0f);
            }
        }
    }

    @Test
    public void loopCrossfadeIsEqualPower() {
        // For stationary noise an equal-power fade holds the level through the fade; a linear one
        // would dip 3 dB in the middle.
        int n = 6 * SR;
        int x = 2 * SR;
        float[][] clip = noise(n, 0.1, 7L);

        float[][] loop = SoundGenAudio.makeLoop(clip, x);

        assertEquals(n - x, loop[0].length);
        double body = rmsDb(loop, x, n - x);
        double middleOfFade = rmsDb(loop, x / 2 - MS100, x / 2 + MS100);
        assertEquals(body, middleOfFade, 0.5);
    }

    @Test
    public void loopHandlesDegenerateCrossfades() {
        float[][] clip = noise(1000, 0.1, 3L);

        float[][] none = SoundGenAudio.makeLoop(clip, 0);
        assertEquals(1000, none[0].length);
        assertArrayEquals(clip[0], none[0], 0f);
        assertNotSame(clip[0], none[0]);
        assertEquals(1000, SoundGenAudio.makeLoop(clip, -5)[0].length);

        // A crossfade longer than half the clip is clamped to half: head and tail never overlap.
        float[][] huge = SoundGenAudio.makeLoop(clip, 5000);
        assertEquals(500, huge[0].length);
        assertEquals(clip[0][500], huge[0][0], 0f);
        assertAllFinite(huge);

        assertEquals(0, SoundGenAudio.makeLoop(zeros(0), 88200)[0].length);
        assertEquals(1, SoundGenAudio.makeLoop(zeros(1), 88200)[0].length);
    }

    // ---- trimTrailingSilence -------------------------------------------------

    @Test
    public void trimRemovesTrailingSilence() {
        float[][] clip = toneThenSilence(SR, 4 * SR, 0.5);
        int fade = SoundGenAudio.ONESHOT_FADE_FRAMES;

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, fade);

        assertEquals(2, out.length);
        assertEquals(SR + fade, out[0].length, BLOCK);
        assertEquals(out[0].length, out[1].length);
        // Everything before the fade is the source untouched; the clip ends at exactly zero.
        for (int i = 0; i < out[0].length - fade; i++) {
            assertEquals(clip[0][i], out[0][i], 0f);
        }
        assertEquals(0f, out[0][out[0].length - 1], 0f);
    }

    @Test
    public void trimFadesAClipThatEndsMidSound() {
        // No trailing silence: nothing to cut, but the hard end must not click.
        float[][] clip = noise(SR, 0.2, 11L);
        int fade = SoundGenAudio.ONESHOT_FADE_FRAMES;

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, fade);

        assertEquals(SR, out[0].length);
        assertEquals(0f, out[0][SR - 1], 0f);
        assertEquals(0f, out[1][SR - 1], 0f);
        assertEquals(clip[0][SR - fade - 1], out[0][SR - fade - 1], 0f);
        // Linear ramp: halfway through the fade the gain is about one half.
        int mid = SR - fade / 2;
        assertEquals(clip[0][mid] * 0.5, out[0][mid], Math.abs(clip[0][mid]) * 0.01 + 1e-6);
    }

    @Test
    public void trimThresholdIsRelativeToTheClipPeak() {
        // A raw generation can be very quiet (-60 dBFS peak here, below an absolute -50 dBFS gate);
        // its sound must survive the trim, which runs BEFORE normalization.
        float[][] clip = toneThenSilence(SR, 4 * SR, 0.001);
        int fade = SoundGenAudio.ONESHOT_FADE_FRAMES;

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, fade);

        assertEquals(SR + fade, out[0].length, BLOCK);
    }

    /** 1 s tone (peak 0.5), then 3 s of stereo Gaussian noise at {@code floorDb} RMS re that peak. */
    private static float[][] toneThenNoiseFloor(double floorDb, long seed) {
        float[][] clip = toneThenSilence(SR, 4 * SR, 0.5);
        float[][] floor = noise(4 * SR, 0.5 * Math.pow(10, floorDb / 20.0), seed);
        for (int c = 0; c < 2; c++) {
            System.arraycopy(floor[c], SR, clip[c], SR, 3 * SR);
        }
        return clip;
    }

    @Test
    public void trimCutsASteadyNoiseFloorJustUnderTheThreshold() {
        // The floor's RMS is 6 dB under the -50 dB gate, but single samples of Gaussian noise
        // spike ~14 dB over their RMS, i.e. well over the gate. Silence is a matter of level over
        // time, not of one sample: the floor must still be cut.
        float[][] clip = toneThenNoiseFloor(-56, 21L);
        double gate = 0.5 * Math.pow(10, SoundGenAudio.SILENCE_DB / 20.0);
        double floorPeak = 0;
        for (int i = SR; i < 4 * SR; i++) {
            floorPeak = Math.max(floorPeak, Math.max(Math.abs(clip[0][i]), Math.abs(clip[1][i])));
        }
        assertTrue("fixture: floor samples should cross the gate, peak " + floorPeak, floorPeak > gate);
        int fade = SoundGenAudio.ONESHOT_FADE_FRAMES;

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, fade);

        assertEquals(SR + fade, out[0].length, BLOCK);
        assertEquals(0f, out[0][out[0].length - 1], 0f);
    }

    @Test
    public void trimKeepsATailJustOverTheThreshold() {
        // The other side of the gate: a tail whose RMS is 6 dB over it is sound, not silence.
        float[][] clip = toneThenNoiseFloor(-44, 22L);

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB,
                SoundGenAudio.ONESHOT_FADE_FRAMES);

        assertEquals(4 * SR, out[0].length);
    }

    @Test
    public void trimCutLandsOnTheEndOfTheLastSoundingBlock() {
        // The tone stops 1335 frames into block 13: that block still sounds, so the cut is its end.
        int tone = 30000;
        float[][] clip = toneThenSilence(tone, 4 * SR, 0.5);
        int fade = SoundGenAudio.ONESHOT_FADE_FRAMES;

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, fade);

        assertEquals(14 * BLOCK + fade, out[0].length);
        assertEquals(tone + fade, out[0].length, BLOCK);
        for (int i = 0; i < tone; i++) {
            assertEquals(clip[0][i], out[0][i], 0f);
        }
    }

    @Test
    public void trimKeepsALoneClickWhateverTheThreshold() {
        // One click in 50 ms has a block RMS 36 dB under its own peak. A gate stricter than that
        // must still keep the loudest block: a clip that is not silent never comes back empty.
        float[][] clip = zeros(SR);
        clip[0][5000] = 0.5f; // block 2

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, -6f, 0);

        assertEquals(3 * BLOCK, out[0].length);
        assertEquals(0.5f, out[0][5000], 0f);
    }

    @Test
    public void trimCutsATailBelowTheThreshold() {
        // 1 s tone, then 3 s of hiss 70 dB below it: the hiss counts as silence.
        float[][] clip = toneThenSilence(SR, 4 * SR, 0.5);
        float[][] hiss = noise(4 * SR, 0.5 * Math.pow(10, -70 / 20.0) / 4, 5L);
        for (int c = 0; c < 2; c++) {
            for (int i = SR; i < 4 * SR; i++) {
                clip[c][i] = hiss[c][i];
            }
        }
        int fade = SoundGenAudio.ONESHOT_FADE_FRAMES;

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, fade);

        assertEquals(SR + fade, out[0].length, BLOCK);
    }

    @Test
    public void trimWithoutFadeEndsOnTheLastSoundingBlockOfAnyChannel() {
        float[][] clip = zeros(SR);
        clip[0][100] = 0.5f;          // left sounds in block 0
        clip[1][BLOCK + 19] = -0.5f;  // right sounds in block 1: the later channel decides

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, 0);

        assertEquals(2 * BLOCK, out[0].length);
        assertEquals(2 * BLOCK, out[1].length);
        assertEquals(0.5f, out[0][100], 0f);
        assertEquals(-0.5f, out[1][BLOCK + 19], 0f);
    }

    @Test
    public void trimMeasuresAShortLastBlockOnItsOwn() {
        // 1.5 blocks, sound only in the half block at the end: nothing to cut.
        int n = BLOCK + BLOCK / 2;
        float[][] clip = zeros(n);
        clip[0][n - 10] = 0.5f;

        float[][] out = SoundGenAudio.trimTrailingSilence(clip, SoundGenAudio.SILENCE_DB, 0);

        assertEquals(n, out[0].length);
        // A clip shorter than one block is one block.
        float[][] tiny = zeros(100);
        tiny[1][3] = 0.5f;
        assertEquals(100, SoundGenAudio.trimTrailingSilence(tiny, SoundGenAudio.SILENCE_DB, 0)[0].length);
    }

    @Test
    public void trimOfSilenceIsEmpty() {
        float[][] out = SoundGenAudio.trimTrailingSilence(zeros(SR), SoundGenAudio.SILENCE_DB,
                SoundGenAudio.ONESHOT_FADE_FRAMES);
        assertEquals(2, out.length);
        assertEquals(0, out[0].length);
        assertEquals(0, out[1].length);
        assertEquals(0, SoundGenAudio.trimTrailingSilence(zeros(0), SoundGenAudio.SILENCE_DB, 2205)[0].length);
    }

    // ---- normalizeRms --------------------------------------------------------

    @Test
    public void normalizeRmsHitsTarget() {
        float[][] quiet = noise(2 * SR, 0.004, 1L);
        float[][] hot = noise(2 * SR, 0.3, 2L);

        float[][] up = SoundGenAudio.normalizeRms(quiet, SoundGenAudio.BED_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS);
        float[][] down = SoundGenAudio.normalizeRms(hot, SoundGenAudio.BED_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS);

        assertEquals(-21.0, rmsDb(up), 0.2);
        assertEquals(-21.0, rmsDb(down), 0.2);
    }

    @Test
    public void normalizeUsesOneGainForBothChannels() {
        // Left 12 dB louder than right: the stereo image must survive.
        float[][] clip = noise(SR, 0.1, 9L);
        for (int i = 0; i < SR; i++) {
            clip[1][i] *= 0.25f;
        }
        double before = rmsDb(new float[][]{clip[0]}) - rmsDb(new float[][]{clip[1]});

        float[][] out = SoundGenAudio.normalizeRms(clip, SoundGenAudio.BED_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS);

        double after = rmsDb(new float[][]{out[0]}) - rmsDb(new float[][]{out[1]});
        assertEquals(before, after, 0.01);
        assertEquals(-21.0, rmsDb(out), 0.2);
    }

    @Test
    public void peakCeilingRespected() {
        // Sparse clicks: tiny RMS, so reaching the target would push the peaks far past full scale.
        float[][] clip = zeros(SR);
        for (int i = 0; i < SR; i += 4410) {
            clip[0][i] = 0.5f;
            clip[1][i] = -0.4f;
        }

        float[][] out = SoundGenAudio.normalizeRms(clip, SoundGenAudio.BED_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS);

        assertTrue("peak " + peak(out), peak(out) <= ceilingAmp() + 1e-6);
        // The ceiling is the binding limit: the peak sits on it and the RMS stays under target.
        assertEquals(ceilingAmp(), peak(out), 1e-4);
        assertTrue("rms " + rmsDb(out), rmsDb(out) < -21.0 - 3.0);
    }

    @Test
    public void peakCeilingRespectedForActiveRms() {
        float[][] clip = zeros(SR);
        for (int i = 0; i < SR; i += 4410) {
            clip[0][i] = 0.5f;
        }

        float[][] out = SoundGenAudio.normalizeActiveRms(clip, SoundGenAudio.ONESHOT_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS, 2205);

        assertTrue("peak " + peak(out), peak(out) <= ceilingAmp() + 1e-6);
        assertEquals(ceilingAmp(), peak(out), 1e-4);
    }

    @Test
    public void silentClipStaysSilent() {
        float[][] silent = zeros(SR);

        float[][] bed = SoundGenAudio.normalizeRms(silent, SoundGenAudio.BED_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS);
        float[][] shot = SoundGenAudio.normalizeActiveRms(silent, SoundGenAudio.ONESHOT_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS, 2205);

        assertEquals(SR, bed[0].length);
        assertEquals(SR, shot[0].length);
        assertAllZero(bed);
        assertAllZero(shot);
    }

    @Test
    public void emptyClipStaysEmpty() {
        // What trimTrailingSilence hands on for an all-silent one-shot.
        assertEquals(0, SoundGenAudio.normalizeRms(zeros(0), -21f, -1f)[0].length);
        assertEquals(0, SoundGenAudio.normalizeActiveRms(zeros(0), -13f, -1f, 2205)[0].length);
    }

    @Test
    public void numericalDustIsNotAmplifiedIntoNoise() {
        // Far below anything audible or representable in the 16-bit output: treated as silence.
        float[][] dust = noise(SR, 1e-9, 4L);

        float[][] out = SoundGenAudio.normalizeRms(dust, SoundGenAudio.BED_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS);

        assertTrue("peak " + peak(out), peak(out) < 1e-6);
        assertAllFinite(out);
    }

    @Test
    public void nonFiniteSamplesNeverReachTheOutput() {
        float[][] clip = noise(SR, 0.05, 6L);
        clip[0][100] = Float.NaN;
        clip[1][200] = Float.POSITIVE_INFINITY;
        clip[0][SR - 10] = Float.NEGATIVE_INFINITY;

        assertAllFinite(SoundGenAudio.normalizeRms(clip, -21f, -1f));
        assertAllFinite(SoundGenAudio.normalizeActiveRms(clip, -13f, -1f, 2205));
        assertAllFinite(SoundGenAudio.makeLoop(clip, 4410));
        assertAllFinite(SoundGenAudio.trimTrailingSilence(clip, -50f, 2205));
        // The rest of the clip is still normalized as usual.
        assertEquals(-21.0, rmsDb(SoundGenAudio.normalizeRms(clip, -21f, -1f)), 0.2);
    }

    // ---- normalizeActiveRms --------------------------------------------------

    @Test
    public void activeRmsIgnoresTheSilenceAroundTheSound() {
        // 0.5 s tone in a 4 s clip: whole-clip RMS is 9 dB under the tone's own level.
        int burst = SR / 2;
        float[][] clip = toneThenSilence(burst, 4 * SR, 0.05);

        float[][] out = SoundGenAudio.normalizeActiveRms(clip, SoundGenAudio.ONESHOT_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS, 2205);

        assertEquals(-13.0, rmsDb(out, 0, burst), 0.2);
        assertEquals(-13.0 - 9.03, rmsDb(out), 0.3);

        // The whole-clip normalizer would instead push the tone itself 9 dB hotter.
        float[][] whole = SoundGenAudio.normalizeRms(clip, SoundGenAudio.ONESHOT_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS);
        assertEquals(-13.0 + 9.03, rmsDb(whole, 0, burst), 0.3);
    }

    @Test
    public void activeRmsCountsFramesFromTenPercentOfTheLoudest() {
        // Three equal-length sections at 1.0x, 0.2x and 0.05x amplitude. With the 10 % gate the
        // first two are active and the third is not.
        int section = 22050;
        float[][] clip = zeros(3 * section);
        double[] amps = {0.1, 0.02, 0.005};
        for (int s = 0; s < 3; s++) {
            for (int i = 0; i < section; i++) {
                float v = (float) (amps[s] * Math.sin(2 * Math.PI * 441.0 * i / SR));
                clip[0][s * section + i] = v;
                clip[1][s * section + i] = v;
            }
        }

        float[][] out = SoundGenAudio.normalizeActiveRms(clip, SoundGenAudio.ONESHOT_TARGET_DBFS,
                SoundGenAudio.PEAK_CEILING_DBFS, 2205);

        assertEquals(-13.0, rmsDb(out, 0, 2 * section), 0.2);
    }

    @Test
    public void activeRmsHandlesOddFrameSizes() {
        float[][] clip = toneThenSilence(SR / 2, SR + 123, 0.05); // trailing partial frame

        float[][] partial = SoundGenAudio.normalizeActiveRms(clip, -13f, -1f, 2205);
        assertEquals(SR + 123, partial[0].length);
        assertEquals(-13.0, rmsDb(partial, 0, SR / 2), 0.2);

        // A frame size of zero, negative, or longer than the clip means "one frame": whole-clip RMS.
        double whole = rmsDb(SoundGenAudio.normalizeRms(clip, -13f, -1f));
        assertEquals(whole, rmsDb(SoundGenAudio.normalizeActiveRms(clip, -13f, -1f, 0)), 0.01);
        assertEquals(whole, rmsDb(SoundGenAudio.normalizeActiveRms(clip, -13f, -1f, -7)), 0.01);
        assertEquals(whole, rmsDb(SoundGenAudio.normalizeActiveRms(clip, -13f, -1f, 10 * SR)), 0.01);
    }

    // ---- steadyRegion ---------------------------------------------------------

    /** Scales frames {@code [from, to)} of every channel by {@code db}. */
    private static void gainDb(float[][] clip, int from, int to, double db) {
        rampDb(clip, from, to, db, db);
    }

    /** Scales frames {@code [from, to)} by a gain that moves in a straight line IN dB. */
    private static void rampDb(float[][] clip, int from, int to, double fromDb, double toDb) {
        for (int i = from; i < to; i++) {
            double db = fromDb + (toDb - fromDb) * (i - from) / (to - from);
            float gain = (float) Math.pow(10, db / 20);
            for (float[] ch : clip) {
                ch[i] *= gain;
            }
        }
    }

    private static int[] steady(float[][] clip) {
        return SoundGenAudio.steadyRegion(clip, SoundGenAudio.STEADY_BLOCK_FRAMES,
                SoundGenAudio.STEADY_TOLERANCE_DB);
    }

    @Test
    public void steadyConstantsAreTheOwnersDecision() {
        assertEquals(44100, SoundGenAudio.STEADY_BLOCK_FRAMES);
        assertEquals(3f, SoundGenAudio.STEADY_TOLERANCE_DB, 0f);
        assertEquals(80, SoundGenAudio.STEADY_REFERENCE_PERCENT);
        assertEquals(12 * 44100, SoundGenAudio.STEADY_MIN_FRAMES);
        assertEquals(20 * 44100, SoundGenAudio.STEADY_WARN_FRAMES);
    }

    /**
     * The shape the model gives about half its beds: 60 s at -20 dBFS that fades in from -40 over
     * its first 2 s and decays to -50 over its last 9 s (both straight lines in dB).
     *
     * <p>Block levels by hand, relative to the body. A 1 s block that ramps over 10 dB up to the
     * body level sits 4.1 dB under it, so both fade-in blocks (-14.1 and -4.1 dB) are out. The decay
     * falls 3.33 dB a second, so its first block averages -1.6 dB, which is still steady, and its
     * second one -4.9 dB, which is not. So the region is 2 s .. 52 s: one block of the decay is kept,
     * by the +-3 dB rule itself.</p>
     */
    @Test
    public void steadyRegionSkipsFadeInAndDecay() {
        float[][] clip = noise(60 * SR, 0.1, 11);
        rampDb(clip, 0, 2 * SR, -20, 0);
        rampDb(clip, 51 * SR, 60 * SR, 0, -30);

        int[] region = steady(clip);

        assertArrayEquals(new int[] {2 * SR, 52 * SR}, region);
        // What the region is for, measured without the helper: every second of it is within 3 dB of
        // the body, and the seconds just outside it are not.
        double body = rmsDb(clip, 20 * SR, 30 * SR);
        for (int s = region[0] / SR; s < region[1] / SR; s++) {
            assertEquals("second " + s, body, rmsDb(clip, s * SR, (s + 1) * SR), 3.0);
        }
        assertTrue(rmsDb(clip, SR, 2 * SR) < body - 3);
        assertTrue(rmsDb(clip, 52 * SR, 53 * SR) < body - 3);
    }

    @Test
    public void steadyRegionWholeClipWhenLevel() {
        assertArrayEquals(new int[] {0, 30 * SR}, steady(noise(30 * SR, 0.1, 12)));
    }

    /** Level is measured over whole blocks: the 0.38 s left over at the end of a clip is not kept. */
    @Test
    public void steadyRegionCountsWholeBlocksOnly() {
        assertArrayEquals(new int[] {0, 30 * SR}, steady(noise(30 * SR + 16758, 0.1, 13)));
    }

    @Test
    public void steadyRegionPicksLongestRun() {
        float[][] clip = noise(33 * SR, 0.1, 14);   // level 10 s, 6 dB down for 3 s, level 20 s
        gainDb(clip, 10 * SR, 13 * SR, -6);

        assertArrayEquals(new int[] {13 * SR, 33 * SR}, steady(clip));
    }

    @Test
    public void steadyRegionTieGoesToTheEarliestRun() {
        float[][] clip = noise(23 * SR, 0.1, 15);   // level 10 s, 6 dB down for 3 s, level 10 s
        gainDb(clip, 10 * SR, 13 * SR, -6);

        assertArrayEquals(new int[] {0, 10 * SR}, steady(clip));
    }

    /** "Within +-3 dB" cuts both ways: a burst is no more part of a steady bed than a dip. */
    @Test
    public void steadyRegionEndsAtALouderBlockToo() {
        float[][] clip = noise(27 * SR, 0.05, 16);   // level 10 s, 6 dB up for 2 s, level 15 s
        gainDb(clip, 10 * SR, 12 * SR, 6);

        assertArrayEquals(new int[] {12 * SR, 27 * SR}, steady(clip));
    }

    /** The tolerance is the caller's: the same 6 dB dip is steady under a 7 dB tolerance. */
    @Test
    public void steadyRegionUsesTheGivenToleranceAndBlock() {
        float[][] clip = noise(33 * SR, 0.1, 17);
        gainDb(clip, 10 * SR, 13 * SR, -6);

        assertArrayEquals(new int[] {0, 33 * SR}, SoundGenAudio.steadyRegion(clip, SR, 7f));
        // Half-second blocks see a half-second dip that whole seconds average away (-2.0 dB).
        float[][] shortDip = noise(20 * SR, 0.1, 18);
        gainDb(shortDip, 5 * SR, 5 * SR + SR / 2, -6);
        assertArrayEquals(new int[] {0, 20 * SR}, SoundGenAudio.steadyRegion(shortDip, SR, 3f));
        assertArrayEquals(new int[] {5 * SR + SR / 2, 20 * SR}, SoundGenAudio.steadyRegion(shortDip, SR / 2, 3f));
    }

    @Test
    public void steadyRegionSilentOrTiny() {
        int[] none = {0, 0};
        assertArrayEquals("silence", none, steady(zeros(10 * SR)));
        assertArrayEquals("shorter than one block", none, steady(noise(SR - 1, 0.1, 19)));
        assertArrayEquals("no frames", none, steady(zeros(0)));
        assertArrayEquals("no channels", none, steady(new float[0][]));
        assertArrayEquals("no block length", none, SoundGenAudio.steadyRegion(noise(3 * SR, 0.1, 20), 0, 3f));

        // 2 s of sound in 13 s: the reference block (the 11th quietest of 13) is silence, and
        // silence is not a level to be steady at.
        float[][] nearlyAllSilent = zeros(13 * SR);
        System.arraycopy(noise(2 * SR, 0.1, 21)[0], 0, nearlyAllSilent[0], 0, 2 * SR);
        System.arraycopy(noise(2 * SR, 0.1, 22)[0], 0, nearlyAllSilent[1], 0, 2 * SR);
        assertArrayEquals("more than four fifths silent", none, steady(nearlyAllSilent));
    }

    /** A sound that stops early is still the clip's loud part: it is the reference, not the silence. */
    @Test
    public void steadyRegionOfASoundThatStopsEarlyIsTheSound() {
        float[][] clip = zeros(13 * SR);   // 3 s of sound, then 10 s of silence
        System.arraycopy(noise(3 * SR, 0.1, 25)[0], 0, clip[0], 0, 3 * SR);
        System.arraycopy(noise(3 * SR, 0.1, 26)[0], 0, clip[1], 0, 3 * SR);

        assertArrayEquals(new int[] {0, 3 * SR}, steady(clip));
    }

    /**
     * The reference is the block at the 80th percentile, nearest rank: of 10 blocks, the 8th
     * quietest. With 3 loud blocks of 10 that is a loud one; with 2 it is a quiet one.
     */
    @Test
    public void steadyRegionReferenceIsTheEightiethPercentileBlock() {
        float[][] threeLoud = noise(10 * SR, 0.01, 27);
        gainDb(threeLoud, 0, 3 * SR, 10);
        assertArrayEquals("the loud 3 s are the plateau", new int[] {0, 3 * SR}, steady(threeLoud));

        float[][] twoLoud = noise(10 * SR, 0.01, 28);
        gainDb(twoLoud, 0, 2 * SR, 10);
        assertArrayEquals("2 s of 10 are a burst, not the plateau", new int[] {2 * SR, 10 * SR}, steady(twoLoud));
    }

    /**
     * Per-second level, in dBFS, of a real 65 s bed (Dune's desert wind as the phone generated it on
     * 2026-11-30): 13 s of fade-in, a plateau of about 27 s, 25 s of decay. More than half of it is
     * fade, so its MEDIAN second (-30.3) lies on the slope and the plateau is 4-7 dB above it.
     */
    public static final double[] DESERT_65S_DBFS = {
            -69.9, -55.5, -48.1, -44.5, -41.6, -39.3, -37.2, -35.1, -34.3, -33.4, -31.9, -30.2, -28.8,
            -27.2, -26.6, -26.1, -25.5, -26.2, -26.5, -25.6, -25.1, -24.9, -24.6, -24.6, -24.5, -23.6,
            -24.4, -24.6, -25.2, -24.0, -24.9, -25.3, -25.0, -25.1, -25.8, -25.8, -26.9, -26.3, -26.8,
            -27.1, -28.0, -28.1,
            -29.5, -30.3, -30.9, -32.3, -33.1, -33.4, -34.1, -34.5, -35.9, -36.8, -37.7, -37.9, -39.4,
            -39.9, -40.6, -42.0, -44.0, -45.4, -46.8, -48.8, -50.7, -52.9, -56.1};

    /** Noise whose level is set second by second to {@code dbfs}. */
    private static float[][] staircase(double[] dbfs, long seed) {
        float[][] clip = noise(dbfs.length * SR, 1.0, seed);
        for (int s = 0; s < dbfs.length; s++) {
            gainDb(clip, s * SR, (s + 1) * SR, dbfs[s]);
        }
        return clip;
    }

    /**
     * By hand: the 80th-percentile second of the 65 is the 14th loudest, -25.3 dBFS, so a steady
     * second is one from -28.3 to -22.3. That is seconds 13..41 (-27.2 ... -28.1): the plateau and
     * the first two seconds of the decay. Second 12 (-28.8) and second 42 (-29.5) are outside.
     */
    @Test
    public void steadyRegionKeepsThePlateauOfAClipThatIsMostlyFade() {
        float[][] clip = staircase(DESERT_65S_DBFS, 29);

        int[] region = steady(clip);

        assertArrayEquals(new int[] {13 * SR, 42 * SR}, region);
        assertTrue("long enough to loop without a warning",
                region[1] - region[0] >= SoundGenAudio.STEADY_WARN_FRAMES);
        // And the loop made of it is level, which is the point: every second within 3 dB of -21.
        float[][] loop = SoundGenAudio.normalizeRms(
                SoundGenAudio.makeLoop(SoundGenAudio.crop(clip, region[0], region[1]),
                        SoundGenAudio.LOOP_CROSSFADE_FRAMES),
                SoundGenAudio.BED_TARGET_DBFS, SoundGenAudio.PEAK_CEILING_DBFS);
        assertEquals(27 * SR, loop[0].length);
        for (int s = 0; s < 27; s++) {
            assertEquals("second " + s + " of the loop", -21.0, rmsDb(loop, s * SR, (s + 1) * SR), 3.0);
        }
    }

    @Test
    public void steadyRegionReadsNonFiniteSamplesAsSilence() {
        float[][] clip = noise(20 * SR, 0.1, 23);
        for (int i = 4 * SR; i < 5 * SR; i++) {
            clip[0][i] = Float.NaN;
            clip[1][i] = Float.POSITIVE_INFINITY;
        }

        assertArrayEquals(new int[] {5 * SR, 20 * SR}, steady(clip));
    }

    // ---- crop --------------------------------------------------------------------

    /** Left counts up and right counts down, so a channel that slipped by a frame would show. */
    private static float[][] counting(int frames) {
        float[][] clip = new float[2][frames];
        for (int i = 0; i < frames; i++) {
            clip[0][i] = i;
            clip[1][i] = -i;
        }
        return clip;
    }

    @Test
    public void cropKeepsBothChannelsInSync() {
        float[][] out = SoundGenAudio.crop(counting(1000), 100, 300);

        assertEquals(2, out.length);
        assertEquals(200, out[0].length);
        assertEquals(200, out[1].length);
        for (int i = 0; i < 200; i++) {
            assertEquals(100 + i, out[0][i], 0f);
            assertEquals(-(100 + i), out[1][i], 0f);
        }
    }

    @Test
    public void cropClampsToTheClipAndAnEmptyRangeIsEmpty() {
        float[][] whole = SoundGenAudio.crop(counting(50), -10, 5000);
        assertEquals(50, whole[0].length);
        assertEquals(49f, whole[0][49], 0f);
        assertEquals(-49f, whole[1][49], 0f);

        assertEquals(0, SoundGenAudio.crop(counting(50), 30, 30)[0].length);
        assertEquals(0, SoundGenAudio.crop(counting(50), 40, 10)[1].length);
        assertEquals(0, SoundGenAudio.crop(counting(50), 60, 70)[0].length);
        assertEquals(0, SoundGenAudio.crop(new float[0][], 0, 10).length);
    }

    @Test
    public void cropOutputIsFinite() {
        float[][] clip = counting(10);
        clip[0][3] = Float.NaN;
        clip[1][4] = Float.NEGATIVE_INFINITY;

        float[][] out = SoundGenAudio.crop(clip, 2, 6);

        assertAllFinite(out);
        assertArrayEquals(new float[] {2f, 0f, 4f, 5f}, out[0], 0f);
        assertArrayEquals(new float[] {-2f, -3f, 0f, -5f}, out[1], 0f);
    }

    /** The chain the repository runs on a bed: the stored loop is level from end to end. */
    @Test
    public void croppedSteadyRegionLoopsWithoutTheDip() {
        float[][] clip = noise(60 * SR, 0.1, 24);
        rampDb(clip, 0, 2 * SR, -20, 0);
        rampDb(clip, 51 * SR, 60 * SR, 0, -30);

        int[] region = steady(clip);
        float[][] loop = SoundGenAudio.normalizeRms(
                SoundGenAudio.makeLoop(SoundGenAudio.crop(clip, region[0], region[1]),
                        SoundGenAudio.LOOP_CROSSFADE_FRAMES),
                SoundGenAudio.BED_TARGET_DBFS, SoundGenAudio.PEAK_CEILING_DBFS);

        assertEquals(50 * SR - 88200, loop[0].length);
        for (int s = 0; s < loop[0].length / SR; s++) {
            assertEquals("second " + s + " of the loop", -21.0, rmsDb(loop, s * SR, (s + 1) * SR), 1.5);
        }
        // Without the crop the same clip's loop falls 20 dB under its body in its last seconds.
        float[][] uncropped = SoundGenAudio.makeLoop(clip, SoundGenAudio.LOOP_CROSSFADE_FRAMES);
        assertTrue(rmsDb(uncropped, 56 * SR, 57 * SR) < rmsDb(uncropped, 20 * SR, 21 * SR) - 15);
    }

    // ---- purity ----------------------------------------------------------------

    @Test
    public void inputsAreNeverModified() {
        float[][] clip = toneThenSilence(SR, 2 * SR, 0.05);
        float[][] before = deepCopy(clip);

        float[][] a = SoundGenAudio.makeLoop(clip, 4410);
        float[][] b = SoundGenAudio.trimTrailingSilence(clip, -50f, 2205);
        float[][] c = SoundGenAudio.normalizeRms(clip, -21f, -1f);
        float[][] d = SoundGenAudio.normalizeActiveRms(clip, -13f, -1f, 2205);
        float[][] e = SoundGenAudio.crop(clip, 0, 2 * SR);
        SoundGenAudio.steadyRegion(clip, SR / 2, 3f);

        for (int ch = 0; ch < 2; ch++) {
            assertArrayEquals(before[ch], clip[ch], 0f);
            assertNotSame(clip[ch], a[ch]);
            assertNotSame(clip[ch], b[ch]);
            assertNotSame(clip[ch], c[ch]);
            assertNotSame(clip[ch], d[ch]);
            assertNotSame(clip[ch], e[ch]);
        }
    }
}
