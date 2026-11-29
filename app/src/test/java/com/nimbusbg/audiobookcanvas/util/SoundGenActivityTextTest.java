package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.repository.BigModelGate;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenActivity;
import com.nimbusbg.soundgen.Sa3Engine;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.HashSet;
import java.util.Set;

/**
 * The words of the sound generator's card and notification line ({@link SoundGenActivityText}), for
 * every phase, every wait reason and every engine stage. States are posted through
 * {@link SoundGenActivity}'s own methods, exactly as the scene job posts them, and read back with
 * {@link SoundGenActivity#current()}: the LiveData would need a main-thread turn, and Robolectric
 * drops the turn another test class left pending (the LiveData then never delivers again).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SoundGenActivityTextTest
{
    private static final String CUE = "'desert' bed (intense)";

    private final Context ctx = ApplicationProvider.getApplicationContext();

    /** The LiveData is process-wide: leave it idle for the next test class. */
    @After
    public void resetTheGenerator()
    {
        SoundGenActivity.idle();
    }

    /** The state the screen is about to see: the last one posted. */
    private static SoundGenActivity.State shown()
    {
        return SoundGenActivity.current();
    }

    private static SoundGenActivity.State generating(Sa3Engine.Stage stage, int done, int total, int step,
                                                     int steps, double secondsPerSound)
    {
        SoundGenActivity.generating(12, CUE, stage, done, total, step, steps, secondsPerSound);
        return shown();
    }

    private static SoundGenActivity.State waiting(BigModelGate.WaitReason reason)
    {
        SoundGenActivity.waiting(12, reason);
        return shown();
    }

    // ---- idle ----------------------------------------------------------------------------------

    @Test
    public void idle_saysNothingAnywhere()
    {
        SoundGenActivity.idle();
        SoundGenActivity.State idle = shown();

        assertEquals(SoundGenActivity.Phase.IDLE, idle.phase);
        assertNull(SoundGenActivityText.headline(ctx, idle));
        assertNull(SoundGenActivityText.detail(ctx, idle));
        assertNull(SoundGenActivityText.notificationLine(ctx, idle, 5));
        assertEquals(-1f, SoundGenActivityText.fraction(idle), 0f);
    }

    @Test
    public void noState_saysNothingAnywhere()
    {
        assertNull(SoundGenActivityText.headline(ctx, null));
        assertNull(SoundGenActivityText.detail(ctx, null));
        assertNull(SoundGenActivityText.notificationLine(ctx, null, 5));
        assertEquals(-1f, SoundGenActivityText.fraction(null), 0f);
    }

    // ---- generating ----------------------------------------------------------------------------

    /** The brief's card: the second of four sounds ({@code done} counts from 0) at step 5 of 8. */
    @Test
    public void generating_diffusion_namesTheSoundTheStepTheRateTheSceneAndTheCount()
    {
        SoundGenActivity.State s = generating(Sa3Engine.Stage.DIFFUSION, 1, 4, 5, 8, 2.1);

        assertEquals("Sound generator · creating 'desert' bed (intense)", SoundGenActivityText.headline(ctx, s));
        assertEquals("Step 5 of 8 · 2.1 s per sound · scene 12 · 2 of 4 new sounds",
                SoundGenActivityText.detail(ctx, s));
        assertEquals("Creating sounds for scene 12 (2 of 4)", SoundGenActivityText.notificationLine(ctx, s, 3));
    }

    @Test
    public void generating_beforeASoundIsTimed_leavesTheRateOut()
    {
        SoundGenActivity.State s = generating(Sa3Engine.Stage.DIFFUSION, 0, 4, 3, 8, 0);

        assertEquals("Step 3 of 8 · scene 12 · 1 of 4 new sounds", SoundGenActivityText.detail(ctx, s));
    }

    /** DECODE counts its sounds from 0 again and has no steps: the count must not fall back to 1. */
    @Test
    public void generating_decode_saysFinishing_andKeepsTheCountAtTheLastSound()
    {
        SoundGenActivity.State first = generating(Sa3Engine.Stage.DECODE, 0, 4, 0, 0, 2.1);
        SoundGenActivity.State last = generating(Sa3Engine.Stage.DECODE, 3, 4, 0, 0, 2.1);

        assertEquals("Finishing · 2.1 s per sound · scene 12 · 4 of 4 new sounds",
                SoundGenActivityText.detail(ctx, first));
        assertEquals(SoundGenActivityText.detail(ctx, first), SoundGenActivityText.detail(ctx, last));
        assertEquals("Sound generator · creating 'desert' bed (intense)", SoundGenActivityText.headline(ctx, first));
        assertEquals("Creating sounds for scene 12 (4 of 4)", SoundGenActivityText.notificationLine(ctx, first, 1));
    }

    @Test
    public void generating_text_saysReadingThePrompt_andCountsTheFirstSound()
    {
        SoundGenActivity.State s = generating(Sa3Engine.Stage.TEXT, 2, 4, 0, 0, 0);

        assertEquals("Reading the prompt · scene 12 · 1 of 4 new sounds", SoundGenActivityText.detail(ctx, s));
        assertEquals("Creating sounds for scene 12 (1 of 4)", SoundGenActivityText.notificationLine(ctx, s, 1));
    }

    /** The screen's row number, when the caller knows it, replaces the scene id. */
    @Test
    public void aKnownSceneNumber_replacesTheSceneId()
    {
        SoundGenActivity.State s = generating(Sa3Engine.Stage.DIFFUSION, 1, 4, 5, 8, 2.1);

        assertEquals("Step 5 of 8 · 2.1 s per sound · scene 3 · 2 of 4 new sounds",
                SoundGenActivityText.detail(ctx, s, 3));
        assertEquals("Creating sounds for scene 3 (2 of 4)", SoundGenActivityText.notificationLine(ctx, s, 1, 3));
        assertEquals("an unknown number falls back to the id",
                SoundGenActivityText.detail(ctx, s), SoundGenActivityText.detail(ctx, s, 0));
        assertEquals(SoundGenActivityText.notificationLine(ctx, s, 1),
                SoundGenActivityText.notificationLine(ctx, s, 1, 0));
    }

    // ---- the bar -------------------------------------------------------------------------------

    @Test
    public void fraction_countsDiffusionStepsAcrossTheBatch_andIsUnknownElsewhere()
    {
        // Second of four sounds, step 5 of 8 starting: one sound and four steps are through.
        assertEquals((1 + 4 / 8.0) / 4, SoundGenActivityText.fraction(generating(Sa3Engine.Stage.DIFFUSION, 1, 4, 5, 8, 2.1)), 1e-6);
        assertEquals(0f, SoundGenActivityText.fraction(generating(Sa3Engine.Stage.DIFFUSION, 0, 4, 1, 8, 0)), 0f);
        // No steps to divide by: the bar just runs.
        assertEquals(-1f, SoundGenActivityText.fraction(generating(Sa3Engine.Stage.DECODE, 0, 4, 0, 0, 2.1)), 0f);
        assertEquals(-1f, SoundGenActivityText.fraction(generating(Sa3Engine.Stage.TEXT, 0, 4, 0, 0, 0)), 0f);
        assertEquals(-1f, SoundGenActivityText.fraction(generating(Sa3Engine.Stage.DIFFUSION, 0, 0, 1, 0, 0)), 0f);
        assertEquals(-1f, SoundGenActivityText.fraction(waiting(BigModelGate.WaitReason.ANALYSIS_MODEL)), 0f);
    }

    // ---- waiting -------------------------------------------------------------------------------

    @Test
    public void waiting_forTheAnalysisModel()
    {
        SoundGenActivity.State s = waiting(BigModelGate.WaitReason.ANALYSIS_MODEL);

        assertEquals("Sound generator · waiting", SoundGenActivityText.headline(ctx, s));
        assertEquals("Waiting for the book analysis to finish (on-device model in use) · scene 12",
                SoundGenActivityText.detail(ctx, s));
        assertEquals("Sounds wait for the analysis model (5 scenes queued)",
                SoundGenActivityText.notificationLine(ctx, s, 5));
        assertEquals("Sounds wait for the analysis model (1 scene queued)",
                SoundGenActivityText.notificationLine(ctx, s, 1));
    }

    @Test
    public void waiting_forTheVoiceEngine()
    {
        SoundGenActivity.State s = waiting(BigModelGate.WaitReason.VOICE_ENGINE);

        assertEquals("Sound generator · waiting", SoundGenActivityText.headline(ctx, s));
        assertEquals("Waiting for the voice engine to finish · scene 12", SoundGenActivityText.detail(ctx, s));
        assertEquals("Sounds wait for the voice engine to finish (5 scenes queued)",
                SoundGenActivityText.notificationLine(ctx, s, 5));
        assertEquals("Sounds wait for the voice engine to finish (1 scene queued)",
                SoundGenActivityText.notificationLine(ctx, s, 1));
    }

    @Test
    public void waiting_forAnotherModelToLoad()
    {
        SoundGenActivity.State s = waiting(BigModelGate.WaitReason.OTHER_MODEL_LOADING);

        assertEquals("Sound generator · waiting", SoundGenActivityText.headline(ctx, s));
        assertEquals("Waiting for another model to load · scene 12", SoundGenActivityText.detail(ctx, s));
        assertEquals("Sounds wait for another model to load (5 scenes queued)",
                SoundGenActivityText.notificationLine(ctx, s, 5));
        assertEquals("Sounds wait for another model to load (1 scene queued)",
                SoundGenActivityText.notificationLine(ctx, s, 1));
    }

    /** The owner's wording for a hot phone, on the card and in the notification. */
    @Test
    public void waiting_forThePhoneToCool()
    {
        SoundGenActivity.State s = waiting(BigModelGate.WaitReason.COOLING);

        assertEquals("Sound generator · waiting", SoundGenActivityText.headline(ctx, s));
        assertEquals("Cooling down before creating sounds · scene 12", SoundGenActivityText.detail(ctx, s));
        assertEquals("Cooling down before creating sounds · scene 3", SoundGenActivityText.detail(ctx, s, 3));
        assertEquals("Cooling down before creating sounds (5 scenes queued)",
                SoundGenActivityText.notificationLine(ctx, s, 5));
        assertEquals("Cooling down before creating sounds (1 scene queued)",
                SoundGenActivityText.notificationLine(ctx, s, 1));
        assertEquals(-1f, SoundGenActivityText.fraction(s), 0f);
    }

    /** A reason added without words of its own would read as another reason's. */
    @Test
    public void everyWaitReason_hasItsOwnWords()
    {
        Set<String> details = new HashSet<>();
        Set<String> lines = new HashSet<>();
        for (BigModelGate.WaitReason reason : BigModelGate.WaitReason.values())
        {
            details.add(SoundGenActivityText.detail(ctx, waiting(reason)));
            lines.add(SoundGenActivityText.notificationLine(ctx, waiting(reason), 2));
        }

        assertEquals("the analysis model, another model's load, the voice engine, the heat",
                4, BigModelGate.WaitReason.values().length);
        assertEquals(details.toString(), 4, details.size());
        assertEquals(lines.toString(), 4, lines.size());
    }

    // ---- loading and failed --------------------------------------------------------------------

    @Test
    public void loading_namesTheSceneAndHowManySoundsItNeeds()
    {
        SoundGenActivity.loading(12, 4);
        SoundGenActivity.State s = shown();

        assertEquals("Sound generator · loading the sound model…", SoundGenActivityText.headline(ctx, s));
        assertEquals("Scene 12 · 4 new sounds", SoundGenActivityText.detail(ctx, s));
        assertEquals("Scene 3 · 4 new sounds", SoundGenActivityText.detail(ctx, s, 3));
        assertEquals("Loading the sound model for scene 12", SoundGenActivityText.notificationLine(ctx, s, 2));
        assertEquals(-1f, SoundGenActivityText.fraction(s), 0f);

        SoundGenActivity.loading(12, 1);
        assertEquals("Scene 12 · 1 new sound", SoundGenActivityText.detail(ctx, shown()));
    }

    @Test
    public void failed_saysThePacksAreUsed_andWhy()
    {
        SoundGenActivity.failed(12, "The sounds could not be created. This scene uses the pre-made packs.");
        SoundGenActivity.State s = shown();

        assertEquals("Sound generation failed — using pre-made packs", SoundGenActivityText.headline(ctx, s));
        assertEquals("Scene 12: The sounds could not be created. This scene uses the pre-made packs.",
                SoundGenActivityText.detail(ctx, s));
        assertEquals("Sound generation failed — using pre-made packs",
                SoundGenActivityText.notificationLine(ctx, s, 2));
        assertEquals(-1f, SoundGenActivityText.fraction(s), 0f);

        SoundGenActivity.failed(12, null);
        assertEquals("Scene 12", SoundGenActivityText.detail(ctx, shown()));
    }
}
