package com.nimbusbg.audiobookcanvas.util;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure derivation of per-scene review readiness from extraction-chunk progress
 * ("store user intent, derive pipeline status" — 2026-07-04 scene-anchored plan, Phase 3).
 *
 * <p>A scene is READY for review when every extraction chunk ({@link TextBlock}) that
 * overlaps its half-open UTF-8 byte span {@code [startOffset, endOffset)} has finished
 * processing — i.e. its {@link BlockState} is {@code NOT_REVIEWED} or {@code REVIEWED}.
 * A scene with no overlapping blocks at all is NOT ready (nothing has been extracted
 * for it yet). The user's REVIEWED decision itself lives on {@code scene.state}; this
 * class only derives the pipeline side.
 *
 * <p>Deterministic, no Android dependencies — unit-tested pure on the JVM.
 */
public final class SceneReadiness {

    private SceneReadiness() {
        // static utility
    }

    /**
     * Ids of every scene whose byte span is fully covered by finished extraction chunks.
     *
     * <p>A scene id is included iff (a) at least ONE block overlaps its half-open span
     * {@code [startOffset, endOffset)} AND (b) EVERY overlapping block's state is
     * {@code NOT_REVIEWED} or {@code REVIEWED}. {@code WAITING_RESPONSE},
     * {@code NOT_REQUESTED} and {@code ERROR} make the scene not-ready.
     *
     * <p>Overlap is {@code block.start < scene.end && block.end > scene.start} on byte
     * offsets, except that a zero-width block span ({@code end <= start} — notably the
     * legacy {@code start == end == 0} column defaults) never overlaps anything.
     *
     * @param scenes the project's scenes (null/empty tolerated)
     * @param blocks the project's extraction chunks (null/empty tolerated)
     * @return the ready scene ids; empty set for null/empty inputs, never null
     */
    public static Set<Integer> readySceneIds(List<Scene> scenes, List<TextBlock> blocks) {
        Set<Integer> ready = new HashSet<>();
        if (scenes == null || scenes.isEmpty() || blocks == null || blocks.isEmpty()) {
            return ready;
        }
        for (Scene scene : scenes) {
            if (scene == null) {
                continue;
            }
            boolean anyOverlap = false;
            boolean allDone = true;
            for (TextBlock block : blocks) {
                if (block == null || !overlaps(block, scene)) {
                    continue;
                }
                anyOverlap = true;
                if (!isDone(block.getState())) {
                    allDone = false;
                    break;
                }
            }
            if (anyOverlap && allDone) {
                ready.add(scene.getId());
            }
        }
        return ready;
    }

    /**
     * Half-open byte-span overlap; a zero-width (or inverted) block span never overlaps —
     * legacy rows default {@code start_offset == end_offset == 0} and must not spuriously
     * cover scenes starting at 0.
     */
    private static boolean overlaps(TextBlock block, Scene scene) {
        if (block.getEndOffset() <= block.getStartOffset()) {
            return false;
        }
        return block.getStartOffset() < scene.getEndOffset()
                && block.getEndOffset() > scene.getStartOffset();
    }

    /** Extraction finished for this chunk: the model responded and the result was persisted. */
    private static boolean isDone(BlockState state) {
        return state == BlockState.NOT_REVIEWED || state == BlockState.REVIEWED;
    }
}
