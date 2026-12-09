package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenKeys;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Outcome;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.soundgen.Sa3Engine;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

/**
 * {@link SceneSoundSource} over an in-memory Room database: which assets a scene's layers point at
 * for each sound source, and what a scene job does and shows while its sounds are generated (a fake
 * engine, no native code).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SoundSourceLayersTest
{
    /**
     * Every test here goes through the one engine thread and the big-model lease, and blocks on
     * them: a regression there must fail the test, not hang the build.
     */
    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private static final String CUES = "["
            + "{\"key\":\"desert\",\"role\":\"bed\",\"intensity\":7,\"prominence\":5,\"from\":[10,20]},"
            + "{\"key\":\"footsteps\",\"role\":\"oneshot\",\"intensity\":4,\"prominence\":4,\"at\":[[30,40]]}]";
    private static final String BED_TIMING = "{\"from\":[10,20]}";
    private static final String SHOT_TIMING = "{\"at\":[[30,40]]}";
    private static final Want DESERT_BED = new Want("bed", "desert", 3);
    private static final Want FOOTSTEPS = new Want("oneshot", "footsteps", 2);

    private Context context;
    private AudiobookProjectDatabase db;
    private int projectId;
    private Scene scene;
    private FakeEngine engine;
    private FakeProbe probe;
    private FakeHeat heat;
    /** What the scene job queue answers when the generator asks whether another job is busy. */
    private volatile boolean anotherJobBusy;
    private final List<Integer> busyAskedFor = Collections.synchronizedList(new ArrayList<>());
    private SoundGenRepository generator;
    private SceneSoundSource source;
    private final List<Shown> shown = Collections.synchronizedList(new ArrayList<>());
    private final SceneSoundSource.Progress progress =
            (within, caption, waiting) -> shown.add(new Shown(within, caption, waiting, SoundGenActivity.current()));

    @Before
    public void setUp()
    {
        BigModelGate.resetForTest();
        BigModelGate.setRecheckMillisForTest(20);
        SoundGenRepository.resetPacingForTest();
        context = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(context, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        long rowId = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", "book", new Date(), new Date()));
        projectId = db.projectWithMetadataDao().getProjectIdByRowId(rowId);
        scene = newScene(CUES);
        engine = new FakeEngine();
        probe = new FakeProbe();
        heat = new FakeHeat();
        generator = new SoundGenRepository(context, db, engine, probe, heat);
        source = new SceneSoundSource(context, db, () -> generator, sceneId -> {
            busyAskedFor.add(sceneId);
            return anotherJobBusy;
        });
    }

    @After
    public void tearDown()
    {
        BigModelGate.resetForTest();
        SoundGenActivity.idle();
        db.close();
    }

    // ---- writeLayersForSource: the brief's cases -----------------------------------------------

    @Test
    public void generationLayersPointAtTheGeneratedSounds()
    {
        AmbienceAsset bed = generatedRow(DESERT_BED);
        AmbienceAsset step = generatedRow(FOOTSTEPS);

        source.writeLayersForSource(projectId, scene, true, outcomeOf(bed, step));

        List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
        assertEquals(2, layers.size());
        SceneLayer bedLayer = layerOf(layers, "BED");
        assertEquals(bed.getId(), bedLayer.getAssetId());
        assertEquals("a lone bed takes the whole bed budget", 15, bedLayer.getVolume());
        assertNull(bedLayer.getOneshotFrequencyPerMin());
        assertEquals("seeded as the pack resolution seeds", (31L * scene.getId() + bed.getId()) * 31L,
                bedLayer.getSeed());
        SceneLayer stepLayer = layerOf(layers, "ONESHOT");
        assertEquals(step.getId(), stepLayer.getAssetId());
        assertEquals("prominence 4 of 10 on the one-shot volume 25", 10, stepLayer.getVolume());
        assertEquals("intensity 4 is pack level 2: twice a minute per level", Integer.valueOf(4),
                stepLayer.getOneshotFrequencyPerMin());
        assertEquals((31L * scene.getId() + step.getId()) * 31L + 1, stepLayer.getSeed());
        assertEquals("the cue's timing rides on its layer", BED_TIMING, bedLayer.getTimingJson());
        assertEquals(SHOT_TIMING, stepLayer.getTimingJson());
    }

    @Test
    public void packModeReResolvesToBundledAssets()
    {
        AmbienceAsset packBed = bundledRow("desert", "BED");
        AmbienceAsset packStep = bundledRow("footsteps", "ONESHOT");
        source.writeLayersForSource(projectId, scene, true, outcomeOf(generatedRow(DESERT_BED), generatedRow(FOOTSTEPS)));

        source.writeLayersForSource(projectId, scene, false, null);

        List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
        assertEquals(2, layers.size());
        assertEquals(packBed.getId(), layerOf(layers, "BED").getAssetId());
        assertEquals(packStep.getId(), layerOf(layers, "ONESHOT").getAssetId());
        assertEquals(10, layerOf(layers, "ONESHOT").getVolume());
    }

    // ---- writeLayersForSource: the rulings -----------------------------------------------------

    /** A pack-mode job leaves the scene exactly what the project-wide pack resolution writes. */
    @Test
    public void packModeWritesWhatTheProjectResolutionWrites()
    {
        bundledRow("desert", "BED");   // core has it too
        AmbienceAsset genreBed = bundledRow("desert", "BED", "fantasy");
        ProjectProcessingState state = new ProjectProcessingState(projectId);
        state.setGenreLabel("Fantasy");
        db.projectProcessingStateDao().insert(state);

        source.writeLayersForSource(projectId, scene, false, null);

        SceneLayer bed = layerOf(db.sceneLayerDao().getLayersForScene(scene.getId()), "BED");
        assertEquals("the genre bundle comes before core", genreBed.getId(), bed.getAssetId());
        assertEquals((31L * scene.getId() + genreBed.getId()) * 31L, bed.getSeed());
    }

    /** R32: a sound that could not be made has no layer in this job; the rest still play. */
    @Test
    public void aCueWithoutAGeneratedSoundHasNoLayer()
    {
        bundledRow("footsteps", "ONESHOT");   // a pack sound is not a substitute in generation mode
        AmbienceAsset bed = generatedRow(DESERT_BED);

        source.writeLayersForSource(projectId, scene, true, outcomeOf(bed));

        List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
        assertEquals(1, layers.size());
        assertEquals(bed.getId(), layers.get(0).getAssetId());
    }

    @Test
    public void generationWithoutAnOutcomeClearsTheLayers()
    {
        AmbienceAsset packBed = bundledRow("desert", "BED");
        db.sceneLayerDao().insert(new SceneLayer(scene.getId(), packBed.getId(), "BED", 15, null, 1));

        source.writeLayersForSource(projectId, scene, true, null);

        assertTrue(db.sceneLayerDao().getLayersForScene(scene.getId()).isEmpty());
    }

    /**
     * A cue the caps dropped stays dropped, although a kept cue's sound would answer for it too: the
     * second desert cue ties with forest and cave, comes last, and the desert sound has the lowest
     * asset id, which is what the core breaks a tie on.
     */
    @Test
    public void aCueTheCapsDroppedGetsNoLayerFromAKeptCuesSound()
    {
        Scene crowded = newScene("["
                + "{\"key\":\"desert\",\"role\":\"bed\",\"intensity\":7,\"prominence\":9},"
                + "{\"key\":\"forest\",\"role\":\"bed\",\"intensity\":5,\"prominence\":5},"
                + "{\"key\":\"cave\",\"role\":\"bed\",\"intensity\":5,\"prominence\":5},"
                + "{\"key\":\"ocean\",\"role\":\"bed\",\"intensity\":5,\"prominence\":5},"
                + "{\"key\":\"desert\",\"role\":\"bed\",\"intensity\":8,\"prominence\":5}]");
        AmbienceAsset desert = generatedRow(DESERT_BED);
        AmbienceAsset forest = generatedRow(new Want("bed", "forest", 2));
        AmbienceAsset cave = generatedRow(new Want("bed", "cave", 2));
        AmbienceAsset ocean = generatedRow(new Want("bed", "ocean", 2));

        source.writeLayersForSource(projectId, crowded, true, outcomeOf(desert, forest, cave, ocean));

        List<Integer> assetIds = new ArrayList<>();
        for (SceneLayer layer : db.sceneLayerDao().getLayersForScene(crowded.getId()))
        {
            assetIds.add(layer.getAssetId());
        }
        Collections.sort(assetIds);
        List<Integer> expected = new ArrayList<>();
        Collections.addAll(expected, desert.getId(), forest.getId(), cave.getId(), ocean.getId());
        Collections.sort(expected);
        assertEquals(expected, assetIds);
    }

    // ---- prepare: the job's sound step ---------------------------------------------------------

    @Test
    public void prepareGeneratesTheMissingSoundsAndPointsTheLayersAtThem()
    {
        SceneSoundSource.Plan plan = source.prepare(projectId, scene, true, progress);

        assertTrue(plan.useGeneration);
        assertTrue("the engine worked for this job", plan.generatedSounds);
        assertNotNull(plan.outcome);
        assertEquals(2, plan.outcome.generated);
        List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
        assertEquals(plan.outcome.assets.get(DESERT_BED).getId(), layerOf(layers, "BED").getAssetId());
        assertEquals(plan.outcome.assets.get(FOOTSTEPS).getId(), layerOf(layers, "ONESHOT").getAssetId());
        assertEquals("the batch is over", SoundGenActivity.Phase.IDLE, SoundGenActivity.current().phase);

        Shown first = shown.get(0);
        assertTrue("until the generator answers, the scene waits", first.waiting);
        assertEquals(context.getString(R.string.scene_caption_wait_sounds), first.caption);
        assertEquals(0.0, first.within, 0);
        List<String> captions = new ArrayList<>();
        double last = 0;
        for (Shown s : shown.subList(1, shown.size()))
        {
            assertFalse(s.caption, s.waiting);
            assertTrue("the bar never goes back: " + s.within + " after " + last, s.within >= last);
            assertTrue(s.within <= 1.0);
            last = s.within;
            if (!captions.contains(s.caption))
            {
                captions.add(s.caption);
            }
        }
        assertEquals("the count never restarts with the engine's stages", Arrays.asList(
                "Creating sounds 1 of 2 · desert bed",
                "Creating sounds 1 of 2 · footsteps one-shot",
                "Creating sounds 2 of 2 · footsteps one-shot",
                "Creating sounds 2 of 2 · desert bed"), captions);
    }

    @Test
    public void prepareReusesWhatTheBookAlreadyHasWithoutTheEngine()
    {
        source.prepare(projectId, scene, true, progress);
        shown.clear();

        SceneSoundSource.Plan again = source.prepare(projectId, scene, true, progress);

        assertEquals("one batch in all", 1, engine.calls.get());
        assertEquals(2, again.outcome.reused);
        assertTrue(again.useGeneration);
        assertFalse("nothing was generated: the bar keeps its old split", again.generatedSounds);
        assertEquals(2, db.sceneLayerDao().getLayersForScene(scene.getId()).size());
        assertTrue("nothing to wait for and nothing to make: the row is not touched", shown.isEmpty());
    }

    /**
     * Another scene's batch has the generator (here it is held inside the engine; on a phone it can
     * also cool down for ten minutes or wait for a model to leave memory). A scene whose sounds the
     * book already has does not stand behind it: it gets its layers at once, never shows the Waiting
     * pill, and leaves the generator card to the scene that is generating.
     */
    @Test
    public void aSceneThatOnlyReusesNeverWaitsBehindAnotherScenesBatch() throws Exception
    {
        generatedRow(DESERT_BED);
        generatedRow(FOOTSTEPS);
        Scene other = newScene("[{\"key\":\"rain\",\"role\":\"bed\",\"intensity\":2,\"prominence\":5}]");
        heat.severeReads.set(1);   // the other scene's card says "cooling" until its engine reports
        engine.hold = new CountDownLatch(1);
        Thread otherJob = new Thread(() -> source.prepare(projectId, other, true, (within, caption, waiting) -> { }));
        otherJob.start();
        AtomicReference<SceneSoundSource.Plan> plan = new AtomicReference<>();
        try
        {
            assertTrue("the other scene's batch is inside the engine", engine.entered.await(10, TimeUnit.SECONDS));
            SoundGenActivity.State card = SoundGenActivity.current();
            assertEquals(SoundGenActivity.Phase.WAITING, card.phase);
            assertEquals(other.getId(), card.sceneId);

            Thread job = new Thread(() -> plan.set(source.prepare(projectId, scene, true, progress)));
            job.start();
            job.join(3_000);
            boolean answered = !job.isAlive();
            job.interrupt();   // a job that did queue must not stay behind
            job.join(10_000);

            assertTrue("the scene queued behind the other scene's batch", answered);
            assertNotNull(plan.get());
            assertTrue(plan.get().useGeneration);
            assertEquals(2, plan.get().outcome.reused);
            assertFalse(plan.get().generatedSounds);
            assertEquals(2, db.sceneLayerDao().getLayersForScene(scene.getId()).size());
            assertTrue("no Waiting pill, no caption: " + shown.size() + " shown", shown.isEmpty());
            assertEquals("the generator card still belongs to the scene that generates",
                    other.getId(), SoundGenActivity.current().sceneId);
            assertEquals(SoundGenActivity.Phase.WAITING, SoundGenActivity.current().phase);
        }
        finally
        {
            engine.hold.countDown();
            otherJob.join(10_000);
        }
        assertFalse(otherJob.isAlive());
        assertEquals("only the other scene's batch ran", 1, engine.calls.get());
    }

    /** R29: nothing could be generated at all, so this scene gets its sounds from the packs. */
    @Test
    public void prepareFallsBackToPacksWhenTheWholeBatchFails()
    {
        AmbienceAsset packBed = bundledRow("desert", "BED");
        engine.failure = new IOException("the sound generation model is not installed");

        SceneSoundSource.Plan plan = source.prepare(projectId, scene, true, progress);

        assertFalse(plan.useGeneration);
        assertNull(plan.outcome);
        List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
        assertEquals(1, layers.size());
        assertEquals(packBed.getId(), layers.get(0).getAssetId());
        SoundGenActivity.State state = SoundGenActivity.current();
        assertEquals("posted after the batch's idle", SoundGenActivity.Phase.FAILED, state.phase);
        assertEquals(scene.getId(), state.sceneId);
        assertEquals(context.getString(R.string.soundgen_failed_using_packs), state.detail);
    }

    /** An Error out of the generator (say, out of memory) must not take the page with it. */
    @Test
    public void prepareFallsBackToPacksWhenTheGeneratorThrows()
    {
        AmbienceAsset packBed = bundledRow("desert", "BED");
        SceneSoundSource broken = new SceneSoundSource(context, db, () -> {
            throw new OutOfMemoryError("no room for the generator");
        }, sceneId -> false);

        SceneSoundSource.Plan plan = broken.prepare(projectId, scene, true, progress);

        assertFalse(plan.useGeneration);
        assertEquals(packBed.getId(), db.sceneLayerDao().getLayersForScene(scene.getId()).get(0).getAssetId());
    }

    /** Partial failure: the failed cue is dropped for this job, the scene stays on generated sounds. */
    @Test
    public void prepareKeepsGenerationWhenOnlySomeSoundsFail()
    {
        bundledRow("footsteps", "ONESHOT");
        engine.silentOneShots = true;

        SceneSoundSource.Plan plan = source.prepare(projectId, scene, true, progress);

        assertTrue(plan.useGeneration);
        assertEquals(1, plan.outcome.generated);
        assertEquals(1, plan.outcome.failed);
        List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
        assertEquals(1, layers.size());
        assertEquals(plan.outcome.assets.get(DESERT_BED).getId(), layers.get(0).getAssetId());
    }

    /** Review Focus 5: no usable cue means no generation and no layers, and the job goes on. */
    @Test
    public void prepareWithoutUsableCuesNeverAsksTheGenerator()
    {
        bundledRow("desert", "BED");
        String[] unusable = {null, "", "[]", "{not json", "[{\"key\":\"made_up\",\"role\":\"bed\",\"intensity\":5,"
                + "\"prominence\":5}]", "[{\"key\":\"desert\",\"role\":\"music\",\"intensity\":5,\"prominence\":5}]"};
        for (String cues : unusable)
        {
            Scene odd = newScene(cues);

            SceneSoundSource.Plan plan = source.prepare(projectId, odd, true, progress);

            assertTrue(String.valueOf(cues), plan.useGeneration);
            assertFalse(plan.generatedSounds);
            assertTrue(db.sceneLayerDao().getLayersForScene(odd.getId()).isEmpty());
        }
        assertEquals(0, engine.calls.get());
        assertTrue("nothing to show: the scene never entered the sounds phase", shown.isEmpty());
        assertEquals(SoundGenActivity.Phase.IDLE, SoundGenActivity.current().phase);
    }

    @Test
    public void preparePackModeResolvesFromThePacksAndNeverAsksTheGenerator()
    {
        AmbienceAsset packBed = bundledRow("desert", "BED");

        SceneSoundSource.Plan plan = source.prepare(projectId, scene, false, progress);

        assertFalse(plan.useGeneration);
        assertFalse(plan.generatedSounds);
        assertEquals(0, engine.calls.get());
        assertTrue(shown.isEmpty());
        assertEquals(packBed.getId(), db.sceneLayerDao().getLayersForScene(scene.getId()).get(0).getAssetId());
    }

    @Test
    public void waitingForTheAnalysisModelIsShownWithItsOwnCaption()
    {
        probe.analysisLoadedForAsks = 3;

        SceneSoundSource.Plan plan = source.prepare(projectId, scene, true, progress);

        assertEquals(2, plan.outcome.generated);
        String analysis = context.getString(R.string.scene_caption_wait_analysis);
        boolean seen = false;
        for (Shown s : shown)
        {
            if (analysis.equals(s.caption))
            {
                seen = true;
                assertTrue(s.waiting);
                assertEquals(0.0, s.within, 0);
                assertEquals("the generator card says the same", SoundGenActivity.Phase.WAITING, s.card.phase);
                assertEquals(BigModelGate.WaitReason.ANALYSIS_MODEL, s.card.waitReason);
                assertEquals(scene.getId(), s.card.sceneId);
                assertNull(s.card.stage);
                assertNull(s.card.cueLabel);
            }
        }
        assertTrue("the wait for the analysis model was shown", seen);
    }

    /** A hot phone: the scene waits, and says so in the words of the cool-down. */
    @Test
    public void coolingIsShownWithItsOwnCaption()
    {
        heat.severeReads.set(3);

        SceneSoundSource.Plan plan = source.prepare(projectId, scene, true, progress);

        assertEquals(2, plan.outcome.generated);
        String cooling = context.getString(R.string.scene_caption_wait_cooling);
        assertEquals("Waiting for the phone to cool down", cooling);
        int seen = 0;
        for (Shown s : shown)
        {
            if (cooling.equals(s.caption))
            {
                seen++;
                assertTrue(s.waiting);
                assertEquals(0.0, s.within, 0);
                assertEquals("the generator card says the same", SoundGenActivity.Phase.WAITING, s.card.phase);
                assertEquals(BigModelGate.WaitReason.COOLING, s.card.waitReason);
                assertEquals(scene.getId(), s.card.sceneId);
            }
        }
        assertEquals("shown at each check while the phone was hot", 3, seen);
    }

    /**
     * The phone turns severely hot while the batch runs: the row shows the wait, and its bar stays
     * where the batch had brought it.
     */
    @Test
    public void aBatchPausedForHeatShowsTheWaitAndKeepsTheBar()
    {
        engine.beforeFirstSoundsStep = step -> {
            if (step == 5)
            {
                heat.severeReads.set(2);
            }
        };

        SceneSoundSource.Plan plan = source.prepare(projectId, scene, true, progress);

        assertEquals(2, plan.outcome.generated);
        String cooling = context.getString(R.string.scene_caption_wait_cooling);
        double before = 0;
        int seen = 0;
        for (Shown s : shown)
        {
            if (cooling.equals(s.caption))
            {
                seen++;
                assertTrue(s.waiting);
                assertEquals("the bar does not go back while the batch is paused", before, s.within, 0);
                assertEquals(SoundGenActivity.Phase.WAITING, s.card.phase);
                assertEquals(BigModelGate.WaitReason.COOLING, s.card.waitReason);
            }
            else
            {
                before = s.within;
            }
        }
        assertEquals(2, seen);
        // Both prompts read (5 %); of the diffusion's 85 %, three of the first sound's eight steps are
        // done (its fourth was starting), and it is one of two sounds.
        assertEquals(0.05 + 0.85 * (3 / 8.0) / 2, shownBeforeTheFirstWait(cooling), 1e-9);
    }

    /** The scene job queue is asked about THIS scene, and its answer sets the engine's threads. */
    @Test
    public void theGeneratorGetsTwoThreadsWhileAnotherSceneJobIsBusy()
    {
        source.prepare(projectId, scene, true, progress);
        Scene next = newScene("[{\"key\":\"rain\",\"role\":\"bed\",\"intensity\":2,\"prominence\":5}]");
        anotherJobBusy = true;

        source.prepare(projectId, next, true, progress);

        assertEquals("four alone, two beside another job", Arrays.asList(4, 2), engine.threads);
        assertEquals(Arrays.asList(scene.getId(), next.getId()), busyAskedFor);
    }

    // ---- the generator card (SoundGenActivity) -------------------------------------------------

    /**
     * What the card is given at every engine callback of a two-sound batch: loading while the prompts
     * are read, then each sound's eight diffusion steps, then decoding, where the engine counts from 0
     * again and only the stage tells the card so. The fake engine moves the clock half a second per
     * step, so a sound's diffusion takes four seconds.
     */
    @Test
    public void theGeneratorStatusFollowsTheBatchStageByStage()
    {
        engine.stepMillis = 500;
        String[] labels = {"'desert' bed (intense)", "'footsteps' one-shot (moderate)"};

        source.prepare(projectId, scene, true, progress);

        List<SoundGenActivity.State> cards = engine.cards;
        assertEquals(2 + 2 * FakeEngine.STEPS + 2, cards.size());
        int at = 0;
        for (int i = 0; i < 2; i++)
        {
            SoundGenActivity.State card = cards.get(at++);
            assertEquals(SoundGenActivity.Phase.LOADING, card.phase);
            assertEquals(scene.getId(), card.sceneId);
            assertEquals(2, card.total);
            assertNull("a stage only while generating", card.stage);
            assertNull(card.cueLabel);
            assertNull(card.waitReason);
            assertEquals(0.0, card.secondsPerSound, 0);
        }
        for (int i = 0; i < 2; i++)
        {
            for (int step = 1; step <= FakeEngine.STEPS; step++)
            {
                SoundGenActivity.State card = cards.get(at++);
                String where = "sound " + i + " step " + step;
                assertEquals(where, SoundGenActivity.Phase.GENERATING, card.phase);
                assertEquals(where, Sa3Engine.Stage.DIFFUSION, card.stage);
                assertEquals(where, scene.getId(), card.sceneId);
                assertEquals(where, labels[i], card.cueLabel);
                assertEquals(where, i, card.done);
                assertEquals(where, 2, card.total);
                assertEquals(where, step, card.step);
                assertEquals(where, FakeEngine.STEPS, card.steps);
                assertNull(where, card.waitReason);
                assertNull(where, card.detail);
                // Nothing is known until the first sound is through; then it is that sound's time.
                assertEquals(where, i == 0 ? 0.0 : 4.0, card.secondsPerSound, 1e-9);
            }
        }
        for (int i = 0; i < 2; i++)
        {
            SoundGenActivity.State card = cards.get(at++);
            String where = "decoding sound " + i;
            assertEquals(where, SoundGenActivity.Phase.GENERATING, card.phase);
            assertEquals(where, Sa3Engine.Stage.DECODE, card.stage);
            assertEquals(where, labels[i], card.cueLabel);
            assertEquals(where, i, card.done);
            assertEquals(where, 2, card.total);
            assertEquals("no steps in this stage", 0, card.step);
            assertEquals(0, card.steps);
            assertEquals("both sounds took four seconds; decoding adds nothing", 4.0, card.secondsPerSound, 1e-9);
        }
        assertEquals("the batch is over", SoundGenActivity.Phase.IDLE, SoundGenActivity.current().phase);
    }

    /** With a clock that does not move the measure is still a number: no NaN from a division. */
    @Test
    public void secondsPerSoundIsAlwaysAFiniteNonNegativeNumber()
    {
        source.prepare(projectId, scene, true, progress);

        assertFalse(engine.cards.isEmpty());
        for (SoundGenActivity.State card : engine.cards)
        {
            assertFalse(Double.isNaN(card.secondsPerSound) || Double.isInfinite(card.secondsPerSound));
            assertTrue(card.secondsPerSound >= 0);
        }
    }

    /**
     * A job that was interrupted has left: its batch runs on (the real engine is native code), but
     * what it reports is no longer this job's to show, on the card or on the scene's row.
     */
    @Test
    public void anInterruptedJobsBatchNoLongerPostsItsStatus() throws Exception
    {
        engine.hold = new CountDownLatch(1);
        AtomicReference<SceneSoundSource.Plan> plan = new AtomicReference<>();
        Thread job = new Thread(() -> plan.set(source.prepare(projectId, scene, true, progress)));
        job.start();
        assertTrue("the batch is inside the engine", engine.entered.await(10, TimeUnit.SECONDS));

        job.interrupt();
        job.join(10_000);

        assertFalse(job.isAlive());
        assertNotNull(plan.get());
        assertFalse("nothing was generated for the job: packs", plan.get().useGeneration);
        assertEquals(SoundGenActivity.Phase.FAILED, SoundGenActivity.current().phase);
        int shownWhenTheJobLeft = shown.size();

        engine.hold.countDown();   // the engine works on and reports every stage
        SoundGenRepository.drainForTest();   // back when the batch is over

        assertEquals(2 + 2 * FakeEngine.STEPS + 2, engine.cards.size());
        for (SoundGenActivity.State card : engine.cards)
        {
            assertEquals("a late callback posted nothing", SoundGenActivity.Phase.FAILED, card.phase);
            assertEquals(scene.getId(), card.sceneId);
        }
        assertEquals("nor did the scene's row hear of it", shownWhenTheJobLeft, shown.size());
    }

    // ---- pure helpers --------------------------------------------------------------------------

    @Test
    public void onlyAWholeFailedBatchFallsBackToPacks()
    {
        Map<Want, AmbienceAsset> none = Collections.emptyMap();
        assertTrue("the call threw", SceneSoundSource.fallsBackToPacks(null));
        assertTrue(SceneSoundSource.fallsBackToPacks(new Outcome(none, 0, 0, 2)));
        assertFalse("one sound was made", SceneSoundSource.fallsBackToPacks(new Outcome(none, 1, 0, 1)));
        assertFalse("one sound was there", SceneSoundSource.fallsBackToPacks(new Outcome(none, 0, 1, 1)));
        assertFalse("nothing was wanted", SceneSoundSource.fallsBackToPacks(new Outcome(none, 0, 0, 0)));
    }

    @Test
    public void cueLabelsNameTheSoundItsRoleAndItsLoudness()
    {
        assertEquals("'desert' bed (intense)", SceneSoundSource.cueLabel(DESERT_BED));
        assertEquals("'footsteps' one-shot (moderate)", SceneSoundSource.cueLabel(FOOTSTEPS));
        assertEquals("'crowd murmur' bed (soft)", SceneSoundSource.cueLabel(new Want("bed", "crowd_murmur", 1)));
        assertEquals("'scream' one-shot (loud)", SceneSoundSource.cueLabel(new Want("oneshot", "scream", 3)));
        assertEquals("desert bed", SceneSoundSource.cueName(DESERT_BED));
        assertEquals("crowd murmur bed", SceneSoundSource.cueName(new Want("bed", "crowd_murmur", 1)));
        assertEquals("footsteps one-shot", SceneSoundSource.cueName(FOOTSTEPS));
    }

    /** The engine runs stage by stage and counts from 0 in each: the bar and the count must not. */
    @Test
    public void soundsProgressRisesThroughTheEnginesThreeStages()
    {
        int total = 3;
        int steps = 8;
        double last = -1;
        int lastNumber = 0;
        List<double[]> calls = new ArrayList<>();
        for (int i = 0; i < total; i++)
        {
            calls.add(new double[]{0, i, 0, 0});
        }
        for (int i = 0; i < total; i++)
        {
            for (int s = 1; s <= steps; s++)
            {
                calls.add(new double[]{1, i, s, steps});
            }
        }
        for (int i = 0; i < total; i++)
        {
            calls.add(new double[]{2, i, 0, 0});
        }
        for (double[] c : calls)
        {
            Sa3Engine.Stage stage = Sa3Engine.Stage.values()[(int) c[0]];
            double within = SceneSoundSource.soundsProgress(stage, (int) c[1], total, (int) c[2], (int) c[3]);
            int number = SceneSoundSource.soundNumber(stage, (int) c[1], total);
            assertTrue(stage + " " + c[1] + ": " + within + " after " + last, within > last);
            assertTrue(within >= 0 && within < 1);
            assertTrue(number >= lastNumber && number >= 1 && number <= total);
            last = within;
            lastNumber = number;
        }
        assertEquals(0.0, SceneSoundSource.soundsProgress(Sa3Engine.Stage.TEXT, 0, total, 0, 0), 0);
        assertEquals(total, lastNumber);
    }

    @Test
    public void soundsProgressNeverDividesByZero()
    {
        assertEquals(0.0, SceneSoundSource.soundsProgress(Sa3Engine.Stage.DIFFUSION, 0, 0, 0, 0), 0);
        assertEquals(0.0, SceneSoundSource.soundsProgress(Sa3Engine.Stage.TEXT, 0, 0, 0, 0), 0);
        double noSteps = SceneSoundSource.soundsProgress(Sa3Engine.Stage.DIFFUSION, 1, 2, 0, 0);
        assertTrue(noSteps > 0 && noSteps < 1);
        assertEquals(1, SceneSoundSource.soundNumber(Sa3Engine.Stage.DIFFUSION, 0, 0));
    }

    // ---- ElevenLabs ------------------------------------------------------------------------------

    /**
     * The ElevenLabs source buys the scene's missing sounds and writes a generation plan's layers
     * over them; a job whose sounds are all stored buys nothing and shows nothing.
     */
    @Test
    public void prepareElevenLabs_layersPointAtTheBoughtSounds() throws Exception
    {
        MockWebServer server = new MockWebServer();
        server.start();
        try
        {
            server.enqueue(new MockResponse().setBody("ID3bed"));
            server.enqueue(new MockResponse().setBody("ID3shot"));
            SceneSoundSource paid = elevenLabsSource(server);

            SceneSoundSource.Plan plan = paid.prepareElevenLabs(projectId, scene, progress);

            assertTrue("a generation plan: the layers and the render are the bought sounds'", plan.useGeneration);
            assertTrue(plan.generatedSounds);
            assertNotNull(plan.outcome);
            assertEquals(2, plan.outcome.generated);
            assertEquals(2, server.getRequestCount());
            List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
            assertEquals(2, layers.size());
            AmbienceAsset bed = plan.outcome.assets.get(DESERT_BED);
            AmbienceAsset step = plan.outcome.assets.get(FOOTSTEPS);
            assertEquals("el:bed:desert:3", bed.getEffectKey());
            assertEquals("el:oneshot:footsteps:2", step.getEffectKey());
            assertEquals(bed.getId(), layerOf(layers, "BED").getAssetId());
            assertEquals(step.getId(), layerOf(layers, "ONESHOT").getAssetId());
            // "Creating sounds 1 of 2", then 2 of 2, and never the phone generator's card.
            assertEquals(2, shown.size());
            assertEquals(context.getString(R.string.scene_caption_sounds, 1, 2, "desert bed"), shown.get(0).caption);
            assertEquals(context.getString(R.string.scene_caption_sounds, 2, 2, "footsteps one-shot"),
                    shown.get(1).caption);
            assertEquals(0.5, shown.get(1).within, 1e-9);
            assertFalse(shown.get(0).waiting);
            assertEquals(SoundGenActivity.Phase.IDLE, SoundGenActivity.current().phase);

            shown.clear();
            SceneSoundSource.Plan again = paid.prepareElevenLabs(projectId, scene, progress);

            assertEquals("nothing is bought twice", 2, server.getRequestCount());
            assertEquals(2, again.outcome.reused);
            assertFalse(again.generatedSounds);
            assertTrue("a job that only reuses shows nothing", shown.isEmpty());
        }
        finally
        {
            server.shutdown();
        }
    }

    /** One-shots switched off in Settings: none is bought (they would be paid for and never heard). */
    @Test
    public void prepareElevenLabs_oneShotsOff_buysNoOneShot() throws Exception
    {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean(com.nimbusbg.audiobookcanvas.util.SoundscapePreferences.KEY_ONESHOTS_ENABLED, false)
                .commit();
        MockWebServer server = new MockWebServer();
        server.start();
        try
        {
            server.enqueue(new MockResponse().setBody("ID3bed"));
            SceneSoundSource paid = elevenLabsSource(server);

            SceneSoundSource.Plan plan = paid.prepareElevenLabs(projectId, scene, progress);

            assertEquals("only the bed is bought", 1, server.getRequestCount());
            assertEquals(1, plan.outcome.generated);
            assertNotNull(plan.outcome.assets.get(DESERT_BED));
            assertNull(plan.outcome.assets.get(FOOTSTEPS));
            List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
            assertEquals(1, layers.size());
            assertEquals("BED", layers.get(0).getRole());
        }
        finally
        {
            server.shutdown();
        }
    }

    /** No fallback: a failed purchase throws, and the scene keeps the layers it had. */
    @Test
    public void prepareElevenLabs_failure_throwsAndLeavesTheLayers() throws Exception
    {
        AmbienceAsset packBed = bundledRow("desert", "BED");
        bundledRow("footsteps", "ONESHOT");
        source.writeLayersForSource(projectId, scene, false, null);
        MockWebServer server = new MockWebServer();
        server.start();
        try
        {
            server.enqueue(new MockResponse().setResponseCode(401)
                    .setBody("{\"detail\":{\"status\":\"quota_exceeded\"}}"));

            try
            {
                elevenLabsSource(server).prepareElevenLabs(projectId, scene, progress);
                throw new AssertionError("expected a PremiumFailureException");
            }
            catch (PremiumFailureException e)
            {
                assertEquals(PremiumFailure.Kind.OUT_OF_CREDITS, e.failure.kind);
            }

            List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
            assertEquals(2, layers.size());
            assertEquals(packBed.getId(), layerOf(layers, "BED").getAssetId());
        }
        finally
        {
            server.shutdown();
        }
    }

    /**
     * A Regenerate (forgetProjectSounds) between the sound step and the layer write: the write checks,
     * under the sounds' lock, that every sound it would point at is still stored, and fails ONE_OFF
     * for ElevenLabs instead of writing layers over deleted rows (or dropping them).
     */
    @Test
    public void writeElevenLabsLayers_soundForgotten_failsOneOffAndWritesNothing() throws Exception
    {
        MockWebServer server = new MockWebServer();
        server.start();
        try
        {
            server.enqueue(new MockResponse().setBody("ID3bed"));
            server.enqueue(new MockResponse().setBody("ID3shot"));
            SceneSoundSource paid = elevenLabsSource(server);
            SceneSoundSource.Plan plan = paid.prepareElevenLabs(projectId, scene, progress);
            assertTrue("an ElevenLabs plan", plan.elevenLabs);
            assertEquals(2, db.sceneLayerDao().getLayersForScene(scene.getId()).size());

            new ElevenLabsSoundRepository(context, db).forgetProjectSounds(projectId);
            assertTrue("the forget took the layers with it (CASCADE)",
                    db.sceneLayerDao().getLayersForScene(scene.getId()).isEmpty());

            try
            {
                paid.writeElevenLabsLayers(projectId, scene, plan.outcome);
                throw new AssertionError("expected a PremiumFailureException");
            }
            catch (PremiumFailureException e)
            {
                assertEquals(PremiumKeys.Provider.ELEVENLABS, e.failure.provider);
                assertEquals(PremiumFailure.Kind.ONE_OFF, e.failure.kind);
                assertFalse("the auto path retries it", e.failure.isAccountLevel());
            }
            assertTrue("no layer is written over a forgotten sound",
                    db.sceneLayerDao().getLayersForScene(scene.getId()).isEmpty());
        }
        finally
        {
            server.shutdown();
        }
    }

    /** The same check with the sounds still stored writes the layers over them. */
    @Test
    public void writeElevenLabsLayers_soundsStored_writesTheLayers() throws Exception
    {
        MockWebServer server = new MockWebServer();
        server.start();
        try
        {
            server.enqueue(new MockResponse().setBody("ID3bed"));
            server.enqueue(new MockResponse().setBody("ID3shot"));
            SceneSoundSource paid = elevenLabsSource(server);
            SceneSoundSource.Plan plan = paid.prepareElevenLabs(projectId, scene, progress);
            db.sceneLayerDao().replaceLayersForScene(scene.getId(), Collections.<SceneLayer>emptyList());

            List<SceneLayer> written = paid.writeElevenLabsLayers(projectId, scene, plan.outcome);

            assertEquals(2, written.size());
            List<SceneLayer> layers = db.sceneLayerDao().getLayersForScene(scene.getId());
            assertEquals(plan.outcome.assets.get(DESERT_BED).getId(), layerOf(layers, "BED").getAssetId());
            assertEquals(plan.outcome.assets.get(FOOTSTEPS).getId(), layerOf(layers, "ONESHOT").getAssetId());
            assertEquals("the checked write keeps the timing", BED_TIMING, layerOf(layers, "BED").getTimingJson());
            assertEquals(SHOT_TIMING, layerOf(layers, "ONESHOT").getTimingJson());
        }
        finally
        {
            server.shutdown();
        }
    }

    /** A sound whose FILE is gone is gone too: the retry buys it again, a page without it is never baked. */
    @Test
    public void writeElevenLabsLayers_soundFileGone_failsOneOff() throws Exception
    {
        MockWebServer server = new MockWebServer();
        server.start();
        try
        {
            server.enqueue(new MockResponse().setBody("ID3bed"));
            server.enqueue(new MockResponse().setBody("ID3shot"));
            SceneSoundSource paid = elevenLabsSource(server);
            SceneSoundSource.Plan plan = paid.prepareElevenLabs(projectId, scene, progress);
            assertTrue(new File(plan.outcome.assets.get(FOOTSTEPS).getFilePath()).delete());

            try
            {
                paid.writeElevenLabsLayers(projectId, scene, plan.outcome);
                throw new AssertionError("expected a PremiumFailureException");
            }
            catch (PremiumFailureException e)
            {
                assertEquals(PremiumFailure.Kind.ONE_OFF, e.failure.kind);
            }
        }
        finally
        {
            server.shutdown();
        }
    }

    /** The ElevenLabs source over a local server, a fake decoder (one second of noise) and no waits. */
    private SceneSoundSource elevenLabsSource(MockWebServer server)
    {
        ElevenLabsSoundRepository repo = new ElevenLabsSoundRepository(context, db, new OkHttpClient(),
                server.url("/").toString(), () -> "k", mp3 -> {
                    Random r = new Random(3);
                    float[][] clip = new float[2][44100];
                    for (int c = 0; c < 2; c++)
                    {
                        for (int i = 0; i < clip[c].length; i++)
                        {
                            clip[c][i] = (float) (r.nextGaussian() * 0.1);
                        }
                    }
                    return clip;
                }, millis -> { });
        return new SceneSoundSource(context, db, () -> generator, () -> repo, sceneId -> false);
    }

    // ---- helpers -------------------------------------------------------------------------------

    private Scene newScene(String cuesJson)
    {
        int bookSourceId = (int) db.bookSourceDao().insert(
                new BookSource(projectId, "book.txt", 100, "UTF-8", new Date()));
        Scene s = new Scene(projectId, bookSourceId, 0, 100);
        s.setSoundCuesJson(cuesJson);
        s.setId((int) db.sceneDao().insert(s));
        return s;
    }

    /** A current generated sound of this book, with its file, as {@link SoundGenRepository} stores it. */
    private AmbienceAsset generatedRow(Want w)
    {
        String key = SoundGenKeys.effectKey(w.role, w.semanticKey, w.tier);
        File dir = SoundGenRepository.projectDir(context, projectId);
        File file = new File(dir, SoundGenRepository.fileName(key));
        try
        {
            assertTrue(dir.isDirectory() || dir.mkdirs());
            Files.write(file.toPath(), new byte[]{1, 2, 3});
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
        AmbienceAsset row = new AmbienceAsset(projectId, key, "bed".equals(w.role) ? "BED" : "ONESHOT", w.tier,
                file.getAbsolutePath(), 0, 0, "GENERATED", "SA3-Generated", SoundGenKeys.provenance(null));
        row.setSemanticKey(w.semanticKey);
        row.setBundleId("generated");
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }

    private AmbienceAsset bundledRow(String semanticKey, String category)
    {
        return bundledRow(semanticKey, category, "core");
    }

    /** A pack sound of an owned bundle. */
    private AmbienceAsset bundledRow(String semanticKey, String category, String bundleId)
    {
        if (db.soundBundleDao().getByBundleId(bundleId) == null)
        {
            SoundBundle bundle = new SoundBundle(bundleId);
            bundle.setOwned(true);
            db.soundBundleDao().insert(bundle);
        }
        AmbienceAsset row = new AmbienceAsset(null, bundleId + "_" + semanticKey, category, 2,
                "ambience/" + bundleId + "/" + semanticKey + ".ogg", 0, 0, "BUNDLED", "CC0", "test");
        row.setSemanticKey(semanticKey);
        row.setBundleId(bundleId);
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }

    /** What a batch that found every given sound reports. */
    private static Outcome outcomeOf(AmbienceAsset... rows)
    {
        Map<Want, AmbienceAsset> assets = new HashMap<>();
        for (AmbienceAsset row : rows)
        {
            String[] key = row.getEffectKey().split(":");   // gen:<role>:<semantic key>:<tier>
            assets.put(new Want(key[1], key[2], Integer.parseInt(key[3])), row);
        }
        return new Outcome(assets, 0, assets.size(), 0);
    }

    private static SceneLayer layerOf(List<SceneLayer> layers, String role)
    {
        for (SceneLayer layer : layers)
        {
            if (role.equals(layer.getRole()))
            {
                return layer;
            }
        }
        throw new AssertionError("no " + role + " layer in " + layers.size() + " layer(s)");
    }

    /** The bar's position at the last callback before the first one that showed {@code caption}. */
    private double shownBeforeTheFirstWait(String caption)
    {
        double before = Double.NaN;
        for (Shown s : shown)
        {
            if (caption.equals(s.caption))
            {
                return before;
            }
            before = s.within;
        }
        throw new AssertionError("never shown: " + caption);
    }

    /** One call of the job's progress callback. */
    private static final class Shown
    {
        final double within;
        final String caption;
        final boolean waiting;
        /** The generator card at that moment. */
        final SoundGenActivity.State card;

        Shown(double within, String caption, boolean waiting, SoundGenActivity.State card)
        {
            this.within = within;
            this.caption = caption;
            this.waiting = waiting;
            this.card = card;
        }
    }

    /** No big model is loaded, except the analysis model for the first {@code analysisLoadedForAsks} asks. */
    private static final class FakeProbe implements BigModelGate.Probe
    {
        volatile int analysisLoadedForAsks;
        private final AtomicInteger asked = new AtomicInteger();

        @Override
        public boolean analysisModelLoaded()
        {
            return asked.incrementAndGet() <= analysisLoadedForAsks;
        }

        @Override
        public boolean kittenLoaded()
        {
            return false;
        }

        @Override
        public void releaseKittenBlocking()
        {
        }
    }

    /** A phone that reads severe for its next {@code severeReads} reads, then cool. A sleep only moves the clock. */
    private static final class FakeHeat implements SoundGenRepository.Heat
    {
        final AtomicInteger severeReads = new AtomicInteger();
        private final AtomicLong now = new AtomicLong(1_000_000);

        @Override
        public int thermalStatus()
        {
            return severeReads.getAndUpdate(n -> Math.max(0, n - 1)) > 0 ? 3 : 0;
        }

        @Override
        public double batteryCelsius()
        {
            return Double.NaN;
        }

        @Override
        public long nowMs()
        {
            return now.get();
        }

        @Override
        public void sleep(long millis)
        {
            now.addAndGet(millis);
        }
    }

    /** Stereo noise per request, reporting its progress stage by stage as the real engine does. */
    private static final class FakeEngine implements SoundGenRepository.ClipEngine
    {
        private static final int SR = 44100;
        static final int STEPS = 8;

        final AtomicInteger calls = new AtomicInteger();
        /** The thread count each call was given, in order. */
        final List<Integer> threads = Collections.synchronizedList(new ArrayList<>());
        volatile Exception failure;
        /** One-shots come back silent, which the repository counts as failed. */
        volatile boolean silentOneShots;
        /** The generator card right after each progress callback, in order. */
        final List<SoundGenActivity.State> cards = Collections.synchronizedList(new ArrayList<>());
        /** How far each diffusion step moves the (Robolectric, otherwise standing) clock. */
        volatile long stepMillis;
        /** Called with the step, right before the engine reports each diffusion step of its FIRST sound. */
        volatile IntConsumer beforeFirstSoundsStep;
        /** Set: the batch waits here before it reports anything, and, like native code, ignores an interrupt. */
        volatile CountDownLatch hold;
        final CountDownLatch entered = new CountDownLatch(1);

        @Override
        public List<float[][]> generate(List<Sa3Engine.Request> reqs, int threads, Sa3Engine.Progress p)
                throws Exception
        {
            calls.incrementAndGet();
            this.threads.add(threads);
            if (failure != null)
            {
                throw failure;
            }
            entered.countDown();
            CountDownLatch held = hold;
            while (held != null && held.getCount() > 0)
            {
                try
                {
                    held.await();
                }
                catch (InterruptedException ignored)
                {
                    // the caller left; the engine does not notice
                }
            }
            int n = reqs.size();
            for (int i = 0; i < n; i++)
            {
                p.onStage(Sa3Engine.Stage.TEXT, i, n, 0, 0);
                cards.add(SoundGenActivity.current());
            }
            for (int i = 0; i < n; i++)
            {
                for (int step = 1; step <= STEPS; step++)
                {
                    IntConsumer hook = beforeFirstSoundsStep;
                    if (hook != null && i == 0)
                    {
                        hook.accept(step);
                    }
                    p.onStage(Sa3Engine.Stage.DIFFUSION, i, n, step, STEPS);
                    cards.add(SoundGenActivity.current());
                    if (stepMillis > 0)
                    {
                        ShadowSystemClock.advanceBy(Duration.ofMillis(stepMillis));   // the step's work
                    }
                }
            }
            List<float[][]> clips = new ArrayList<>();
            for (int i = 0; i < n; i++)
            {
                p.onStage(Sa3Engine.Stage.DECODE, i, n, 0, 0);
                cards.add(SoundGenActivity.current());
                boolean oneShot = reqs.get(i).seconds < 10;
                clips.add(noise(reqs.get(i), oneShot && silentOneShots ? 0f : 0.1f));
            }
            return clips;
        }

        private static float[][] noise(Sa3Engine.Request req, float amplitude)
        {
            int frames = Math.round(req.seconds * SR);
            int sounding = req.seconds < 10 ? Math.min(frames, SR) : frames;   // a one-shot rings for a second
            Random random = new Random(req.seed);
            float[][] clip = new float[2][frames];
            for (int i = 0; i < sounding; i++)
            {
                clip[0][i] = (random.nextFloat() * 2 - 1) * amplitude;
                clip[1][i] = (random.nextFloat() * 2 - 1) * amplitude;
            }
            return clip;
        }
    }
}
