package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Pure-JVM unit test for {@link SceneRepository#buildSceneUid(int, String, String)}
 * (soundscape task 08). The uid is constructed app-side and must be stable + safe
 * for use as a deterministic identifier.
 *
 * Sanitization rule under test: the assembled
 * {@code "scene_" + id + "_" + primary + "_" + secondary} string is lowercased and
 * every run of non-alphanumeric characters is collapsed to a single {@code "_"}.
 */
public class SceneUidTest {

    @Test
    public void buildsLowercaseUnderscoredUid() {
        assertEquals("scene_7_epic_combat_high_tension",
                SceneRepository.buildSceneUid(7, "Epic Combat", "High Tension"));
    }

    @Test
    public void collapsesRunsOfNonAlphanumericsToSingleUnderscore() {
        assertEquals("scene_1_a_b_c_d",
                SceneRepository.buildSceneUid(1, "a--b", "c!@d"));
    }

    @Test
    public void alreadyCleanInputIsUnchanged() {
        assertEquals("scene_3_calm_tender",
                SceneRepository.buildSceneUid(3, "calm", "tender"));
    }

    @Test
    public void mixedCaseAndPunctuationNormalize() {
        assertEquals("scene_42_dread_grief",
                SceneRepository.buildSceneUid(42, "Dread", "Grief"));
    }
}
