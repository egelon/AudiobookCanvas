package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.nimbusbg.audiobookcanvas.data.analysis.BedSegmentPlanner.BedSegment;
import com.nimbusbg.audiobookcanvas.data.analysis.BedSegmentPlanner.BedWindow;
import com.nimbusbg.audiobookcanvas.data.analysis.BedSegmentPlanner.GainPoint;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Pure-JVM unit tests for {@link BedSegmentPlanner} — bed windows &rarr;
 * pre-renderable segments with baked piecewise-linear gain envelopes.
 *
 * <p>No Robolectric / Android. The planner is a pure, deterministic function of
 * its inputs; every test also re-checks the envelope invariants (first point at
 * {@code t == 0}, last at {@code t == durationUs}, {@code t} non-decreasing,
 * gains in {@code [0, 1]}, no gain step across less than 1&nbsp;ms) and that
 * segments never leave the page.</p>
 */
public class BedSegmentPlannerTest {

    private static final long PAGE = 60_000_000L;                                  // 60 s page
    private static final long HALF_XFADE = BedSegmentPlanner.CROSSFADE_US / 2;     // 750 ms
    private static final long RAMP_HALF = BedSegmentPlanner.VOLUME_RAMP_US / 2;    // 250 ms
    /** Two points with meaningfully different gains closer than this are an audible click. */
    private static final long MIN_GAIN_STEP_SPACING_US = 1_000L;                   // 1 ms
    private static final float DELTA = 1e-6f;

    private static BedWindow window(String file, int volume, long startUs, long endUs) {
        return new BedWindow(file, volume, startUs, endUs, false, false);
    }

    private static void assertPoint(GainPoint p, long expectedTUs, float expectedGain) {
        assertEquals(expectedTUs, p.getTUs());
        assertEquals(expectedGain, p.getGain(), DELTA);
    }

    private static void assertEnvelope(BedSegment seg, long[] expectedT, float[] expectedGain) {
        List<GainPoint> env = seg.getEnvelope();
        assertEquals("envelope size", expectedT.length, env.size());
        for (int k = 0; k < expectedT.length; k++) {
            assertPoint(env.get(k), expectedT[k], expectedGain[k]);
        }
    }

    /** Envelope + page-bounds invariants that must hold for EVERY planned segment. */
    private static void assertPlanInvariants(List<BedSegment> plan, long pageDurationUs) {
        for (BedSegment seg : plan) {
            assertTrue("positive duration", seg.getDurationUs() > 0);
            assertTrue("segment starts inside the page", seg.getStartUs() >= 0);
            assertTrue("segment ends inside the page",
                    seg.getStartUs() + seg.getDurationUs() <= pageDurationUs);
            List<GainPoint> env = seg.getEnvelope();
            assertFalse("envelope never empty", env.isEmpty());
            assertEquals("first envelope point at t=0", 0L, env.get(0).getTUs());
            assertEquals("last envelope point at t=durationUs",
                    seg.getDurationUs(), env.get(env.size() - 1).getTUs());
            long prevT = -1L;
            for (GainPoint p : env) {
                assertTrue("tUs non-decreasing", p.getTUs() >= prevT);
                assertTrue("gain >= 0", p.getGain() >= 0f);
                assertTrue("gain <= 1", p.getGain() <= 1f);
                prevT = p.getTUs();
            }
            assertNoAudibleGainStep(env);
        }
    }

    /**
     * Finding 3 (clicks): no two consecutive envelope points closer than 1 ms
     * may carry a gain jump of 0.1 or more — a renderer interpolating between
     * them would render an instantaneous step.
     */
    private static void assertNoAudibleGainStep(List<GainPoint> env) {
        for (int k = 1; k < env.size(); k++) {
            long dt = env.get(k).getTUs() - env.get(k - 1).getTUs();
            float dg = Math.abs(env.get(k).getGain() - env.get(k - 1).getGain());
            if (dt < MIN_GAIN_STEP_SPACING_US) {
                assertTrue("audible gain step of " + dg + " across " + dt
                        + "µs at t=" + env.get(k).getTUs(), dg < 0.1f);
            }
        }
    }

