package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM unit test for {@link LlmSceneAnalyzer#carryForward}.
 *
 * <p>A scene may span a chunk boundary. The last scene of a chunk flags
 * {@code open_at_end=true} when it continues past the chunk; the first scene of the
 * NEXT chunk flags {@code continues_open=true} when it resumes that carried-over open
 * scene. The carry-forward MERGE RULE: when both flags agree, the next chunk's first
 * scene is EXTENDED backward to the open scene's start (one merged scene
 * {@code [openScene.start, firstScene.end]}, V-A averaged, descriptions merged) rather
 * than emitting two separate scenes. Otherwise the scenes stay distinct.
 */
public class CarryForwardTest {

    private static LlmSceneAnalyzer.ParsedScene scene(long start, long end, double v, double a,
                                                      boolean continuesOpen, boolean openAtEnd) {
        return new LlmSceneAnalyzer.ParsedScene(
                new SceneDraft(start, end, v, a, "d"), continuesOpen, openAtEnd);
    }

    @Test
    public void mergesOpenSceneAcrossChunkBoundaryIntoOneScene() {
        // Chunk 1: a single scene that continues past the chunk end.
        LlmSceneAnalyzer.CarryResult c1 = LlmSceneAnalyzer.carryForward(
                null, Collections.singletonList(scene(10, 20, 0.4, 0.6, false, true)));
        assertEquals("chunk1 persists its one scene", 1, c1.toPersist.size());
        assertNotNull("chunk1 leaves an open scene for the next chunk", c1.openScene);
        assertEquals(10L, c1.openScene.startOffset);
        assertEquals(20L, c1.openScene.endOffset);

        // Chunk 2: first scene resumes the open scene -> merged into ONE scene.
        LlmSceneAnalyzer.CarryResult c2 = LlmSceneAnalyzer.carryForward(
                c1.openScene, Collections.singletonList(scene(20, 35, 0.2, 0.8, true, false)));
        assertEquals("merged, not two scenes", 1, c2.toPersist.size());
        SceneDraft merged = c2.toPersist.get(0);
        assertEquals("merged scene starts at the open scene's start", 10L, merged.getStartOffset());
        assertEquals("merged scene ends at chunk2's first-scene end", 35L, merged.getEndOffset());
        assertEquals("V-A averaged", (0.4 + 0.2) / 2.0, merged.getValence(), 1e-9);
        assertEquals("V-A averaged", (0.6 + 0.8) / 2.0, merged.getArousal(), 1e-9);
        assertNull("nothing carried past chunk2 (open_at_end=false)", c2.openScene);
    }

    @Test
    public void nonContinuingFirstSceneStaysDistinct() {
        LlmSceneAnalyzer.CarryResult c1 = LlmSceneAnalyzer.carryForward(
                null, Collections.singletonList(scene(10, 20, 0.4, 0.6, false, true)));

        // Chunk 2's first scene does NOT continue the open scene -> separate scene.
        LlmSceneAnalyzer.CarryResult c2 = LlmSceneAnalyzer.carryForward(
                c1.openScene, Collections.singletonList(scene(20, 35, 0.2, 0.8, false, false)));
        assertEquals(1, c2.toPersist.size());
        SceneDraft d = c2.toPersist.get(0);
        assertEquals("kept its own start, NOT merged back to the open scene", 20L, d.getStartOffset());
        assertEquals(35L, d.getEndOffset());
        // Combined with chunk1's already-persisted scene, that is two distinct scenes.
        assertNull(c2.openScene);
    }

    @Test
    public void emptyChunkKeepsCarryingTheOpenScene() {
        LlmSceneAnalyzer.OpenScene open = new LlmSceneAnalyzer.OpenScene();
        open.startOffset = 5;
        open.endOffset = 9;
        LlmSceneAnalyzer.CarryResult c =
                LlmSceneAnalyzer.carryForward(open, Collections.<LlmSceneAnalyzer.ParsedScene>emptyList());
        assertEquals("no new scenes to persist", 0, c.toPersist.size());
        assertNotNull("open scene survives an empty chunk", c.openScene);
        assertEquals(5L, c.openScene.startOffset);
    }
}
