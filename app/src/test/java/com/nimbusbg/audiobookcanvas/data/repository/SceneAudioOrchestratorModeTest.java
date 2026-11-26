package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import org.junit.Test;

import java.util.EnumSet;

/** Pure statics only — the orchestrator itself is a heavy Application singleton. */
public class SceneAudioOrchestratorModeTest
{
    @Test
    public void synthesisProgressCountsFinishedPiecesOfTheCurrentLine()
    {
        // Synthesis is the first half of a scene job; 4 lines → each line is 1/8.
        assertEquals(0.0, SceneAudioOrchestrator.synthesisProgress(0, 0, 3, 4), 1e-9);
        assertEquals(0.5 * (1 + 2.0 / 3) / 4, SceneAudioOrchestrator.synthesisProgress(1, 2, 3, 4), 1e-9);
        assertEquals(0.5 * 2 / 4, SceneAudioOrchestrator.synthesisProgress(1, 3, 3, 4), 1e-9);
        assertEquals(0.5, SceneAudioOrchestrator.synthesisProgress(4, 0, 1, 4), 1e-9);
    }

    @Test
    public void wholeLineProgressMatchesThePerLineFormulaEveryEngineUses()
    {
        // Android / Supertonic / OpenAI report only whole lines (0 of 1 pieces in flight):
        // the bar must advance exactly as before, 0.5 * done / total.
        for (int total = 1; total <= 7; total++)
        {
            for (int done = 0; done <= total; done++)
            {
                assertEquals(0.5 * done / total, SceneAudioOrchestrator.synthesisProgress(done, 0, 1, total), 1e-12);
            }
        }
    }

    @Test
    public void synthesisProgressNeverExceedsHalfOrDividesByZero()
    {
        assertEquals(0.5, SceneAudioOrchestrator.synthesisProgress(4, 5, 3, 4), 1e-9);
        assertEquals(0.0, SceneAudioOrchestrator.synthesisProgress(0, 1, 0, 0), 1e-9);
    }

    @Test
    public void kittenFallsBackWhenNotReady()
    {
        assertEquals(VoiceMode.ON_DEVICE, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.KITTEN, true, false));
        assertEquals(VoiceMode.KITTEN, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.KITTEN, false, true));
    }

    @Test
    public void otherModesResolveAsBefore()
    {
        assertEquals(VoiceMode.ON_DEVICE, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.LOCAL_NEURAL, false, true));
        assertEquals(VoiceMode.LOCAL_NEURAL, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.LOCAL_NEURAL, true, false));
        assertEquals(VoiceMode.OPENAI, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.OPENAI, false, false));
        assertEquals(VoiceMode.ON_DEVICE, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.ON_DEVICE, false, false));
    }

    @Test
    public void kittenClipKeyDiffersFromOtherModes()
    {
        assertNotEquals(SceneAudioOrchestrator.clipModeKey(VoiceMode.KITTEN), SceneAudioOrchestrator.clipModeKey(VoiceMode.LOCAL_NEURAL));
        assertEquals("kitten-tts-2/" + KittenModelRepository.DECODER_SHA256.substring(0, 12) + "/seed42/t8/c380/g120",
                KittenTtsRepository.CLIP_KEY);
        assertEquals("KITTEN/" + KittenTtsRepository.CLIP_KEY, SceneAudioOrchestrator.clipModeKey(VoiceMode.KITTEN));
    }

    @Test
    public void kittenGetsMoodAndPerformanceUntranslated()
    {
        CharacterLine l = new CharacterLine(1, "Anna", "I suppose so.");
        l.setEmotion("weary");
        l.setMood("sad");
        l.setPerformance("I suppose <sigh> so.");
        SceneAudioOrchestrator.SpokenInput in =
                SceneAudioOrchestrator.renderFor(VoiceMode.KITTEN, l, "I suppose so.", false);
        assertEquals("[sad] I suppose <sigh> so.", in.text);
        assertNull(in.instructions);
        SceneAudioOrchestrator.SpokenInput tr =
                SceneAudioOrchestrator.renderFor(VoiceMode.KITTEN, l, "Ich denke schon.", true);
        assertEquals("[sad] Ich denke schon.", tr.text);
        assertNull(tr.instructions);
    }

    @Test
    public void gcKeepsPreferredEngineClipsWhenAJobFallsBack()
    {
        // KITTEN / LOCAL_NEURAL fell back to the Android engine for this job: both stay live.
        assertEquals(EnumSet.of(VoiceMode.KITTEN, VoiceMode.ON_DEVICE),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.KITTEN,
                        SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.KITTEN, false, false)));
        assertEquals(EnumSet.of(VoiceMode.LOCAL_NEURAL, VoiceMode.ON_DEVICE),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.LOCAL_NEURAL,
                        SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.LOCAL_NEURAL, false, false)));
        assertTrue(SceneAudioOrchestrator.gcLiveModes(VoiceMode.KITTEN, VoiceMode.ON_DEVICE)
                .contains(VoiceMode.KITTEN));
    }

    @Test
    public void gcLiveModesIsJustTheModeWhenNoFallback()
    {
        assertEquals(EnumSet.of(VoiceMode.KITTEN),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.KITTEN, VoiceMode.KITTEN));
        assertEquals(EnumSet.of(VoiceMode.OPENAI),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.OPENAI, VoiceMode.OPENAI));
    }
}
