package com.nimbusbg.audiobookcanvas.data.analysis;

import java.util.Random;

/**
 * Deterministic one-shot scheduler (soundscape Phase C, task 14).
 *
 * <p>Given a scene's playback window {@code [startUs, endUs)}, a one-shot
 * frequency (events per minute) and a {@code seed}, compute the exact times
 * (microseconds) at which one-shot samples fire. This is the "randomized
 * one-shots on a bed" trick from RPG soundscape apps, adapted to a
 * pre-rendered (non-realtime) pipeline: because the placement is a pure,
 * deterministic function of {@code (startUs, endUs, frequencyPerMin, seed)}, a
 * baked render is fully reproducible &mdash; the same inputs always yield the
 * identical {@code long[]}.
 *
 * <h3>Guarantees</h3>
 * <ul>
 *   <li><b>Deterministic:</b> uses a seeded {@link java.util.Random} (never
 *       {@code Math.random()}); same inputs &rarr; identical output.</li>
 *   <li><b>In range &amp; sorted:</b> every time is in {@code [startUs, endUs)},
 *       strictly increasing.</li>
 *   <li><b>Minimum gap:</b> consecutive events are at least {@link #MIN_GAP_US}
 *       apart so one-shots never bunch up / overlap unpleasantly.</li>
 *   <li><b>Tail margin:</b> no event is placed in the final {@link #TAIL_MARGIN_US}
 *       of the window, so every one-shot has room to play out.</li>
 *   <li><b>Count band:</b> the count is in a tight band around
 *       {@code frequencyPerMin * durationMinutes}. The events are drawn by
 *       <i>stratified</i> sampling (one random point per equal-width stratum),
 *       so for a window comfortably longer than the min gap the realised count
 *       equals the expected count almost always (e.g. 60s &#64; 6/min &rarr;
 *       ~6, well inside 4..8).</li>
 *   <li><b>Degenerate inputs:</b> {@code frequencyPerMin <= 0}, an empty/inverted
 *       window, or no usable room &rarr; empty array; a window shorter than the
 *       min gap &rarr; at most one event.</li>
 * </ul>
 */
public final class OneShotScheduler {

    /**
     * Minimum spacing between consecutive one-shot events (1.5&nbsp;s). Events
     * closer than this are dropped so they do not bunch up / overlap.
     */
    public static final long MIN_GAP_US = 1_500_000L;

    /**
     * Reserved time at the end of the window (0.5&nbsp;s). No event is placed in
     * the final {@code TAIL_MARGIN_US} so every one-shot has room to play out
     * before {@code endUs}.
     */
    public static final long TAIL_MARGIN_US = 500_000L;

    private static final double US_PER_MINUTE = 60_000_000.0;

    private OneShotScheduler() {
        // pure static helper; no instances
    }

    /**
     * Compute the deterministic one-shot firing times for a scene window.
     *
     * @param startUs        window start, microseconds (inclusive)
     * @param endUs          window end, microseconds (exclusive)
     * @param frequencyPerMin desired one-shot events per minute (expected count
     *                       {@code = frequencyPerMin * durationMinutes})
     * @param seed           seed for the {@link java.util.Random} so the result
     *                       is reproducible
     * @return event times in {@code [startUs, endUs)}, strictly increasing, each
     *         pair at least {@link #MIN_GAP_US} apart, none within
     *         {@link #TAIL_MARGIN_US} of {@code endUs}; empty when there is
     *         nothing to place.
     */
    public static long[] schedule(long startUs, long endUs, double frequencyPerMin, long seed) {
        // Degenerate: no events requested or empty/inverted window.
        if (frequencyPerMin <= 0.0 || endUs <= startUs) {
            return new long[0];
        }

        // Expected count over the FULL window duration.
        double durationMinutes = (endUs - startUs) / US_PER_MINUTE;
        int targetCount = (int) Math.round(frequencyPerMin * durationMinutes);
        if (targetCount <= 0) {
            return new long[0];
        }

        // Usable sub-window: leave a tail margin so the last event can play out.
        long usableEnd = endUs - TAIL_MARGIN_US;
        long span = usableEnd - startUs;
        if (span <= 0) {
            return new long[0];
        }

        // Stratified sampling: one random point in each of `targetCount` equal
        // strata. Keeps the points spread out (so the min-gap filter rarely
        // drops any) while staying fully deterministic for a given seed.
        Random random = new Random(seed);
        double stratumWidth = (double) span / targetCount;
        long[] candidates = new long[targetCount];
        for (int i = 0; i < targetCount; i++) {
            double base = startUs + i * stratumWidth;
            long t = (long) (base + random.nextDouble() * stratumWidth);
            if (t >= usableEnd) {
                t = usableEnd - 1; // defensive clamp into [startUs, usableEnd)
            }
            candidates[i] = t;
        }

        // Stratified points are already non-decreasing, but enforce the minimum
        // gap greedily. This also guarantees strict increase (equal/too-close
        // candidates are dropped) and bounds the count by span / MIN_GAP_US, so
        // a window shorter than MIN_GAP_US yields at most one event.
        long[] kept = new long[targetCount];
        int n = 0;
        long last = Long.MIN_VALUE;
        for (long t : candidates) {
            if (n == 0 || t - last >= MIN_GAP_US) {
                kept[n++] = t;
                last = t;
            }
        }

        long[] result = new long[n];
        System.arraycopy(kept, 0, result, 0, n);
        return result;
    }

    /**
     * Deterministically choose which sample variant fires at each event.
     *
     * @param variantCount number of available sample variants for the effect
     * @param eventCount   how many events need a variant (e.g.
     *                     {@code schedule(...).length})
     * @param seed         seed for reproducibility
     * @return an array of length {@code eventCount}, each value in
     *         {@code [0, variantCount)}; empty when either count is non-positive.
     */
    public static int[] pickSampleVariants(int variantCount, int eventCount, long seed) {
        if (variantCount <= 0 || eventCount <= 0) {
            return new int[0];
        }
        Random random = new Random(seed);
        int[] variants = new int[eventCount];
        for (int i = 0; i < eventCount; i++) {
            variants[i] = random.nextInt(variantCount);
        }
        return variants;
    }
}
