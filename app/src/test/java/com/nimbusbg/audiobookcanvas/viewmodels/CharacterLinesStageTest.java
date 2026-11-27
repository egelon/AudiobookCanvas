package com.nimbusbg.audiobookcanvas.viewmodels;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator;
import com.nimbusbg.audiobookcanvas.viewmodels.CharacterLinesViewModel.GenerationStage;

import org.junit.Test;

/**
 * The review screen's stage label follows the scene job's PHASE
 * ({@link CharacterLinesViewModel#stageFor}), not a fixed point of its progress: a job that
 * generates its sounds first is still creating sounds at 15% and still voicing lines at 55%.
 */
public class CharacterLinesStageTest
{
    @Test
    public void eachPhaseOfTheJob_hasItsOwnStage()
    {
        assertEquals(GenerationStage.CREATING_SOUNDS, CharacterLinesViewModel.stageFor(SceneAudioOrchestrator.Phase.SOUNDS));
        assertEquals(GenerationStage.GENERATING_LINES, CharacterLinesViewModel.stageFor(SceneAudioOrchestrator.Phase.VOICES));
        assertEquals(GenerationStage.BAKING_AUDIO, CharacterLinesViewModel.stageFor(SceneAudioOrchestrator.Phase.MIXING));
        assertEquals("a phase was added without a stage", 3, SceneAudioOrchestrator.Phase.values().length);
    }
}
