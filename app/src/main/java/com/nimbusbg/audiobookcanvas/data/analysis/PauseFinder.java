package com.nimbusbg.audiobookcanvas.data.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Where a voiced line's sentences really end in its clip, so a sound timed at a sentence INSIDE the line plays
 * in the pause after it instead of at a time guessed from the text ({@link AnchorClock} interpolates by bytes,
 * which lands on a word about two times in three).
 *
 * <p>{@link #innerPauses}: the clip's loudness in {@value #FRAME_MS} ms frames; a frame is silent when it is
 * {@value #SILENCE_DB} dB under the clip's speech level (the 95th percentile frame), and a run of silent frames
 * of at least {@value #MIN_PAUSE_MS} ms that neither starts nor ends the clip is a pause. {@link #align}: the
 * line's sentence ends (in order) are matched to distinct pauses (in order), each within
 * {@value #WINDOW_MS} ms of its guessed time, longer pauses preferred; an end left unmatched keeps its guess.
 * A matched end is placed {@value #AFTER_SPEECH_MS} ms into its pause.</p>
 *
 * <p>Measured on the phone's own Supertonic clips (English, 44.1 kHz) against speech-recognition word times,
 * 24 clips, 67 inner sentence ends ({@code tools/llm_extraction/pause_snap}): in the pause 88 % (guessed: 36 %);
 * on held-out halves 95 % and 85 % (guessed: 63 % and 25 %); worst error about today's (2.5 s vs 2.7 s). The
 * constants held out better than a re-tuned set, so change them only with a new measurement there. A voice engine
 * that leaves no 0.25 s pause at a sentence end keeps the guess. Audio only, so language-generic. Pure, no
 * Android types.</p>
 */
public final class PauseFinder {

    static final int FRAME_MS = 10;
    static final double SILENCE_DB = 40.0;
    static final int MIN_PAUSE_MS = 250;
    static final long WINDOW_MS = 3000;
    /** Cost (in seconds of distance) of leaving a sentence end unmatched. */
    static final double SKIP_COST_S = 2.0;
    /** A pause one second longer may be this many seconds further from the guess. */
    static final double LENGTH_WEIGHT = 2.0;
    static final long AFTER_SPEECH_MS = 30;

    private PauseFinder() {
    }

    /**
     * The pauses inside a clip, {@code [startUs, endUs]} in clip time, in order (not its leading or trailing
     * silence). Empty for a clip too short or silent throughout.
     *
     * @param samples interleaved 16-bit PCM
     */
    public static long[][] innerPauses(short[] samples, int channels, int sampleRate) {
        if (samples == null || channels <= 0 || sampleRate <= 0) {
            return new long[0][];
        }
        int hop = sampleRate * FRAME_MS / 1000;
        if (hop <= 0) {
            return new long[0][];
        }
        int frames = samples.length / channels / hop;
        if (frames < 3) {
            return new long[0][];
        }
        double[] db = new double[frames];
        for (int f = 0; f < frames; f++) {
            double sum = 0;
            int from = f * hop * channels, to = from + hop * channels;
            for (int i = from; i < to; i++) {
                double v = samples[i] / 32768.0;
                sum += v * v;
            }
            db[f] = 10 * Math.log10(sum / (hop * channels) + 1e-12);
        }
        double[] sorted = db.clone();
        Arrays.sort(sorted);
        double threshold = sorted[(int) (0.95 * (frames - 1))] - SILENCE_DB;
        int minFrames = (int) Math.ceil(MIN_PAUSE_MS * (double) sampleRate / 1000.0 / hop);
        List<long[]> out = new ArrayList<>();
        int i = 0;
        while (i < frames) {
            if (db[i] < threshold) {
                int j = i;
                while (j < frames && db[j] < threshold) {
                    j++;
                }
                if (i > 0 && j < frames && j - i >= minFrames) {
                    // from the sample index: a hop of whole samples is not exactly 10 ms at 22,050 Hz
                    out.add(new long[]{(long) i * hop * 1_000_000L / sampleRate,
                            (long) j * hop * 1_000_000L / sampleRate});
                }
                i = j;
            } else {
                i++;
            }
        }
        return out.toArray(new long[0][]);
    }

    /**
     * The snap points of one voiced line ({@link AnchorClock#withSnaps}): each sentence cut inside it that was
     * matched to a pause, as {@code {absoluteBytes[], pageUs[]}} (a cut left to its guess is not listed).
     *
     * @param lineStart  the line's first byte (absolute)
     * @param lineEnd    its end byte (exclusive)
     * @param lineT0Us   where its clip starts on the page
     * @param lineDurUs  its clip's duration, as the clock has it
     * @param cutBytes   the sentence cuts inside the line, bytes from its start ({@code ChainUnits.sentenceCutBytes})
     * @param pauses     {@link #innerPauses} of its clip
     */
    public static long[][] lineSnaps(long lineStart, long lineEnd, long lineT0Us, long lineDurUs, long[] cutBytes,
                                     long[][] pauses) {
        long len = lineEnd - lineStart;
        if (len <= 0 || lineDurUs <= 0 || cutBytes == null || cutBytes.length == 0 || pauses == null) {
            return new long[][]{new long[0], new long[0]};
        }
        long[] guess = new long[cutBytes.length];
        for (int k = 0; k < guess.length; k++) {
            guess[k] = Math.round((double) lineDurUs * cutBytes[k] / len);   // what the clock would say
        }
        long[] placed = align(guess, pauses);
        List<long[]> kept = new ArrayList<>();
        for (int k = 0; k < placed.length; k++) {
            if (placed[k] != guess[k]) {
                kept.add(new long[]{lineStart + cutBytes[k], lineT0Us + Math.min(lineDurUs, placed[k])});
            }
        }
        long[] bytes = new long[kept.size()], times = new long[kept.size()];
        for (int k = 0; k < bytes.length; k++) {
            bytes[k] = kept.get(k)[0];
            times[k] = kept.get(k)[1];
        }
        return new long[][]{bytes, times};
    }

    /**
     * Each sentence end's time in clip µs: matched to its own pause (in order), else its guess.
     *
     * @param guessUs the ends' guessed times (in order, from the text)
     * @param pauses  {@link #innerPauses} of the clip
     * @return one time per guess; a matched end lies inside its pause
     */
    public static long[] align(long[] guessUs, long[][] pauses) {
        int n = guessUs.length, m = pauses.length;
        long[] out = guessUs.clone();
        if (n == 0 || m == 0) {
            return out;
        }
        final double inf = Double.MAX_VALUE / 4;
        double[][] dp = new double[n + 1][m + 1];
        int[][] how = new int[n + 1][m + 1];   // 1 = end skipped, 2 = pause unused, 3 = matched
        for (int i = 1; i <= n; i++) {
            Arrays.fill(dp[i], inf);
        }
        for (int i = 1; i <= n; i++) {
            for (int j = 0; j <= m; j++) {
                if (dp[i - 1][j] + SKIP_COST_S < dp[i][j]) {
                    dp[i][j] = dp[i - 1][j] + SKIP_COST_S;
                    how[i][j] = 1;
                }
                if (j > 0 && dp[i][j - 1] < dp[i][j]) {
                    dp[i][j] = dp[i][j - 1];
                    how[i][j] = 2;
                }
                if (j > 0) {
                    long[] p = pauses[j - 1];
                    long t = guessUs[i - 1];
                    long d = t >= p[0] && t <= p[1] ? 0 : Math.min(Math.abs(p[0] - t), Math.abs(p[1] - t));
                    if (d <= WINDOW_MS * 1000) {
                        double c = dp[i - 1][j - 1] + d / 1e6 - LENGTH_WEIGHT * (p[1] - p[0]) / 1e6;
                        if (c < dp[i][j]) {
                            dp[i][j] = c;
                            how[i][j] = 3;
                        }
                    }
                }
            }
        }
        int i = n, j = m;
        while (i > 0) {
            int h = how[i][j];
            if (h == 2) {
                j--;
            } else if (h == 3) {
                long[] p = pauses[j - 1];
                out[i - 1] = Math.min(p[1], p[0] + AFTER_SPEECH_MS * 1000);
                i--;
                j--;
            } else {
                i--;   // skipped: keeps its guess
            }
        }
        return out;
    }
}
