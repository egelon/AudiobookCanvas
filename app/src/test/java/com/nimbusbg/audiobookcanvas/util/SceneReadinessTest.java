package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Pure-JVM unit tests for {@link SceneReadiness#readySceneIds(List, List)}.
 *
 * <p>No Robolectric / Android — runs in {@code test/} without a device. The contract
 * under test: a scene id is returned iff at least one block overlaps the scene's
 * half-open byte span AND every overlapping block has finished extraction
 * ({@code NOT_REVIEWED} or {@code REVIEWED}); zero-width block spans (the legacy
 * {@code start == end == 0} defaults) never overlap; null/empty inputs yield an
 * empty set.
 */
public class SceneReadinessTest {

    // ---------------------------------------------------------------- helpers

    private static Scene scene(int id, long start, long end) {
        Scene s = new Scene(1, 1, start, end);
        s.setId(id);
        return s;
    }

    private static TextBlock block(long start, long end, BlockState state) {
        TextBlock b = new TextBlock(1, "out", "some text");
        b.setStartOffset(start);
        b.setEndOffset(end);
        b.setState(state);
        return b;
    }

    // -------------------------------------------------------- degenerate input

    @Test
    public void nullScenes_returnsEmptySet() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                null, Collections.singletonList(block(0, 100, BlockState.NOT_REVIEWED)));
        assertNotNull(ready);
        assertTrue(ready.isEmpty());
    }

    @Test
    public void nullBlocks_returnsEmptySet() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(1, 0, 100)), null);
        assertNotNull(ready);
        assertTrue(ready.isEmpty());
    }

    @Test
    public void emptyScenes_returnsEmptySet() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                new ArrayList<Scene>(),
                Collections.singletonList(block(0, 100, BlockState.NOT_REVIEWED)));
        assertNotNull(ready);
        assertTrue(ready.isEmpty());
    }

    @Test
    public void emptyBlocks_returnsEmptySet() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(1, 0, 100)), new ArrayList<TextBlock>());
        assertNotNull(ready);
        assertTrue(ready.isEmpty());
    }

    // -------------------------------------------------------- single-block scenes

    @Test
    public void sceneCoveredByOneDoneBlock_isReady() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(7, 10, 50)),
                Collections.singletonList(block(0, 100, BlockState.NOT_REVIEWED)));
        assertEquals(Collections.singleton(7), ready);
    }

    @Test
    public void reviewedBlock_countsAsDone() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(3, 0, 40)),
                Collections.singletonList(block(0, 40, BlockState.REVIEWED)));
        assertEquals(Collections.singleton(3), ready);
    }

    @Test
    public void waitingBlock_makesSceneNotReady() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(1, 0, 40)),
                Collections.singletonList(block(0, 40, BlockState.WAITING_RESPONSE)));
        assertTrue(ready.isEmpty());
    }

    @Test
    public void notRequestedBlock_makesSceneNotReady() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(1, 0, 40)),
                Collections.singletonList(block(0, 40, BlockState.NOT_REQUESTED)));
        assertTrue(ready.isEmpty());
    }

    @Test
    public void errorBlock_makesSceneNotReady() {
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(1, 0, 40)),
                Collections.singletonList(block(0, 40, BlockState.ERROR)));
        assertTrue(ready.isEmpty());
    }

    // ------------------------------------------------- scenes straddling blocks

    @Test
    public void sceneStraddlingTwoBlocks_oneWaiting_isNotReady() {
        // Scene [50, 150) overlaps block A [0, 100) (done) and block B [100, 200) (waiting).
        List<TextBlock> blocks = Arrays.asList(
                block(0, 100, BlockState.NOT_REVIEWED),
                block(100, 200, BlockState.WAITING_RESPONSE));
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(5, 50, 150)), blocks);
        assertTrue(ready.isEmpty());
    }

    @Test
    public void sceneStraddlingTwoBlocks_bothDone_isReady() {
        List<TextBlock> blocks = Arrays.asList(
                block(0, 100, BlockState.NOT_REVIEWED),
                block(100, 200, BlockState.REVIEWED));
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(5, 50, 150)), blocks);
        assertEquals(Collections.singleton(5), ready);
    }

    @Test
    public void sceneStraddlingTwoBlocks_oneError_isNotReady() {
        List<TextBlock> blocks = Arrays.asList(
                block(0, 100, BlockState.REVIEWED),
                block(100, 200, BlockState.ERROR));
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(5, 50, 150)), blocks);
        assertTrue(ready.isEmpty());
    }

    // -------------------------------------------------------- overlap geometry

    @Test
    public void sceneWithNoOverlappingBlocks_isNotReady() {
        // Blocks cover [0, 50); the scene lives at [60, 90) — nothing extracted for it.
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(2, 60, 90)),
                Collections.singletonList(block(0, 50, BlockState.REVIEWED)));
        assertTrue(ready.isEmpty());
    }

    @Test
    public void touchingSpans_doNotOverlap() {
        // Half-open spans: block [0, 60) and scene [60, 90) merely touch — no overlap,
        // so the scene has no coverage and is not ready.
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(2, 60, 90)),
                Collections.singletonList(block(0, 60, BlockState.NOT_REVIEWED)));
        assertTrue(ready.isEmpty());
    }

    @Test
    public void zeroWidthLegacyBlock_neverOverlaps() {
        // Legacy rows default start == end == 0. A scene starting at 0 must not treat
        // that zero-width span as coverage.
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(1, 0, 100)),
                Collections.singletonList(block(0, 0, BlockState.REVIEWED)));
        assertTrue(ready.isEmpty());
    }

    @Test
    public void zeroWidthBlockInsideScene_isIgnoredEitherWay() {
        // A zero-width span strictly inside the scene must neither grant coverage nor
        // veto readiness: [50, 50) waiting is invisible; the real block decides.
        List<TextBlock> blocks = Arrays.asList(
                block(50, 50, BlockState.WAITING_RESPONSE),
                block(0, 100, BlockState.NOT_REVIEWED));
        Set<Integer> ready = SceneReadiness.readySceneIds(
                Collections.singletonList(scene(9, 0, 100)), blocks);
        assertEquals(Collections.singleton(9), ready);
    }

    // ------------------------------------------------------------ multi-scene

    @Test
    public void mixedScenes_onlyFullyCoveredDoneOnesAreReady() {
        // Block layout: A [0,100) done, B [100,200) waiting, C [200,300) done.
        // Scene 1 [0,100)   → only A        → ready
        // Scene 2 [80,120)  → A + B         → not ready (B waiting)
        // Scene 3 [200,300) → only C        → ready
        // Scene 4 [300,400) → no coverage   → not ready
        List<TextBlock> blocks = Arrays.asList(
                block(0, 100, BlockState.NOT_REVIEWED),
                block(100, 200, BlockState.WAITING_RESPONSE),
                block(200, 300, BlockState.REVIEWED));
        List<Scene> scenes = Arrays.asList(
                scene(1, 0, 100), scene(2, 80, 120), scene(3, 200, 300), scene(4, 300, 400));

        Set<Integer> ready = SceneReadiness.readySceneIds(scenes, blocks);

        assertEquals(2, ready.size());
        assertTrue(ready.contains(1));
        assertTrue(ready.contains(3));
        assertFalse(ready.contains(2));
        assertFalse(ready.contains(4));
    }
}
