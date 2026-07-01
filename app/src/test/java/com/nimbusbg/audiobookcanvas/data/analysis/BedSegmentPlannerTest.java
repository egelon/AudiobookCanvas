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
 * gains in {@code [0, 1]}) and that segments never leave the page.</p>
 */
public class BedSegmentPlannerTest {

    private static final long PAGE = 60_000_000L;                                  // 60 s page
    private static final long HALF_XFADE = BedSegmentPlanner.CROSSFADE_US / 2;     // 750 ms
    private static final long RAMP_HALF = BedSegmentPlanner.VOLUME_RAMP_US / 2;    // 250 ms
    private static final float DELTA = 1e-6f;

    private static BedWindow window(String file, int volume, long startUs, long endUs) {
        return new BedWindow(file, volume, startUs, endUs, false, false);
    }

    private static void assertPoint(GainPoint p, long expectedTUs, float expectedGain) {
        assertEquals(expectedTUs, p.getTUs());
        assertEquals(expectedGain, p.getGain(), DELTA);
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

    @Test
    public void plan_sameFileGapBeyondEpsilon_yieldsTwoSegments() {
        long secondStart = 10_000_000L + BedSegmentPlanner.MERGE_EPSILON_US + 1;
        List<BedSegment> plan = BedSegmentPlanner.plan(Arrays.asList(
                window("/beds/rain.wav", 40, 5_000_000L, 10_000_000L),
                window("/beds/rain.wav", 40, secondStart, 15_000_000L)), PAGE);

        assertEquals(2, plan.size());
        assertEquals("/beds/rain.wav", plan.get(0).getSourceFilePath());
        assertEquals("/beds/rain.wav", plan.get(1).getSourceFilePath());
        assertEquals(5_000_000L - HALF_XFADE, plan.get(0).getStartUs());
        assertEquals(secondStart - HALF_XFADE, plan.get(1).getStartUs());
        assertEquals(4, plan.get(0).getEnvelope().size());   // each with its own fade pair
        assertEquals(4, plan.get(1).getEnvelope().size());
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
}
