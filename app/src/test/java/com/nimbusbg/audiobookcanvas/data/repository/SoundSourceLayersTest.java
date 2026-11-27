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
import com.nimbusbg.soundgen.Sa3Engine;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link SceneSoundSource} over an in-memory Room database: which assets a scene's layers point at
 * for each sound source, and what a scene job does and shows while its sounds are generated (a fake
 * engine, no native code).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SoundSourceLayersTest
{
    private static final String CUES = "["
            + "{\"key\":\"desert\",\"role\":\"bed\",\"intensity\":7,\"prominence\":5},"
            + "{\"key\":\"footsteps\",\"role\":\"oneshot\",\"intensity\":4,\"prominence\":4}]";
    private static final Want DESERT_BED = new Want("bed", "desert", 3);
    private static final Want FOOTSTEPS = new Want("oneshot", "footsteps", 2);

    private Context context;
    private AudiobookProjectDatabase db;
    private int projectId;
    private Scene scene;
    private FakeEngine engine;
    private FakeProbe probe;
    private SceneSoundSource source;
    private final List<Shown> shown = Collections.synchronizedList(new ArrayList<>());
    private final SceneSoundSource.Progress progress =
            (within, caption, waiting) -> shown.add(new Shown(within, caption, waiting));

    @Before
    public void setUp()
    {
        BigModelGate.resetForTest();
        BigModelGate.setRecheckMillisForTest(20);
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
        SoundGenRepository generator = new SoundGenRepository(context, db, engine, probe);
        source = new SceneSoundSource(context, db, () -> generator);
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
                + "{\"key\":\"desert\",\"role\":\"bed\",\"intensity\":8,\"prominence\":5}]");
        AmbienceAsset desert = generatedRow(DESERT_BED);
        AmbienceAsset forest = generatedRow(new Want("bed", "forest", 2));
        AmbienceAsset cave = generatedRow(new Want("bed", "cave", 2));

        source.writeLayersForSource(projectId, crowded, true, outcomeOf(desert, forest, cave));

        List<Integer> assetIds = new ArrayList<>();
        for (SceneLayer layer : db.sceneLayerDao().getLayersForScene(crowded.getId()))
        {
            assetIds.add(layer.getAssetId());
        }
        Collections.sort(assetIds);
        List<Integer> expected = new ArrayList<>();
        Collections.addAll(expected, desert.getId(), forest.getId(), cave.getId());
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
        assertEquals("the count never restarts with the engine's stages", java.util.Arrays.asList(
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
        });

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
            }
        }
        assertTrue("the wait for the analysis model was shown", seen);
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

    /** One call of the job's progress callback. */
    private static final class Shown
    {
        final double within;
        final String caption;
        final boolean waiting;

        Shown(double within, String caption, boolean waiting)
        {
            this.within = within;
            this.caption = caption;
            this.waiting = waiting;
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

    /** Stereo noise per request, reporting its progress stage by stage as the real engine does. */
    private static final class FakeEngine implements SoundGenRepository.ClipEngine
    {
        private static final int SR = 44100;
        private static final int STEPS = 2;

        final AtomicInteger calls = new AtomicInteger();
        volatile Exception failure;
        /** One-shots come back silent, which the repository counts as failed. */
        volatile boolean silentOneShots;

        @Override
        public List<float[][]> generate(List<Sa3Engine.Request> reqs, Sa3Engine.Progress p) throws Exception
        {
            calls.incrementAndGet();
            if (failure != null)
            {
                throw failure;
            }
            int n = reqs.size();
            for (int i = 0; i < n; i++)
            {
                p.onStage(Sa3Engine.Stage.TEXT, i, n, 0, 0);
            }
            for (int i = 0; i < n; i++)
            {
                for (int step = 1; step <= STEPS; step++)
                {
                    p.onStage(Sa3Engine.Stage.DIFFUSION, i, n, step, STEPS);
                }
            }
            List<float[][]> clips = new ArrayList<>();
            for (int i = 0; i < n; i++)
            {
                p.onStage(Sa3Engine.Stage.DECODE, i, n, 0, 0);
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
