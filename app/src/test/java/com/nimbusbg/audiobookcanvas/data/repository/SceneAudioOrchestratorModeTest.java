package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SoundCue;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.Phase;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.SceneStatus;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.audiobookcanvas.util.ElevenLabsVoices;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SonioxVoices;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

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

    // ---- premium cloud voices (Soniox, ElevenLabs) -------------------------------------------

    @Test
    public void renderFor_soniox_usesSonioxTags()
    {
        CharacterLine l = new CharacterLine(1, "Anna", "No!");
        l.setEmotion("furious");
        l.setMood("angry");
        l.setPerformance("No <gasp>!");
        SceneAudioOrchestrator.SpokenInput in =
                SceneAudioOrchestrator.renderFor(VoiceMode.SONIOX, l, "No!", false);
        assertEquals("[angry] No [gasps]!", in.text);
        assertNull(in.instructions);
    }

    @Test
    public void renderFor_elevenLabs_usesElevenLabsTags_andATranslationGetsTheMoodOnly()
    {
        CharacterLine l = new CharacterLine(1, "Anna", "I love you");
        l.setEmotion("soft");
        l.setMood("tender");
        l.setPerformance("I (((love))) you <sigh>");
        SceneAudioOrchestrator.SpokenInput in =
                SceneAudioOrchestrator.renderFor(VoiceMode.ELEVENLABS, l, "I love you", false);
        assertEquals("[warmly] I love you [sighs]", in.text);
        assertNull(in.instructions);
        SceneAudioOrchestrator.SpokenInput tr =
                SceneAudioOrchestrator.renderFor(VoiceMode.ELEVENLABS, l, "Обичам те", true);
        assertEquals("[warmly] Обичам те", tr.text);
        assertNull(tr.instructions);
    }

    @Test
    public void renderFor_premiumNarrationIsPlainText()
    {
        CharacterLine narration = new CharacterLine(1, "Narrator", "The rain fell.");
        assertEquals("The rain fell.",
                SceneAudioOrchestrator.renderFor(VoiceMode.SONIOX, narration, "The rain fell.", false).text);
        assertEquals("The rain fell.",
                SceneAudioOrchestrator.renderFor(VoiceMode.ELEVENLABS, narration, "The rain fell.", false).text);
    }

    @Test
    public void clipModeKey_premium()
    {
        assertEquals("SONIOX/tts-rt-v2/pcm24k/split900/g120", SceneAudioOrchestrator.clipModeKey(VoiceMode.SONIOX));
        assertEquals("ELEVENLABS/eleven_v4", SceneAudioOrchestrator.clipModeKey(VoiceMode.ELEVENLABS));
    }

    @Test
    public void resolveEffectiveMode_premiumNeverFallsBack()
    {
        assertEquals(VoiceMode.ELEVENLABS, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.ELEVENLABS, false, false));
        assertEquals(VoiceMode.SONIOX, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.SONIOX, false, false));
    }

    @Test
    public void resolveVoice_premiumKeepsItsOwnCatalogVoiceElseAStableDefault()
    {
        Scene scene = new Scene(1, 1, 0, 100);
        Map<String, StoryCharacter> byName = SceneAudioOrchestrator.rosterByName(Arrays.asList(
                new StoryCharacter("Anna", "female", "snx:Nina", 1),
                new StoryCharacter("Boris", "male", "alloy", 1),
                new StoryCharacter("Narrator", "none", "el:FGY2WhTYpPnrIDTdsKH5", 1)));
        CharacterLine anna = new CharacterLine(1, "Anna", "Hi.");
        CharacterLine boris = new CharacterLine(1, "Boris", "Hi.");
        CharacterLine narrator = new CharacterLine(1, "Narrator", "Then.");

        assertEquals("snx:Nina", SceneAudioOrchestrator.resolveVoice(anna, scene, byName, VoiceMode.SONIOX));
        assertEquals("a voice of another engine maps to the pool's stable default",
                SonioxVoices.defaultVoiceFor("Boris", "male", false),
                SceneAudioOrchestrator.resolveVoice(boris, scene, byName, VoiceMode.SONIOX));
        assertTrue(SonioxVoices.MALE_VOICES.contains(
                SceneAudioOrchestrator.resolveVoice(boris, scene, byName, VoiceMode.SONIOX)));
        assertEquals("el:FGY2WhTYpPnrIDTdsKH5",
                SceneAudioOrchestrator.resolveVoice(narrator, scene, byName, VoiceMode.ELEVENLABS));
        assertEquals("the Narrator without an ElevenLabs voice gets the narrator voice",
                SonioxVoices.NARRATOR_VOICE,
                SceneAudioOrchestrator.resolveVoice(narrator, scene, byName, VoiceMode.SONIOX));
        assertEquals(ElevenLabsVoices.defaultVoiceFor("Anna", "female", false),
                SceneAudioOrchestrator.resolveVoice(anna, scene, byName, VoiceMode.ELEVENLABS));
    }

    @Test
    public void resolveVoice_premiumNarratorFollowsTheFirstPersonScenesPov()
    {
        Scene scene = new Scene(1, 1, 0, 100);
        scene.setPovCharacterName("Anna");
        Map<String, StoryCharacter> byName = SceneAudioOrchestrator.rosterByName(Arrays.asList(
                new StoryCharacter("Anna", "female", "el:Xb7hH8MSUJpSbSDYk0k2", 1),
                new StoryCharacter("Narrator", "none", "el:JBFqnCBsd6RMkjVDRZzb", 1)));
        assertEquals("el:Xb7hH8MSUJpSbSDYk0k2", SceneAudioOrchestrator.resolveVoice(
                new CharacterLine(1, "Narrator", "I ran."), scene, byName, VoiceMode.ELEVENLABS));
    }

    @Test
    public void premiumRetryDelay_retryAfterWinsElseCappedBackoff()
    {
        PremiumFailure withHeader = new PremiumFailure(PremiumKeys.Provider.ELEVENLABS,
                PremiumFailure.Kind.RETRYABLE, 429, 7);
        PremiumFailure without = new PremiumFailure(PremiumKeys.Provider.ELEVENLABS,
                PremiumFailure.Kind.RETRYABLE, 503, 0);
        assertEquals(7, SceneAudioOrchestrator.premiumRetryDelaySeconds(withHeader, 4));
        assertEquals(2, SceneAudioOrchestrator.premiumRetryDelaySeconds(without, 1));
        assertEquals(4, SceneAudioOrchestrator.premiumRetryDelaySeconds(without, 2));
        assertEquals(16, SceneAudioOrchestrator.premiumRetryDelaySeconds(without, 4));
        assertEquals(30, SceneAudioOrchestrator.premiumRetryDelaySeconds(without, 9));
    }

    @Test
    public void jobFailure_keepsTheFirstAccountLevelFailureElseTheFirst()
    {
        PremiumKeys.Provider el = PremiumKeys.Provider.ELEVENLABS;
        SceneAudioOrchestrator.JobFailure failure = new SceneAudioOrchestrator.JobFailure();
        assertNull(failure.get());
        assertFalse(failure.hasAccountLevel());
        PremiumFailure server = PremiumFailure.oneOff(el, 500);
        PremiumFailure rejected = new PremiumFailure(el, PremiumFailure.Kind.KEY_REJECTED, 401, 0);
        PremiumFailure credits = new PremiumFailure(el, PremiumFailure.Kind.OUT_OF_CREDITS, 402, 0);
        failure.record(server);
        failure.record(PremiumFailure.network(el));
        assertEquals(server, failure.get());
        failure.record(rejected);
        failure.record(credits);
        assertEquals(rejected, failure.get());
        assertTrue(failure.hasAccountLevel());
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

    /** ElevenLabs sounds are paid and reused for the whole book: they wait for the genre whenever they are on. */
    @Test
    public void soundsWaitForGenre_elevenLabs_waits()
    {
        assertTrue(SceneAudioOrchestrator.soundsWaitForGenre(true, "elevenlabs", false, false));
        assertTrue(SceneAudioOrchestrator.soundsWaitForGenre(true, "elevenlabs", true, true));
        assertFalse("soundscape off", SceneAudioOrchestrator.soundsWaitForGenre(false, "elevenlabs", true, true));
    }

    /** On-phone generation waits exactly when the jobs would generate; the packs never wait. */
    @Test
    public void soundsWaitForGenre_generateFollowsResolveUseGeneration_packsNever()
    {
        assertTrue(SceneAudioOrchestrator.soundsWaitForGenre(true, "generate", true, true));
        assertFalse("unsupported device", SceneAudioOrchestrator.soundsWaitForGenre(true, "generate", false, true));
        assertFalse("model missing", SceneAudioOrchestrator.soundsWaitForGenre(true, "generate", true, false));
        assertFalse("soundscape off", SceneAudioOrchestrator.soundsWaitForGenre(false, "generate", true, true));
        assertFalse(SceneAudioOrchestrator.soundsWaitForGenre(true, "packs", true, true));
        assertFalse("unknown means packs", SceneAudioOrchestrator.soundsWaitForGenre(true, "bogus", true, true));
        assertFalse(SceneAudioOrchestrator.soundsWaitForGenre(true, null, true, true));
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
                cue("gasp", "oneshot", 5, 10),   // a character's own sound: never generated
                cue("door", "oneshot", 5, 9),
                cue("footsteps", "oneshot", 5, 1),
                cue("knock", "oneshot", 5, 8),
                cue("bells", "oneshot", 5, 7),
                cue("chains", "oneshot", 5, 6),
                cue("lock", "oneshot", 5, 5),
                cue("whistle", "oneshot", 5, 4)));

        assertEquals(new HashSet<>(Arrays.asList(new Want("oneshot", "door", 2), new Want("oneshot", "knock", 2),
                new Want("oneshot", "bells", 2), new Want("oneshot", "chains", 2), new Want("oneshot", "lock", 2),
                new Want("oneshot", "whistle", 2))), new HashSet<>(wants));
    }

    /** There are no asset ids yet to break a tie, so the earlier cue wins. */
    @Test
    public void wantsForKeepsTheEarlierCueOnEqualProminence()
    {
        Collection<Want> wants = SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("forest", "bed", 5, 5),
                cue("desert", "bed", 5, 5),
                cue("swamp", "bed", 5, 5),
                cue("cave", "bed", 5, 5),
                cue("meadow", "bed", 5, 5)));

        assertEquals(new HashSet<>(Arrays.asList(new Want("bed", "forest", 2), new Want("bed", "desert", 2),
                new Want("bed", "swamp", 2), new Want("bed", "cave", 2))), new HashSet<>(wants));
    }

    /** A cue the cap drops is not generated, even when the kept ones share a sound. */
    @Test
    public void wantsForCapsCuesBeforeItDedupsThem()
    {
        Collection<Want> wants = SceneAudioOrchestrator.wantsFor(Arrays.asList(
                cue("wind", "bed", 5, 1),        // a layer, not the place: the cap may drop it
                cue("desert", "bed", 7, 9),
                cue("desert", "bed", 8, 8),
                cue("forest", "bed", 5, 7),
                cue("ruins", "bed", 5, 6)));

        assertEquals(new HashSet<>(Arrays.asList(new Want("bed", "desert", 3), new Want("bed", "forest", 2),
                new Want("bed", "ruins", 2))), new HashSet<>(wants));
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

    // The owner's rule (2026-12-01): "A scene is busy if there's still work to be done on it, and
    // the work is queued." The sound generator takes two threads instead of four beside one. The
    // rule reads the ids of the jobs that are queued or running (the orchestrator's pending set: an
    // id goes in when the job is queued and comes out when the job ends, done or failed). It never
    // reads what a job's status says: a job no thread has picked up yet has no status, and the
    // status of a job whose voices were about to start still said "sounds" (seen on the phone).

    @Test
    public void noOtherJobIsNotBusy()
    {
        assertFalse("alone", SceneAudioOrchestrator.anotherJobBusy(jobs(7), 7));
        assertFalse("nothing queued at all", SceneAudioOrchestrator.anotherJobBusy(jobs(), 7));
    }

    /** Queued behind a full job pool: no thread has it yet, so it has no status at all. */
    @Test
    public void aJobThatIsQueuedButNotStartedIsBusy()
    {
        assertTrue(SceneAudioOrchestrator.anotherJobBusy(jobs(7, 9), 7));
    }

    /**
     * A running job stays in the same set from the moment it is queued until it ends: in its sound
     * step (waiting for the generator, or generating), making voices or mixing, waiting or not.
     * Its phase is not an input any more, so no phase can be read as "not busy".
     */
    @Test
    public void aRunningJobIsBusyInEveryPhase()
    {
        assertTrue(SceneAudioOrchestrator.anotherJobBusy(jobs(9, 7), 7));
        assertTrue("several others", SceneAudioOrchestrator.anotherJobBusy(jobs(3, 7, 9), 7));
    }

    /** A job that ended, with a page or with an error, has left the set: its id is not there. */
    @Test
    public void aFinishedOrFailedJobIsNotBusy()
    {
        Set<Integer> jobs = jobs(7, 9);
        assertTrue(SceneAudioOrchestrator.anotherJobBusy(jobs, 7));
        jobs.remove(9);
        assertFalse(SceneAudioOrchestrator.anotherJobBusy(jobs, 7));
    }

    @Test
    public void theBatchsOwnJobNeverCounts()
    {
        assertFalse(SceneAudioOrchestrator.anotherJobBusy(jobs(7), 7));
        assertTrue("it does count for another scene's batch", SceneAudioOrchestrator.anotherJobBusy(jobs(7), 9));
    }

    // ---- the premium pause: which providers a job needs, and whether the auto path waits ----

    /** ElevenLabs sounds under Android voices need ElevenLabs, and only it. */
    @Test
    public void providersNeeded_elevenLabsSoundsWithAndroidVoices()
    {
        assertEquals(EnumSet.of(PremiumKeys.Provider.ELEVENLABS),
                SceneAudioOrchestrator.providersNeeded(VoiceMode.ON_DEVICE, true, "elevenlabs"));
    }

    @Test
    public void providersNeeded_premiumVoicesNeedTheirProvider_soundsOnlyWithTheSoundscapeOn()
    {
        assertEquals(EnumSet.of(PremiumKeys.Provider.SONIOX),
                SceneAudioOrchestrator.providersNeeded(VoiceMode.SONIOX, false, "elevenlabs"));
        assertEquals(EnumSet.of(PremiumKeys.Provider.SONIOX, PremiumKeys.Provider.ELEVENLABS),
                SceneAudioOrchestrator.providersNeeded(VoiceMode.SONIOX, true, "elevenlabs"));
        assertEquals(EnumSet.of(PremiumKeys.Provider.ELEVENLABS),
                SceneAudioOrchestrator.providersNeeded(VoiceMode.ELEVENLABS, true, "packs"));
        assertTrue(SceneAudioOrchestrator.providersNeeded(VoiceMode.OPENAI, true, "generate").isEmpty());
        assertTrue(SceneAudioOrchestrator.providersNeeded(VoiceMode.KITTEN, true, null).isEmpty());
    }

    /** A book on another engine keeps auto-generating while ElevenLabs is paused. */
    @Test
    public void autoBlockedBy_otherEngine_notBlocked()
    {
        assertNull(SceneAudioOrchestrator.autoBlockedBy(
                EnumSet.noneOf(PremiumKeys.Provider.class), EnumSet.of(PremiumKeys.Provider.ELEVENLABS),
                EnumSet.of(PremiumKeys.Provider.ELEVENLABS)));
        assertNull(SceneAudioOrchestrator.autoBlockedBy(
                EnumSet.of(PremiumKeys.Provider.SONIOX), EnumSet.of(PremiumKeys.Provider.ELEVENLABS),
                EnumSet.of(PremiumKeys.Provider.ELEVENLABS)));
    }

    @Test
    public void autoBlockedBy_pausedNeeded_blocks()
    {
        assertEquals(PremiumKeys.Provider.ELEVENLABS, SceneAudioOrchestrator.autoBlockedBy(
                EnumSet.of(PremiumKeys.Provider.ELEVENLABS), EnumSet.of(PremiumKeys.Provider.ELEVENLABS),
                EnumSet.noneOf(PremiumKeys.Provider.class)));
        assertEquals("the first in enum order", PremiumKeys.Provider.SONIOX, SceneAudioOrchestrator.autoBlockedBy(
                EnumSet.allOf(PremiumKeys.Provider.class), EnumSet.allOf(PremiumKeys.Provider.class),
                EnumSet.noneOf(PremiumKeys.Provider.class)));
        assertNull("nothing paused, every key validated", SceneAudioOrchestrator.autoBlockedBy(
                EnumSet.allOf(PremiumKeys.Provider.class), EnumSet.noneOf(PremiumKeys.Provider.class),
                EnumSet.noneOf(PremiumKeys.Provider.class)));
    }

    /**
     * A needed provider without a validated key holds the automatic path back too (an edited key that
     * was not validated again): a job would send nothing and fail, or spend on what it can do first.
     */
    @Test
    public void autoBlockedBy_neededWithoutValidatedKey_blocks()
    {
        assertEquals(PremiumKeys.Provider.ELEVENLABS, SceneAudioOrchestrator.autoBlockedBy(
                EnumSet.of(PremiumKeys.Provider.ELEVENLABS), EnumSet.noneOf(PremiumKeys.Provider.class),
                EnumSet.of(PremiumKeys.Provider.ELEVENLABS)));
        assertEquals("the first in enum order, paused or not ready", PremiumKeys.Provider.SONIOX,
                SceneAudioOrchestrator.autoBlockedBy(EnumSet.allOf(PremiumKeys.Provider.class),
                        EnumSet.of(PremiumKeys.Provider.ELEVENLABS), EnumSet.of(PremiumKeys.Provider.SONIOX)));
        assertNull("a provider the jobs do not need holds nothing back", SceneAudioOrchestrator.autoBlockedBy(
                EnumSet.of(PremiumKeys.Provider.SONIOX), EnumSet.noneOf(PremiumKeys.Provider.class),
                EnumSet.of(PremiumKeys.Provider.ELEVENLABS)));
    }

    private static Set<Integer> jobs(Integer... sceneIds)
    {
        return new HashSet<>(Arrays.asList(sceneIds));
    }

    private static SoundCue cue(String key, String role, int intensity, int prominence)
    {
        return new SoundCue(key, role, intensity, prominence, null, null);
    }
}
