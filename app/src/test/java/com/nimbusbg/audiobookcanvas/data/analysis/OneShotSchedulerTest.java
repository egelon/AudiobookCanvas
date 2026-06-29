package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/**
 * Pure-logic tests for {@link OneShotScheduler} (soundscape Phase C, task 14).
 *
 * <p>The scheduler must be DETERMINISTIC: the same
 * {@code (startUs, endUs, frequencyPerMin, seed)} tuple must always yield the
 * identical {@code long[]} of event times, so a baked render is reproducible.
 */
public class OneShotSchedulerTest {

    private static final long US_PER_SEC = 1_000_000L;

    // ---- RED #1: determinism ---------------------------------------------

    @Test
    public void sameInputs_yieldIdenticalSchedule() {
        long start = 0L;
        long end = 60 * US_PER_SEC;
        double freq = 6.0;
        long seed = 12345L;

        long[] a = OneShotScheduler.schedule(start, end, freq, seed);
        long[] b = OneShotScheduler.schedule(start, end, freq, seed);

        assertArrayEquals("same (start,end,freq,seed) must give identical output", a, b);
    }

    // ---- RED #2: different seed -> different placement --------------------

    @Test
    public void differentSeed_yieldsDifferentPlacement() {
        long start = 0L;
        long end = 60 * US_PER_SEC;
        double freq = 6.0;

        long[] a = OneShotScheduler.schedule(start, end, freq, 1L);
        long[] b = OneShotScheduler.schedule(start, end, freq, 2L);

        assertFalse("two distinct seeds should place events differently",
                Arrays.equals(a, b));
    }

    // ---- RED #3: count sanity (tight band around expected) ----------------

    @Test
    public void count_60sAt6PerMin_isInTightBand() {
        long start = 0L;
        long end = 60 * US_PER_SEC; // 1 minute -> expected count == 6
        double freq = 6.0;

        for (long seed = 1; seed <= 50; seed++) {
            long[] events = OneShotScheduler.schedule(start, end, freq, seed);
            assertTrue("seed " + seed + " count " + events.length + " out of band [4,8]",
                    events.length >= 4 && events.length <= 8);
        }
    }

    // ---- RED #4: in-range, strictly increasing, min-gap honoured ----------

    @Test
    public void events_inRange_sorted_andRespectMinGap() {
        long start = 5 * US_PER_SEC;
        long end = 125 * US_PER_SEC; // 2 minutes -> expected ~12

        for (long seed = 1; seed <= 50; seed++) {
            long[] events = OneShotScheduler.schedule(start, end, 6.0, seed);
            long prev = Long.MIN_VALUE;
            for (long t : events) {
                assertTrue("event " + t + " >= start", t >= start);
                assertTrue("event " + t + " < end (with tail margin)",
                        t < end - OneShotScheduler.TAIL_MARGIN_US + 1);
                assertTrue("event " + t + " < end", t < end);
                if (prev != Long.MIN_VALUE) {
                    assertTrue("strictly increasing", t > prev);
                    assertTrue("gap >= MIN_GAP_US", t - prev >= OneShotScheduler.MIN_GAP_US);
                }
                prev = t;
            }
        }
    }

    // ---- RED #5: degenerate inputs ---------------------------------------

    @Test
    public void zeroFrequency_yieldsEmpty() {
        long[] events = OneShotScheduler.schedule(0L, 60 * US_PER_SEC, 0.0, 7L);
        assertEquals(0, events.length);
    }

    @Test
    public void negativeFrequency_yieldsEmpty() {
        long[] events = OneShotScheduler.schedule(0L, 60 * US_PER_SEC, -3.0, 7L);
        assertEquals(0, events.length);
    }

    @Test
    public void emptyOrInvertedWindow_yieldsEmpty() {
        assertEquals(0, OneShotScheduler.schedule(0L, 0L, 6.0, 7L).length);
        assertEquals(0, OneShotScheduler.schedule(100L, 50L, 6.0, 7L).length);
    }

    @Test
    public void windowShorterThanMinGap_yieldsAtMostOneEvent() {
        // 1s window (< 1.5s MIN_GAP), very high freq so target count would be > 1.
        long start = 0L;
        long end = 1 * US_PER_SEC;
        for (long seed = 1; seed <= 20; seed++) {
            long[] events = OneShotScheduler.schedule(start, end, 600.0, seed);
            assertTrue("window < min gap must yield <= 1 event, got " + events.length,
                    events.length <= 1);
        }
    }

    // ---- pickSampleVariants -----------------------------------------------

    @Test
    public void pickSampleVariants_isDeterministicAndInRange() {
        int variantCount = 4;
        int eventCount = 10;
        long seed = 99L;

        int[] a = OneShotScheduler.pickSampleVariants(variantCount, eventCount, seed);
        int[] b = OneShotScheduler.pickSampleVariants(variantCount, eventCount, seed);

        assertArrayEquals("same inputs -> identical variant picks", a, b);
        assertEquals(eventCount, a.length);
        for (int v : a) {
            assertTrue("variant in [0,variantCount)", v >= 0 && v < variantCount);
        }
    }

    @Test
    public void pickSampleVariants_degenerate_yieldsEmpty() {
        assertEquals(0, OneShotScheduler.pickSampleVariants(0, 5, 1L).length);
        assertEquals(0, OneShotScheduler.pickSampleVariants(4, 0, 1L).length);
        assertEquals(0, OneShotScheduler.pickSampleVariants(-1, 5, 1L).length);
    }
}