    private static void assertSamePlan(List<BedSegment> expected, List<BedSegment> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            BedSegment e = expected.get(i);
            BedSegment a = actual.get(i);
            assertEquals(e.getSourceFilePath(), a.getSourceFilePath());
            assertEquals(e.getStartUs(), a.getStartUs());
            assertEquals(e.getDurationUs(), a.getDurationUs());
            assertEquals(e.getEnvelope().size(), a.getEnvelope().size());
            for (int p = 0; p < e.getEnvelope().size(); p++) {
                assertEquals(e.getEnvelope().get(p).getTUs(), a.getEnvelope().get(p).getTUs());
                assertEquals(e.getEnvelope().get(p).getGain(), a.getEnvelope().get(p).getGain(), 0f);
            }
        }
    }

    private static BedSegment findByFile(List<BedSegment> plan, String file) {
        BedSegment found = null;
        for (BedSegment seg : plan) {
            if (file.equals(seg.getSourceFilePath())) {
                assertTrue("expected exactly one segment for " + file, found == null);
                found = seg;
            }
        }
        assertTrue("expected a segment for " + file, found != null);
        return found;
    }

    // (a) ------------------------------------------------------------------

    @Test
    public void plan_singleMidPageWindow_extendsAndFadesBothSides() {
        List<BedSegment> plan = BedSegmentPlanner.plan(
                Arrays.asList(window("/beds/rain.wav", 40, 10_000_000L, 20_000_000L)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals("/beds/rain.wav", seg.getSourceFilePath());
        // Extended by CROSSFADE_US/2 on both sides of the raw [10s, 20s) window.
        assertEquals(10_000_000L - HALF_XFADE, seg.getStartUs());
        assertEquals(10_000_000L + BedSegmentPlanner.CROSSFADE_US, seg.getDurationUs());

        // Fade-in centered on s0, flat plateau, fade-out centered on e0.
        List<GainPoint> env = seg.getEnvelope();
        assertEquals(4, env.size());
        assertPoint(env.get(0), 0L, 0f);
        assertPoint(env.get(1), BedSegmentPlanner.CROSSFADE_US, 0.4f);   // fade-in ends at s0 + CF/2
        assertPoint(env.get(2), 10_000_000L, 0.4f);                      // fade-out starts at e0 - CF/2
        assertPoint(env.get(3), 11_500_000L, 0f);
        assertPlanInvariants(plan, PAGE);

        // The envelope is unmodifiable.
        try {
            env.add(new GainPoint(0L, 0f));
            fail("envelope must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }

    // (b) ------------------------------------------------------------------

    @Test
    public void plan_openAtStartAtPageHead_skipsFadeIn() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                new BedWindow("/beds/rain.wav", 50, 0L, 10_000_000L, true, false)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(0L, seg.getStartUs());                 // no head extension
        assertEquals(10_750_000L, seg.getDurationUs());     // tail still extended

        List<GainPoint> env = seg.getEnvelope();
        assertEquals(3, env.size());
        assertPoint(env.get(0), 0L, 0.5f);                  // already playing: starts at full gain
        assertPoint(env.get(1), 9_250_000L, 0.5f);          // fade-out start = e0 - CF/2
        assertPoint(env.get(2), 10_750_000L, 0f);
        assertPlanInvariants(plan, PAGE);
    }

    @Test
    public void plan_openAtEndAtPageTail_skipsFadeOut() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                new BedWindow("/beds/rain.wav", 50, 50_000_000L, PAGE, false, true)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(50_000_000L - HALF_XFADE, seg.getStartUs());
        assertEquals(PAGE, seg.getStartUs() + seg.getDurationUs());   // no tail extension

        List<GainPoint> env = seg.getEnvelope();
        assertEquals(3, env.size());
        assertPoint(env.get(0), 0L, 0f);
        assertPoint(env.get(1), BedSegmentPlanner.CROSSFADE_US, 0.5f);
        assertPoint(env.get(2), seg.getDurationUs(), 0.5f);           // carried out at full gain
        assertPlanInvariants(plan, PAGE);
    }

    /** Carry-in only counts at the page head: an open window mid-page still fades in. */
    @Test
    public void plan_openAtStartMidPage_stillFadesIn() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                new BedWindow("/beds/rain.wav", 50, 5_000_000L, 10_000_000L, true, false)), PAGE);

        assertEquals(1, plan.size());
        assertEquals(5_000_000L - HALF_XFADE, plan.get(0).getStartUs());
        assertPoint(plan.get(0).getEnvelope().get(0), 0L, 0f);
        assertPlanInvariants(plan, PAGE);
    }

    // (c) ------------------------------------------------------------------

    @Test
    public void plan_adjacentSameFileSameVolume_mergesWithoutDip() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 40, 10_000_000L, 15_000_000L)), PAGE);

        // Carry-over: ONE segment spanning both windows — the bed never re-triggers.
        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(5_000_000L - HALF_XFADE, seg.getStartUs());
        assertEquals(11_500_000L, seg.getDurationUs());     // [4.25s, 15.75s)

        // No dip: nothing between fade-in end and fade-out start.
        List<GainPoint> env = seg.getEnvelope();
        assertEquals(4, env.size());
        assertPoint(env.get(0), 0L, 0f);
        assertPoint(env.get(1), BedSegmentPlanner.CROSSFADE_US, 0.4f);
        assertPoint(env.get(2), 10_000_000L, 0.4f);
        assertPoint(env.get(3), 11_500_000L, 0f);
        assertPlanInvariants(plan, PAGE);
    }

    // (d) ------------------------------------------------------------------

    @Test
    public void plan_adjacentSameFileDifferentVolumes_rampsAcrossBoundary() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 60, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 30, 10_000_000L, 15_000_000L)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        long segStart = 5_000_000L - HALF_XFADE;
        assertEquals(segStart, seg.getStartUs());

        // Ramp 0.6 -> 0.3 centered on the internal boundary b = 10s: points at b ± VOLUME_RAMP_US/2.
        List<GainPoint> env = seg.getEnvelope();
        assertEquals(6, env.size());
        assertPoint(env.get(0), 0L, 0f);
        assertPoint(env.get(1), BedSegmentPlanner.CROSSFADE_US, 0.6f);
        assertPoint(env.get(2), 10_000_000L - RAMP_HALF - segStart, 0.6f);   // 5_500_000
        assertPoint(env.get(3), 10_000_000L + RAMP_HALF - segStart, 0.3f);   // 6_000_000
        assertPoint(env.get(4), 10_000_000L, 0.3f);                          // fade-out start (rel)
        assertPoint(env.get(5), 11_500_000L, 0f);
        assertPlanInvariants(plan, PAGE);
    }

    /** Overlapping same-file windows: the later sub-span is clamped to the earlier one's end. */
    @Test
    public void plan_overlappingSameFileWindows_clampSpansToPreviousEnd() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 60, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 30, 8_000_000L, 15_000_000L)), PAGE);

        // Identical to the adjacent case: the overlap collapses to a boundary at 10s.
        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        long segStart = 5_000_000L - HALF_XFADE;
        assertEquals(segStart, seg.getStartUs());
        assertEquals(11_500_000L, seg.getDurationUs());
        List<GainPoint> env = seg.getEnvelope();
        assertEquals(6, env.size());
        assertPoint(env.get(2), 10_000_000L - RAMP_HALF - segStart, 0.6f);
        assertPoint(env.get(3), 10_000_000L + RAMP_HALF - segStart, 0.3f);
        assertPlanInvariants(plan, PAGE);
    }

    // (e) ------------------------------------------------------------------

    @Test
    public void plan_adjacentDifferentFiles_segmentsOverlapAsCrossfade() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 5_000_000L, 10_000_000L),
                window("/beds/wind.wav", 40, 10_000_000L, 15_000_000L)), PAGE);

        assertEquals(2, plan.size());
        BedSegment out = plan.get(0);   // sorted by startUs: outgoing bed first
        BedSegment in = plan.get(1);
        assertEquals("/beds/rain.wav", out.getSourceFilePath());
        assertEquals("/beds/wind.wav", in.getSourceFilePath());

        // Both extend CROSSFADE_US/2 past the cut at 10s -> they overlap by CROSSFADE_US.
        long outEnd = out.getStartUs() + out.getDurationUs();
        assertTrue("segments overlap around the cut", in.getStartUs() < outEnd);
        assertEquals(BedSegmentPlanner.CROSSFADE_US, outEnd - in.getStartUs());

        // Each has its own full fade pair: out fades to 0 while in rises from 0.
        List<GainPoint> outEnv = out.getEnvelope();
        List<GainPoint> inEnv = in.getEnvelope();
        assertEquals(4, outEnv.size());
        assertEquals(4, inEnv.size());
        assertPoint(outEnv.get(outEnv.size() - 1), out.getDurationUs(), 0f);
        assertPoint(inEnv.get(0), 0L, 0f);
        assertPlanInvariants(plan, PAGE);
    }

    // (f) ------------------------------------------------------------------

    @Test
    public void plan_sameFileGapWithinEpsilon_mergesIntoOneSegment() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 40,
                        10_000_000L + BedSegmentPlanner.MERGE_EPSILON_US, 15_000_000L)), PAGE);

        assertEquals(1, plan.size());
        assertEquals(5_000_000L - HALF_XFADE, plan.get(0).getStartUs());
        assertEquals(11_500_000L, plan.get(0).getDurationUs());
        assertEquals(4, plan.get(0).getEnvelope().size());   // same volume: still no dip
        assertPlanInvariants(plan, PAGE);
    }

    /**
     * Finding 4: only a same-file gap STRICTLY wider than CROSSFADE_US splits
     * into two segments (formerly the threshold was MERGE_EPSILON_US, which let
     * the two segments' ±CROSSFADE_US/2 extensions overlap — the same bed
     * rendered twice at different loop phases). The split segments must not
     * overlap in time.
     */
    @Test
    public void plan_sameFileGapBeyondCrossfade_yieldsTwoSegments() {
        long secondStart = 10_000_000L + BedSegmentPlanner.CROSSFADE_US + 1;
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 40, secondStart, 16_500_001L)), PAGE);

        assertEquals(2, plan.size());
        assertEquals("/beds/rain.wav", plan.get(0).getSourceFilePath());
        assertEquals("/beds/rain.wav", plan.get(1).getSourceFilePath());
        assertEquals(5_000_000L - HALF_XFADE, plan.get(0).getStartUs());
        assertEquals(secondStart - HALF_XFADE, plan.get(1).getStartUs());
        assertEquals(4, plan.get(0).getEnvelope().size());   // each with its own fade pair
        assertEquals(4, plan.get(1).getEnvelope().size());

        // The two copies of the same bed must never play at the same time.
        long firstEnd = plan.get(0).getStartUs() + plan.get(0).getDurationUs();
        assertTrue("same-file segments must not overlap: first ends " + firstEnd
                        + ", second starts " + plan.get(1).getStartUs(),
                firstEnd <= plan.get(1).getStartUs());
        assertPlanInvariants(plan, PAGE);
    }

    /**
     * Finding 4: a same-file gap in (MERGE_EPSILON_US, CROSSFADE_US] is bridged
     * into ONE segment — the bed holds its previous volume through the gap, no
     * dip, no second faded copy overlapping the first.
     */
    @Test
    public void plan_sameFileGapWithinCrossfade_bridgesIntoOneSegmentWithoutDip() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 40, 10_500_000L, 15_000_000L)), PAGE);   // 0.5 s gap

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(5_000_000L - HALF_XFADE, seg.getStartUs());
        assertEquals(11_500_000L, seg.getDurationUs());     // [4.25s, 15.75s)

        // Envelope is a single fade-in/plateau/fade-out: the gain HOLDS 0.4
        // straight through the bridged gap [10s, 10.5s) — no dip, no re-trigger.
        assertEnvelope(seg,
                new long[]{0L, BedSegmentPlanner.CROSSFADE_US, 10_000_000L, 11_500_000L},
                new float[]{0f, 0.4f, 0.4f, 0f});
        assertPlanInvariants(plan, PAGE);
    }

    /**
     * Finding 4: bridging a gap between different-volume windows holds the
     * PRIOR volume through the gap, then ramps centered on the gap's end (where
     * the next window actually starts).
     */
    @Test
    public void plan_sameFileBridgedGapWithVolumeChange_holdsPriorGainThroughGap() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 60, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 30, 10_500_000L, 15_000_000L)), PAGE);   // 0.5 s gap

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        long segStart = 5_000_000L - HALF_XFADE;
        assertEquals(segStart, seg.getStartUs());
        assertEquals(11_500_000L, seg.getDurationUs());

        // The bed stays at 0.6 until the ramp starts at 10.5s - RAMP_HALF
        // (abs 10.25s — INSIDE the raw gap), i.e. the prior gain is held
        // through the gap and the ramp is centered on the next window's start.
        assertEnvelope(seg,
                new long[]{0L, BedSegmentPlanner.CROSSFADE_US,
                        10_500_000L - RAMP_HALF - segStart,     // 6_000_000
                        10_500_000L + RAMP_HALF - segStart,     // 6_500_000
                        10_000_000L, 11_500_000L},
                new float[]{0f, 0.6f, 0.6f, 0.3f, 0.3f, 0f});
        assertPlanInvariants(plan, PAGE);
    }

    // (g) ------------------------------------------------------------------

    @Test
    public void plan_skipsNullZeroVolumeAndDegenerateWindows() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 10_000_000L, 20_000_000L),   // the only valid one
                null,
                window(null, 40, 10_000_000L, 20_000_000L),               // null file
                window("/beds/x.wav", 0, 10_000_000L, 20_000_000L),       // zero volume
                window("/beds/x.wav", -5, 10_000_000L, 20_000_000L),      // negative volume
                window("/beds/x.wav", 40, 8_000_000L, 5_000_000L),        // inverted
                window("/beds/x.wav", 40, 70_000_000L, 80_000_000L)),     // empty after page clamp
                PAGE);

        assertEquals(1, plan.size());
        assertEquals("/beds/rain.wav", plan.get(0).getSourceFilePath());
        assertPlanInvariants(plan, PAGE);
    }

    @Test
    public void plan_emptyInputsOrNonPositivePage_yieldEmptyPlan() {
        List<BedWindow> valid = Arrays.asList(window("/beds/rain.wav", 40, 0L, 5_000_000L));
        assertTrue(BedSegmentPlanner.plan(null, PAGE).isEmpty());
        assertTrue(BedSegmentPlanner.plan(new ArrayList<>(), PAGE).isEmpty());
        assertTrue(BedSegmentPlanner.plan(valid, 0L).isEmpty());
        assertTrue(BedSegmentPlanner.plan(valid, -1L).isEmpty());
    }

    // (h) ------------------------------------------------------------------

    @Test
    public void plan_isDeterministic_underInputShuffling() {
        List<BedWindow> windows = Arrays.asList(
                new BedWindow("/beds/rain.wav", 40, 0L, 10_000_000L, true, false),
                window("/beds/rain.wav", 60, 10_000_000L, 20_000_000L),
                window("/beds/wind.wav", 30, 10_000_000L, 25_000_000L),
                window("/beds/rain.wav", 50, 20_000_000L, 30_000_000L),
                window("/beds/wind.wav", 80, 25_030_000L, 40_000_000L),   // 30 ms gap: merges
                new BedWindow("/beds/cave.wav", 20, 55_000_000L, PAGE, false, true),
                null,
                window("/beds/skip.wav", 0, 1_000_000L, 2_000_000L));

        List<BedSegment> base = BedSegmentPlanner.plan(windows, PAGE);
        assertFalse(base.isEmpty());
        assertPlanInvariants(base, PAGE);

        for (int seed = 1; seed <= 5; seed++) {
            List<BedWindow> shuffled = new ArrayList<>(windows);
            Collections.shuffle(shuffled, new Random(seed));
            assertSamePlan(base, BedSegmentPlanner.plan(shuffled, PAGE));
        }
    }

    // (i) ------------------------------------------------------------------

    @Test
    public void plan_clampsExtensionsAndWindowsToPageBounds() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/a.wav", 40, 200_000L, 5_000_000L),           // head extension clamps at 0
                window("/beds/b.wav", 40, 55_500_000L, 59_900_000L),       // tail extension clamps at page end
                window("/beds/c.wav", 40, -1_000_000L, 61_000_000L)),      // raw window beyond both edges
                PAGE);

        assertEquals(3, plan.size());
        assertPlanInvariants(plan, PAGE);   // includes: every segment inside [0, PAGE]

        BedSegment a = findByFile(plan, "/beds/a.wav");
        assertEquals(0L, a.getStartUs());                                  // max(0, 0.2s - 0.75s)
        // Only 200ms of head extension was available: fade-in still centered on s0.
        assertPoint(a.getEnvelope().get(1), 200_000L + HALF_XFADE, 0.4f);

        BedSegment b = findByFile(plan, "/beds/b.wav");
        assertEquals(PAGE, b.getStartUs() + b.getDurationUs());            // min(page, e0 + CF/2)
        assertEquals(55_500_000L - HALF_XFADE, b.getStartUs());

        BedSegment c = findByFile(plan, "/beds/c.wav");
        assertEquals(0L, c.getStartUs());                                  // clamped into the page
        assertEquals(PAGE, c.getDurationUs());
        assertPoint(c.getEnvelope().get(0), 0L, 0f);                       // clamped window still fades
        assertPoint(c.getEnvelope().get(c.getEnvelope().size() - 1), PAGE, 0f);
    }

    // (j) Finding 1: runs shorter than the fade geometry ---------------------

    /**
     * Finding 1: a 0.4 s mid-page window is shorter than the fade geometry, so
     * the fade-in and fade-out zones cross. The envelope must collapse to a
     * single apex at the midpoint of the two zones and fall back to EXACTLY 0
     * at durationUs — not squeeze the fade-out out of existence.
     */
    @Test
    public void plan_shortMidPageWindow_risesToSingleApexThenFallsToZero() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 30_000_000L, 30_400_000L)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(30_000_000L - HALF_XFADE, seg.getStartUs());          // 29_250_000
        assertEquals(1_900_000L, seg.getDurationUs());                     // 0.4s + 2 * 0.75s

        // Raw fadeInEndT = 1_500_000 > raw fadeOutStartT = 400_000 -> both
        // collapse to the midpoint m = 950_000: rise 0 -> 0.4 -> 0.
        assertEnvelope(seg,
                new long[]{0L, 950_000L, 1_900_000L},
                new float[]{0f, 0.4f, 0f});

        // Single apex strictly inside the segment; envelope actually reaches 0.
        List<GainPoint> env = seg.getEnvelope();
        assertTrue(env.get(1).getTUs() > 0 && env.get(1).getTUs() < seg.getDurationUs());
        assertEquals(0f, env.get(env.size() - 1).getGain(), 0f);
        assertPlanInvariants(plan, PAGE);
    }

    /**
     * Finding 1 regression: a short window ENDING AT THE PAGE TAIL (without
     * openAtEnd). The old collision bump collapsed the whole tail onto
     * durationUs — a zero-width "fade-out" that never audibly fades. The fixed
     * envelope keeps a real fade: apex strictly before durationUs, gain 0 at
     * durationUs.
     */
    @Test
    public void plan_shortWindowAtPageTail_stillFadesOutToZero() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 59_700_000L, PAGE)), PAGE);   // 0.3 s at the tail

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(59_700_000L - HALF_XFADE, seg.getStartUs());          // 58_950_000
        assertEquals(1_050_000L, seg.getDurationUs());                     // clamped at the page end

        // Raw fadeInEndT = 1_050_000 (capped at durationUs) > raw
        // fadeOutStartT = 300_000 -> midpoint apex m = 675_000.
        assertEnvelope(seg,
                new long[]{0L, 675_000L, 1_050_000L},
                new float[]{0f, 0.4f, 0f});

        // The bed audibly fades out: last point is (durationUs, 0) and the
        // apex sits strictly BEFORE it (non-zero fade-out width).
        List<GainPoint> env = seg.getEnvelope();
        assertEquals(0f, env.get(env.size() - 1).getGain(), 0f);
        assertTrue("fade-out must have real width",
                env.get(env.size() - 2).getTUs() < seg.getDurationUs());
        assertPlanInvariants(plan, PAGE);
    }

    // (k) Finding 2: only boundary windows decide the carry-over flags -------

    /**
     * Finding 2 regression: window A [50s, 60s) is openAtEnd and bounds the
     * run's end; window B [52s, 58s) is fully CONTAINED and closed. The old
     * code let B (last merged by iteration order) decide openAtEnd, wrongly
     * re-triggering the tail fade. The flag must come from A: tail fade SKIPPED,
     * the bed carries across the page boundary at full gain.
     */
    @Test
    public void plan_containedWindowNeverDecidesOpenAtEnd_tailFadeSkipped() {
        BedWindow a = new BedWindow("/beds/rain.wav", 40, 50_000_000L, PAGE, false, true);
        BedWindow b = new BedWindow("/beds/rain.wav", 40, 52_000_000L, 58_000_000L, false, false);

        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(a, b), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(50_000_000L - HALF_XFADE, seg.getStartUs());
        assertEquals(PAGE, seg.getStartUs() + seg.getDurationUs());   // no tail extension

        // Carried out across the page boundary: envelope ends at full gain.
        assertEnvelope(seg,
                new long[]{0L, BedSegmentPlanner.CROSSFADE_US, seg.getDurationUs()},
                new float[]{0f, 0.4f, 0.4f});
        assertPlanInvariants(plan, PAGE);

        // Input-order independent: the contained window never decides the flag.
        assertSamePlan(plan, BedSegmentPlanner.plan(Arrays.asList(b, a), PAGE));
    }

    // (l) Finding 3: fades absorb volume ramps -------------------------------

    /**
     * Finding 3 regression: a volume boundary INSIDE the fade-in zone used to
     * clamp both ramp points onto fadeInEndT (+1µs bump) — an instantaneous
     * 0.2 -> 0.8 click. Fixed: the boundary is folded into the fade-in, whose
     * target becomes the gain of the sub-span active AT fadeInEndT (0.8), and
     * no ramp points are emitted.
     */
    @Test
    public void plan_volumeBoundaryInsideFadeIn_foldedIntoFadeWithoutClick() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 20, 10_000_000L, 10_500_000L),
                window("/beds/rain.wav", 80, 10_500_000L, 20_000_000L)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        long segStart = 10_000_000L - HALF_XFADE;
        assertEquals(segStart, seg.getStartUs());
        assertEquals(11_500_000L, seg.getDurationUs());

        // Boundary at 10.5s (rel 1_250_000) < fadeInEndT (1_500_000): absorbed.
        // Fade-in target = gain of the sub-span active at fadeInEndT
        // (abs 10.75s lies in [10.5s, 20s) at volume 80) = 0.8.
        assertEnvelope(seg,
                new long[]{0L, BedSegmentPlanner.CROSSFADE_US, 10_000_000L, 11_500_000L},
                new float[]{0f, 0.8f, 0.8f, 0f});
        assertNoAudibleGainStep(seg.getEnvelope());   // the click regression
        assertPlanInvariants(plan, PAGE);
    }

    /**
     * Finding 3 (symmetric side): a volume boundary at/after fadeOutStartT is
     * folded into the fade-out, which then falls from the gain of the sub-span
     * active AT fadeOutStartT (the pre-boundary gain) — no clamped ramp click.
     */
    @Test
    public void plan_volumeBoundaryInsideFadeOut_foldedIntoFadeWithoutClick() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 80, 10_000_000L, 19_600_000L),
                window("/beds/rain.wav", 20, 19_600_000L, 20_000_000L)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(11_500_000L, seg.getDurationUs());

        // Boundary at 19.6s (rel 10_350_000) > fadeOutStartT (10_000_000):
        // absorbed; the fade-out starts from the PRE-boundary gain 0.8.
        assertEnvelope(seg,
                new long[]{0L, BedSegmentPlanner.CROSSFADE_US, 10_000_000L, 11_500_000L},
                new float[]{0f, 0.8f, 0.8f, 0f});
        assertNoAudibleGainStep(seg.getEnvelope());
        assertPlanInvariants(plan, PAGE);
    }

    /**
     * Finding 3(c): a boundary NEAR (but outside) the fade-in edge shrinks its
     * ramp symmetrically to fit between the fades instead of clamping one point
     * onto the fade edge asymmetrically — and never emits a sub-1ms gain step.
     */
    @Test
    public void plan_volumeBoundaryNearFadeIn_rampShrinksSymmetrically() {
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 20, 10_000_000L, 10_850_000L),
                window("/beds/rain.wav", 80, 10_850_000L, 20_000_000L)), PAGE);

        assertEquals(1, plan.size());
        BedSegment seg = plan.get(0);
        assertEquals(11_500_000L, seg.getDurationUs());

        // Boundary rel 1_600_000, only 100_000 past fadeInEndT (1_500_000):
        // the ramp shrinks to ±100_000 around the boundary. The ramp start
        // coincides with the fade-in end and is bumped +1µs (same gain — not
        // a step).
        assertEnvelope(seg,
                new long[]{0L, 1_500_000L, 1_500_001L, 1_700_000L, 10_000_000L, 11_500_000L},
                new float[]{0f, 0.2f, 0.2f, 0.8f, 0.8f, 0f});
        assertNoAudibleGainStep(seg.getEnvelope());
        assertPlanInvariants(plan, PAGE);
    }
}
