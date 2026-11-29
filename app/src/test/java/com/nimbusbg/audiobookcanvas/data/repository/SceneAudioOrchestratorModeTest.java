package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SoundCue;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.Phase;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.SceneStatus;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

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

    // ---- sound source ------------------------------------------------------------------------

    @Test
    public void generationNeedsTheSwitchTheChoiceTheDeviceAndTheModel()
    {
        assertTrue(SceneAudioOrchestrator.resolveUseGeneration(true, true, true, true));
        assertFalse("soundscape off", SceneAudioOrchestrator.resolveUseGeneration(false, true, true, true));
        assertFalse("packs chosen", SceneAudioOrchestrator.resolveUseGeneration(true, false, true, true));
        assertFalse("unsupported device", SceneAudioOrchestrator.resolveUseGeneration(true, true, false, true));
        // Review Focus 3: the model was deleted while "generate" is still the stored choice.
        assertFalse("model deleted", SceneAudioOrchestrator.resolveUseGeneration(true, true, true, false));
    }

    @Test
    public void wantsForDedupsAndTiers()
    {
        Collection<Want> wants = SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("desert", "bed", 7, 5),
                cue("desert", "bed", 9, 4),          // the same sound: tier 3 both
                cue("not_a_sound_key", "bed", 5, 9), // outside the vocabulary
                cue("rain", "music", 5, 9)));        // neither bed nor oneshot

        assertEquals(Arrays.asList(new Want("bed", "desert", 3)), new ArrayList<>(wants));
    }

    @Test
    public void wantsForTakesTheRoleInAnyCasingAndTiersByIntensity()
    {
        Collection<Want> wants = SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("desert", " BED ", 3, 5),
                cue("desert", "bed", 4, 5),
                cue("footsteps", "OneShot", 10, 5)));

        assertEquals(new HashSet<>(Arrays.asList(new Want("bed", "desert", 1), new Want("bed", "desert", 2),
                new Want("oneshot", "footsteps", 3))), new HashSet<>(wants));
    }

    /** Review Focus 5: nothing usable means nothing to generate, never an exception. */
    @Test
    public void wantsForOfMalformedEmptyOrUnknownCuesIsEmpty()
    {
        assertTrue(SceneAudioOrchestrator.wantsFor(SoundscapeSelector.parseCues(null)).isEmpty());
        assertTrue(SceneAudioOrchestrator.wantsFor(SoundscapeSelector.parseCues("")).isEmpty());
        assertTrue(SceneAudioOrchestrator.wantsFor(SoundscapeSelector.parseCues("[]")).isEmpty());
        assertTrue(SceneAudioOrchestrator.wantsFor(SoundscapeSelector.parseCues("{not json")).isEmpty());
        assertTrue(SceneAudioOrchestrator.wantsFor(
                SoundscapeSelector.parseCues("[null, {}, {\"key\":\"desert\"}]")).isEmpty());
        assertTrue(SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("made_up", "bed", 5, 5), cue("also_made_up", "oneshot", 5, 5))).isEmpty());
        assertTrue(SceneAudioOrchestrator.wantsFor(null).isEmpty());
    }

    @Test
    public void wantsForRespectsCaps()
    {
        Collection<Want> wants = SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("cheer", "oneshot", 5, 2),
                cue("gasp", "oneshot", 5, 9),
                cue("footsteps", "oneshot", 5, 1),
                cue("scream", "oneshot", 5, 8),
                cue("knock", "oneshot", 5, 7)));

        assertEquals(new HashSet<>(Arrays.asList(new Want("oneshot", "gasp", 2), new Want("oneshot", "scream", 2),
                new Want("oneshot", "knock", 2))), new HashSet<>(wants));
    }

    /** There are no asset ids yet to break a tie, so the earlier cue wins. */
    @Test
    public void wantsForKeepsTheEarlierCueOnEqualProminence()
    {
        Collection<Want> wants = SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("forest", "bed", 5, 5),
                cue("desert", "bed", 5, 5),
                cue("swamp", "bed", 5, 5),
                cue("cave", "bed", 5, 5)));

        assertEquals(new HashSet<>(Arrays.asList(new Want("bed", "forest", 2), new Want("bed", "desert", 2),
                new Want("bed", "swamp", 2))), new HashSet<>(wants));
    }

    /** A cue the cap drops is not generated, even when the kept ones share a sound. */
    @Test
    public void wantsForCapsCuesBeforeItDedupsThem()
    {
        Collection<Want> wants = SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("cave", "bed", 5, 1),
                cue("desert", "bed", 7, 9),
                cue("desert", "bed", 8, 8),
                cue("forest", "bed", 5, 7)));

        assertEquals(new HashSet<>(Arrays.asList(new Want("bed", "desert", 3), new Want("bed", "forest", 2))),
                new HashSet<>(wants));
    }

    // ---- progress ----------------------------------------------------------------------------

    @Test
    public void jobProgressGivesSoundsAFifthWhenTheSceneGeneratesThem()
    {
        assertEquals(0.1, SceneAudioOrchestrator.jobProgress(Phase.SOUNDS, 0.5, true), 1e-9);
        assertEquals(0.2, SceneAudioOrchestrator.jobProgress(Phase.VOICES, 0.0, true), 1e-9);
        assertEquals(0.6, SceneAudioOrchestrator.jobProgress(Phase.VOICES, 1.0, true), 1e-9);
        assertEquals(0.6, SceneAudioOrchestrator.jobProgress(Phase.MIXING, 0.0, true), 1e-9);
        assertEquals(1.0, SceneAudioOrchestrator.jobProgress(Phase.MIXING, 1.0, true), 1e-9);
        assertEquals("the two-argument form is a job that generates", 0.1,
                SceneAudioOrchestrator.jobProgress(Phase.SOUNDS, 0.5), 1e-9);
    }

    @Test
    public void jobProgressKeepsTheOldSplitWhenNothingIsGenerated()
    {
        assertEquals(0.0, SceneAudioOrchestrator.jobProgress(Phase.SOUNDS, 0.5, false), 1e-9);
        assertEquals(0.25, SceneAudioOrchestrator.jobProgress(Phase.VOICES, 0.5, false), 1e-9);
        assertEquals(0.5, SceneAudioOrchestrator.jobProgress(Phase.MIXING, 0.0, false), 1e-9);
        assertEquals(1.0, SceneAudioOrchestrator.jobProgress(Phase.MIXING, 1.0, false), 1e-9);
    }

    @Test
    public void jobProgressClampsThePhaseShare()
    {
        assertEquals(0.2, SceneAudioOrchestrator.jobProgress(Phase.SOUNDS, 7, true), 1e-9);
        assertEquals(0.2, SceneAudioOrchestrator.jobProgress(Phase.VOICES, -1, true), 1e-9);
        assertEquals(0.6, SceneAudioOrchestrator.jobProgress(Phase.MIXING, Double.NaN, true), 1e-9);
    }

    /** The scene list is re-bound on every publication: whole percents, and what the row says. */
    @Test
    public void aStatusIsPublishedWhenThePercentOrWhatTheRowSaysChanges()
    {
        SceneStatus shown = new SceneStatus(0.100, Phase.SOUNDS, "Creating sounds 1 of 2", false);

        assertFalse("same percent, same words",
                SceneAudioOrchestrator.statusChanged(shown, Phase.SOUNDS, 0.109, "Creating sounds 1 of 2", false));
        assertTrue("next percent",
                SceneAudioOrchestrator.statusChanged(shown, Phase.SOUNDS, 0.110, "Creating sounds 1 of 2", false));
        assertTrue("other caption",
                SceneAudioOrchestrator.statusChanged(shown, Phase.SOUNDS, 0.100, "Creating sounds 2 of 2", false));
        assertTrue("other phase",
                SceneAudioOrchestrator.statusChanged(shown, Phase.VOICES, 0.100, "Creating sounds 1 of 2", false));
        assertTrue("now waiting",
                SceneAudioOrchestrator.statusChanged(shown, Phase.SOUNDS, 0.100, "Creating sounds 1 of 2", true));
        assertTrue("a caption appears",
                SceneAudioOrchestrator.statusChanged(new SceneStatus(0, Phase.VOICES, null, false),
                        Phase.VOICES, 0, "Voices 1 of 3", false));
        assertFalse("a repeated wait is not news",
                SceneAudioOrchestrator.statusChanged(new SceneStatus(0, Phase.SOUNDS, "Waiting", true),
                        Phase.SOUNDS, 0, "Waiting", true));
        assertTrue("the end is always published",
                SceneAudioOrchestrator.statusChanged(new SceneStatus(1.0, Phase.MIXING, "Mixing", false),
                        Phase.MIXING, 1.0, "Mixing", false));
    }

    /** A job busy with its sounds (or waiting for the generator) keeps every job's stall clock quiet. */
    @Test
    public void synthesisIsNotStalledWhileAJobIsInItsSoundStep()
    {
        long fiveMinutes = 5 * 60_000L;
        assertFalse(SceneAudioOrchestrator.synthesisStalled(fiveMinutes, fiveMinutes, 0));
        assertTrue(SceneAudioOrchestrator.synthesisStalled(fiveMinutes + 1, fiveMinutes, 0));
        assertFalse("another job is generating", SceneAudioOrchestrator.synthesisStalled(60 * 60_000L, fiveMinutes, 1));
        assertFalse(SceneAudioOrchestrator.synthesisStalled(60 * 60_000L, fiveMinutes, 2));
    }

    /**
     * The sound generator takes two threads instead of four beside a job that is making voices or
     * mixing. A job that is itself in its sound step only waits for the generator: it does no work.
     */
    @Test
    public void anotherJobIsBusyOnlyWhileItVoicesOrMixes()
    {
        SceneStatus mine = new SceneStatus(0.1, Phase.SOUNDS, "Creating sounds 1 of 2", false);

        assertFalse("alone", SceneAudioOrchestrator.anotherJobBusy(running(7, mine), 7));
        assertFalse(SceneAudioOrchestrator.anotherJobBusy(new HashMap<Integer, SceneStatus>(), 7));
        assertFalse("the other job waits for the generator too", SceneAudioOrchestrator.anotherJobBusy(
                running(7, mine, 9, new SceneStatus(0, Phase.SOUNDS, "Waiting to create sounds", true)), 7));
        assertFalse("the other job is in its sound step", SceneAudioOrchestrator.anotherJobBusy(
                running(7, mine, 9, new SceneStatus(0.1, Phase.SOUNDS, "Creating sounds 1 of 2", false)), 7));
        assertTrue("voicing in parallel", SceneAudioOrchestrator.anotherJobBusy(
                running(7, mine, 9, new SceneStatus(0.3, Phase.VOICES, "Voices 2 of 9", false)), 7));
        assertTrue("mixing", SceneAudioOrchestrator.anotherJobBusy(
                running(7, mine, 9, new SceneStatus(0.8, Phase.MIXING, "Mixing", false)), 7));
        assertFalse("a job that waits does no work, whatever its phase", SceneAudioOrchestrator.anotherJobBusy(
                running(7, mine, 9, new SceneStatus(0.3, Phase.VOICES, null, true)), 7));
        assertFalse("this scene's own status never counts", SceneAudioOrchestrator.anotherJobBusy(
                running(7, new SceneStatus(0.3, Phase.VOICES, null, false)), 7));
    }

    private static Map<Integer, SceneStatus> running(int sceneId, SceneStatus status)
    {
        Map<Integer, SceneStatus> map = new HashMap<>();
        map.put(sceneId, status);
        return map;
    }

    private static Map<Integer, SceneStatus> running(int sceneId, SceneStatus status, int otherId, SceneStatus other)
    {
        Map<Integer, SceneStatus> map = running(sceneId, status);
        map.put(otherId, other);
        return map;
    }

    private static SoundCue cue(String key, String role, int intensity, int prominence)
    {
        return new SoundCue(key, role, intensity, prominence, null, null);
    }
}
