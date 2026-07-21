package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM unit tests for {@link SceneTiler#repair(List, long)}.
 *
 * <p>No Robolectric / Android — runs in {@code test/} without a device. The contract under
 * test: given arbitrary scene spans (overlapping, gappy, out of range, inverted, zero-width),
 * {@code repair} returns a deterministic exact tiling of {@code [0, bookLength)}:
 * <ul>
 *   <li>ordered by start; first starts at 0; last ends at {@code bookLength},</li>
 *   <li>every adjacent pair touches exactly ({@code prev.end == next.start}),</li>
 *   <li>every scene has positive width,</li>
 *   <li>overlaps resolve in favor of the LATER scene's start; gaps are filled by the EARLIER
 *       scene lingering forward,</li>
 *   <li>the pass is idempotent.</li>
 * </ul>
 * Every non-degenerate test asserts the full tiling post-condition via
 * {@link #assertTiling(List, long)}.
 */
public class SceneTilerTest {

    // ---------------------------------------------------------------- helpers

    private static Scene scene(long start, long end) {
        return new Scene(1, 1, start, end);
    }

    private static Scene scene(int id, long start, long end) {
        Scene s = scene(start, end);
        s.setId(id);
        return s;
    }

    /** The rule-6 post-condition, asserted by every test that expects a non-empty tiling. */
    private static void assertTiling(List<Scene> result, long bookLength) {
        assertNotNull("repair must never return null", result);
        assertFalse("a positive-length book with scenes must yield a non-empty tiling",
                result.isEmpty());
        assertEquals("first scene must start at 0",
                0L, result.get(0).getStartOffset());
        assertEquals("last scene must end at bookLength",
                bookLength, result.get(result.size() - 1).getEndOffset());
        for (int i = 0; i < result.size(); i++) {
            Scene s = result.get(i);
            assertTrue("scene " + i + " must have positive width: ["
                            + s.getStartOffset() + ", " + s.getEndOffset() + ")",
                    s.getEndOffset() > s.getStartOffset());
            if (i > 0) {
                assertEquals("adjacent scenes " + (i - 1) + "/" + i + " must touch exactly",
                        result.get(i - 1).getEndOffset(), s.getStartOffset());
            }
        }
    }

    /** Asserts the result is exactly the given {start, end} spans, in order. */
    private static void assertSpans(List<Scene> result, long[]... expected) {
        assertEquals("tiling size", expected.length, result.size());
        for (int i = 0; i < expected.length; i++) {
            assertEquals("scene " + i + " start", expected[i][0], result.get(i).getStartOffset());
            assertEquals("scene " + i + " end", expected[i][1], result.get(i).getEndOffset());
        }
    }

    // -------------------------------------------------- rule 1: degenerate input

    @Test
    public void nullScenes_returnsEmptyList() {
        List<Scene> result = SceneTiler.repair(null, 100);
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    public void emptyScenes_returnsEmptyList() {
        List<Scene> result = SceneTiler.repair(new ArrayList<Scene>(), 100);
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    public void zeroBookLength_returnsEmptyList() {
        List<Scene> result = SceneTiler.repair(
                Collections.singletonList(scene(0, 10)), 0);
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    public void negativeBookLength_returnsEmptyList() {
        List<Scene> result = SceneTiler.repair(
                Collections.singletonList(scene(0, 10)), -5);
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    // ------------------------------------------------------- single-scene cases

    @Test
    public void singleZeroWidthScene_isStretchedToWholeBook() {
        // A scene "covering nothing" is rescued by gap filling (rule 5 runs before the
        // zero-width drop of rule 6): leading gap pulls start to 0, trailing gap pushes
        // end to bookLength.
        List<Scene> result = SceneTiler.repair(
                Collections.singletonList(scene(5, 5)), 100);
        assertTiling(result, 100);
        assertSpans(result, new long[]{0, 100});
    }

    @Test
    public void singlePartialScene_isStretchedToWholeBook() {
        List<Scene> result = SceneTiler.repair(
                Collections.singletonList(scene(10, 20)), 50);
        assertTiling(result, 50);
        assertSpans(result, new long[]{0, 50});
    }

    // -------------------------------------------- passthrough and idempotence

    @Test
    public void exactTiling_passesThroughUnchanged() {
        List<Scene> input = Arrays.asList(scene(0, 10), scene(10, 25), scene(25, 40));
        List<Scene> result = SceneTiler.repair(input, 40);
        assertTiling(result, 40);
        assertSpans(result, new long[]{0, 10}, new long[]{10, 25}, new long[]{25, 40});
    }

    @Test
    public void repair_isIdempotent() {
        List<Scene> once = SceneTiler.repair(new ArrayList<>(Arrays.asList(
                scene(1, 5, 30), scene(2, 20, 60), scene(3, 80, 90))), 100);
        assertTiling(once, 100);

        long[][] firstPass = new long[once.size()][2];
        for (int i = 0; i < once.size(); i++) {
            firstPass[i][0] = once.get(i).getStartOffset();
            firstPass[i][1] = once.get(i).getEndOffset();
        }

        List<Scene> twice = SceneTiler.repair(once, 100);
        assertTiling(twice, 100);
        assertSpans(twice, firstPass);
    }

    @Test
    public void adjacentExactTouchScenes_areNotModified() {
        // prev.end == next.start is neither an overlap nor a gap — boundaries stay put.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 7), scene(7, 7 + 13), scene(20, 33)), 33);
        assertTiling(result, 33);
        assertSpans(result, new long[]{0, 7}, new long[]{7, 20}, new long[]{20, 33});
    }

    // ------------------------------------------------------- rule 4: overlaps

    @Test
    public void overlappingPair_laterSceneWinsItsStart() {
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 20), scene(10, 30)), 30);
        assertTiling(result, 30);
        assertSpans(result, new long[]{0, 10}, new long[]{10, 30});
    }

    @Test
    public void containedScene_splitsOuter_andLingersToNextScene() {
        // B [40,60) lies strictly inside A [0,100). The later start wins: A is truncated to
        // [0,40). A's tail after B is NOT restored — B's mood lingers (rule 5) until the next
        // scene D starts at 80. Result: A [0,40), B [40,80), D [80,100). B is NOT dropped.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 100), scene(40, 60), scene(80, 100)), 100);
        assertTiling(result, 100);
        assertSpans(result, new long[]{0, 40}, new long[]{40, 80}, new long[]{80, 100});
    }

    @Test
    public void containedScene_withNothingAfter_lingersToBookEnd() {
        // Same containment, no following scene: the inner scene inherits everything up to
        // bookLength via the trailing-gap rule.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 100), scene(40, 60)), 100);
        assertTiling(result, 100);
        assertSpans(result, new long[]{0, 40}, new long[]{40, 100});
    }

    @Test
    public void containedSceneSharingStart_shorterEarlierSceneIsDropped() {
        // [10,30) and [10,50) share a start; sort order puts the shorter span first
        // (end tie-break). The later [10,50) wins the start boundary, truncating [10,30)
        // to zero width — swallowed, so dropped.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 10), scene(10, 30), scene(10, 50)), 60);
        assertTiling(result, 60);
        assertSpans(result, new long[]{0, 10}, new long[]{10, 60});
    }

    @Test
    public void identicalSpans_tieBreakById_higherIdSurvives() {
        // Two byte-identical spans: sort tie-breaks by id, so the lower id sorts earlier,
        // gets truncated to zero width by the later one, and is dropped. Deterministic.
        Scene lowId = scene(1, 10, 20);
        Scene highId = scene(2, 10, 20);
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(3, 0, 10), highId, lowId), 20);
        assertTiling(result, 20);
        assertSpans(result, new long[]{0, 10}, new long[]{10, 20});
        assertSame("the higher-id duplicate must be the survivor", highId, result.get(1));
    }

    @Test
    public void cascadingOverlap_truncationSkipsOverDroppedScene() {
        // [5,60) overlaps [5,50), truncating it to zero width (dropped); the truncation then
        // cascades to [0,100), already cut to [0,5) by [5,50). Trailing gap extends the
        // survivor to bookLength.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 100), scene(5, 50), scene(5, 60)), 100);
        assertTiling(result, 100);
        assertSpans(result, new long[]{0, 5}, new long[]{5, 100});
    }

    @Test
    public void nestedContainment_eachLaterStartWins() {
        // [10,20) cuts [0,100) to [0,10); [15,90) then cuts [10,20) to [10,15);
        // the innermost survivor lingers to bookLength.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 100), scene(10, 20), scene(15, 90)), 100);
        assertTiling(result, 100);
        assertSpans(result, new long[]{0, 10}, new long[]{10, 15}, new long[]{15, 100});
    }

    // ------------------------------------------------ rule 3: out-of-range spans

    @Test
    public void outOfRangeSpans_areClamped() {
        // [-10,5) clamps to [0,5); [30,100) clamps to [30,40); the middle gap is filled by
        // the earlier scene lingering forward.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(-10, 5), scene(30, 100)), 40);
        assertTiling(result, 40);
        assertSpans(result, new long[]{0, 30}, new long[]{30, 40});
    }

    @Test
    public void sceneEntirelyBeyondBook_collapsesAndIsDropped() {
        // [50,60) with bookLength 40 clamps to the zero-width [40,40); after the earlier
        // scene lingers up to 40 it stays zero-width and is dropped.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 30), scene(50, 60)), 40);
        assertTiling(result, 40);
        assertSpans(result, new long[]{0, 40});
    }

    @Test
    public void invertedSpan_isNormalizedToItsStart() {
        // [30,10) (end < start) normalizes to the zero-width [30,30); the trailing-gap rule
        // then rescues it by extending it to bookLength.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 30), scene(30, 10)), 50);
        assertTiling(result, 50);
        assertSpans(result, new long[]{0, 30}, new long[]{30, 50});
    }

    // ------------------------------------------------------------ rule 5: gaps

    @Test
    public void leadingMiddleAndTrailingGaps_areAllFilled() {
        // Leading gap [0,10): first scene's start snaps back to 0.
        // Middle gap [20,30): the earlier scene's end extends forward (mood lingers).
        // Trailing gap [40,60): last scene's end extends to bookLength.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(10, 20), scene(30, 40)), 60);
        assertTiling(result, 60);
        assertSpans(result, new long[]{0, 30}, new long[]{30, 60});
    }

    // ------------------------------------------------- rule 6: zero-width input

    @Test
    public void zeroWidthSceneBetweenTouchingNeighbours_isDropped() {
        // [10,10) sits exactly at the join of [0,10) and [10,20): no gap can rescue it,
        // so it stays zero-width and is dropped without disturbing the tiling.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 10), scene(10, 10), scene(10, 20)), 20);
        assertTiling(result, 20);
        assertSpans(result, new long[]{0, 10}, new long[]{10, 20});
    }

    @Test
    public void zeroWidthSceneWithRoomAfterIt_isRescuedByGapFill() {
        // [15,15) is zero-width but the next scene starts at 20: gap filling extends it to
        // [15,20), so it survives with positive width.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(0, 15), scene(15, 15), scene(20, 30)), 30);
        assertTiling(result, 30);
        assertSpans(result, new long[]{0, 15}, new long[]{15, 20}, new long[]{20, 30});
    }

    @Test
    public void onlyZeroWidthScenes_stillProduceAFullTiling() {
        // Two zero-width scenes at the same offset: the first is pulled back to 0, the second
        // pushed out to bookLength — nothing is lost, the whole book stays covered.
        List<Scene> result = SceneTiler.repair(
                Arrays.asList(scene(5, 5), scene(5, 5)), 10);
        assertTiling(result, 10);
        assertSpans(result, new long[]{0, 5}, new long[]{5, 10});
    }

    // ------------------------------------------------------------ miscellaneous

    @Test
    public void inputListOrder_isNotReordered() {
        // repair sorts a copy; the caller's list keeps its element order (offsets may mutate).
        Scene late = scene(30, 40);
        Scene early = scene(0, 10);
        List<Scene> input = new ArrayList<>(Arrays.asList(late, early));
        List<Scene> result = SceneTiler.repair(input, 40);
        assertTiling(result, 40);
        assertSame(late, input.get(0));
        assertSame(early, input.get(1));
    }
}
