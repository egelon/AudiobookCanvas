package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.util.Log;

import androidx.preference.PreferenceManager;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenAudioTest;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenKeys;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenPrompts;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Outcome;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.audiobookcanvas.util.CooldownPolicy;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.soundgen.Sa3Engine;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.function.IntToDoubleFunction;
import java.util.function.LongToIntFunction;

/**
 * {@link SoundGenRepository} over an in-memory Room database and a fake engine (no native code): what
 * is generated, what is reused, what counts as failed, and that the big-model lease is always given
 * back.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SoundGenRepositoryTest
{
    /**
     * Every test here goes through the one engine thread and the big-model lease, and blocks on
     * them: a regression there must fail the test, not hang the build.
     */
    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private static final int SR = 44100;
    private static final long SOON_MS = 10_000;

    private static final byte[] OLD_SOUND = "the old generator's sound".getBytes(StandardCharsets.UTF_8);
    private static final String ELEVENLABS_LICENSE = "BYO-key (user ElevenLabs account)";
    private static final String ELEVENLABS_PROVENANCE =
            "elevenlabs:/v1/sound-generation durationMs=30000 prompt=desert wind";

    private static final Want DESERT_BED = new Want("bed", "desert", 3);
    private static final Want FOOTSTEPS = new Want("oneshot", "footsteps", 2);
    private static final Want RAIN_BED = new Want("bed", "rain", 1);
    private static final List<Want> BOTH = Arrays.asList(DESERT_BED, FOOTSTEPS);

    private Context context;
    private AudiobookProjectDatabase db;
    private int projectId;
    private FakeEngine engine;
    private FakeProbe probe;
    private FakeHeat heat;
    private SoundGenRepository repo;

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
        projectId = newProject();
        engine = new FakeEngine();
        probe = new FakeProbe();
        heat = new FakeHeat();
        repo = new SoundGenRepository(context, db, engine, probe, heat);
    }

    @After
    public void tearDown()
    {
        BigModelGate.resetForTest();
        SoundGenActivity.idle();
        db.close();
    }

    // ---- the brief's cases -------------------------------------------------------------------

    @Test
    public void generatesMissingOnceThenReuses() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, "fantasy", null);

        assertEquals(2, first.generated);
        assertEquals(0, first.reused);
        assertEquals(0, first.failed);
        assertEquals(1, engine.calls.get());
        assertTrue("the lease is held while the engine runs", engine.leaseHeldDuringCall);
        assertFalse(BigModelGate.isGeneratorActive());
        for (Want w : BOTH)
        {
            File f = new File(first.assets.get(w).getFilePath());
            assertTrue(f.getPath(), f.isAbsolute() && f.isFile());
            Wav wav = Wav.read(f);
            assertEquals("stereo", 2, wav.channels);
            assertEquals(SR, wav.sampleRate);
            assertEquals(16, wav.bits);
        }

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, "fantasy", null);

        assertEquals(0, second.generated);
        assertEquals(2, second.reused);
        assertEquals(0, second.failed);
        assertEquals("no new engine call", 1, engine.calls.get());
        assertEquals(first.assets.get(DESERT_BED).getId(), second.assets.get(DESERT_BED).getId());
        assertEquals(first.assets.get(FOOTSTEPS).getId(), second.assets.get(FOOTSTEPS).getId());
    }

    @Test
    public void rowFields() throws Exception
    {
        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, "fantasy", null);

        AmbienceAsset bed = out.assets.get(DESERT_BED);
        assertEquals("GENERATED", bed.getSource());
        assertEquals("desert", bed.getSemanticKey());
        assertEquals("BED", bed.getCategory());
        assertEquals(3, bed.getIntensityLevel());
        assertTrue(bed.getProvenance().startsWith(SoundGenKeys.GENERATOR_ID));
        assertEquals(SoundGenKeys.GENERATOR_ID + "|genre=fantasy", bed.getProvenance());
        assertEquals(Integer.valueOf(projectId), bed.getProjectId());
        assertEquals("gen:bed:desert:3", bed.getEffectKey());
        assertEquals("SA3-Generated", bed.getLicense());
        assertEquals("generated", bed.getBundleId());
        assertEquals(0.0, bed.getValence(), 0.0);
        assertEquals(0.0, bed.getArousal(), 0.0);
        // ':' is not legal in a Windows file name, so the key's colons become underscores.
        File dir = new File(new File(context.getFilesDir(), "ambience_gen"), String.valueOf(projectId));
        assertEquals(new File(dir, "gen_bed_desert_3.wav").getAbsolutePath(), bed.getFilePath());

        AmbienceAsset shot = out.assets.get(FOOTSTEPS);
        assertEquals("ONESHOT", shot.getCategory());
        assertEquals("footsteps", shot.getSemanticKey());
        assertEquals(2, shot.getIntensityLevel());
        assertEquals("gen:oneshot:footsteps:2", shot.getEffectKey());
        assertEquals(new File(dir, "gen_oneshot_footsteps_2.wav").getAbsolutePath(), shot.getFilePath());

        // The assets handed back carry the ids of the stored rows (scene layers point at them).
        List<AmbienceAsset> rows = db.ambienceAssetDao().getForProject(projectId);
        assertEquals(2, rows.size());
        assertNotEquals(0, bed.getId());
        assertEquals(bed.getId(), rowFor(rows, "gen:bed:desert:3").getId());
        assertEquals(shot.getId(), rowFor(rows, "gen:oneshot:footsteps:2").getId());
        assertEquals("GENERATED", rowFor(rows, "gen:bed:desert:3").getSource());
    }

    /** Review Focus 2: a row whose file is gone counts as not generated. */
    @Test
    public void missingFileRegenerates() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        File bedFile = new File(first.assets.get(DESERT_BED).getFilePath());
        assertTrue(bedFile.delete());

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, second.generated);
        assertEquals(1, second.reused);
        assertEquals(0, second.failed);
        assertEquals(2, engine.calls.get());
        assertEquals("only the bed is asked for again", 3, engine.requests.size());
        assertTrue(bedFile.isFile());
        assertEquals("the dead row is replaced, not kept beside the new one",
                2, db.ambienceAssetDao().getForProject(projectId).size());
        assertNotEquals(first.assets.get(DESERT_BED).getId(), second.assets.get(DESERT_BED).getId());
    }

    @Test
    public void staleGeneratorIdRegenerates() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset old = first.assets.get(DESERT_BED);
        File bedFile = makeStale(old);

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, second.generated);
        assertEquals(1, second.reused);
        List<AmbienceAsset> rows = db.ambienceAssetDao().getForProject(projectId);
        assertEquals(2, rows.size());
        for (AmbienceAsset row : rows)
        {
            assertNotEquals("the old row is deleted", old.getId(), row.getId());
            assertTrue(SoundGenKeys.isCurrent(row));
        }
        assertEquals("the old file is replaced by a real WAV", 2, Wav.read(bedFile).channels);
    }

    /** An out-of-date sound is still playable: it goes only once its replacement is stored. */
    @Test
    public void staleRowReplacedAfterSuccess() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset old = first.assets.get(DESERT_BED);
        File bedFile = makeStale(old);
        AtomicReference<String> whileTheEngineWorks = new AtomicReference<>();
        engine.clipFor = req -> {
            whileTheEngineWorks.set("old row " + hasRow(old.getId()) + ", old file " + holdsOldSound(bedFile));
            return FakeEngine.sound(req);
        };

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals("old row true, old file true", whileTheEngineWorks.get());
        assertEquals(1, second.generated);
        assertEquals(1, second.reused);
        AmbienceAsset fresh = second.assets.get(DESERT_BED);
        assertNotEquals("the outcome hands back the new row", old.getId(), fresh.getId());
        assertTrue(SoundGenKeys.isCurrent(fresh));
        assertTrue(hasRow(fresh.getId()));
        assertFalse("the old row goes once the new one is stored", hasRow(old.getId()));
        assertEquals(2, db.ambienceAssetDao().getForProject(projectId).size());
        assertEquals(bedFile.getAbsolutePath(), fresh.getFilePath());
        assertEquals("the old file's content is replaced by the new WAV", 2, Wav.read(bedFile).channels);
    }

    /**
     * A leftover out-of-date row beside its stored replacement (same key, same file) is cleared away
     * by a call that has something to generate, on the engine thread.
     */
    @Test
    public void staleRowBesideItsReplacementIsDroppedAndTheSharedFileKept() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset current = first.assets.get(DESERT_BED);
        AmbienceAsset leftover = leftoverRowBeside(current);

        Outcome second = repo.ensureGeneratedSync(projectId, Arrays.asList(DESERT_BED, FOOTSTEPS, RAIN_BED), null,
                null);

        assertEquals(2, second.reused);
        assertEquals(1, second.generated);
        assertEquals(2, engine.calls.get());
        assertEquals(current.getId(), second.assets.get(DESERT_BED).getId());
        assertFalse(hasRow(leftover.getId()));
        assertEquals("the file belongs to the current row too", 2, Wav.read(new File(current.getFilePath())).channels);
    }

    /**
     * A call that only reuses reads and does nothing else: the same leftover row stays (the next call
     * that generates for its key clears it away), and the current row is the one handed back.
     */
    @Test
    public void pureReuseDeletesNothing() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset current = first.assets.get(DESERT_BED);
        AmbienceAsset leftover = leftoverRowBeside(current);

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(2, second.reused);
        assertEquals(0, second.generated);
        assertEquals(0, second.failed);
        assertEquals(1, engine.calls.get());
        assertEquals(current.getId(), second.assets.get(DESERT_BED).getId());
        assertTrue("a call that only reuses deletes nothing", hasRow(leftover.getId()));
        assertEquals(3, db.ambienceAssetDao().getForProject(projectId).size());
        assertEquals(2, Wav.read(new File(current.getFilePath())).channels);
    }

    @Test
    public void staleRowKeptWhenBatchFails() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset old = first.assets.get(DESERT_BED);
        File bedFile = makeStale(old);
        engine.failure = new IOException("the sound model is not installed");

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(0, second.generated);
        assertEquals(1, second.reused);
        assertEquals(1, second.failed);
        assertNull("a stale sound is not handed out as the wanted one", second.assets.get(DESERT_BED));
        assertTrue("the old row survives a failed batch", hasRow(old.getId()));
        assertTrue("and so does its file", holdsOldSound(bedFile));
        assertEquals(2, db.ambienceAssetDao().getForProject(projectId).size());
    }

    @Test
    public void staleRowKeptWhenItsNewClipIsUnusable() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset old = first.assets.get(DESERT_BED);
        File bedFile = makeStale(old);
        engine.clipFor = req -> {
            float[][] clip = FakeEngine.sound(req);
            clip[0][7] = Float.NaN;
            return clip;
        };

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, second.failed);
        assertTrue(hasRow(old.getId()));
        assertTrue(holdsOldSound(bedFile));
    }

    /** Only the keys a call asks for are looked at: another scene's out-of-date sound is not its business. */
    @Test
    public void unwantedStaleRowUntouched() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset old = first.assets.get(DESERT_BED);
        File bedFile = makeStale(old);

        Outcome reuseOnly = repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);
        Outcome generating = repo.ensureGeneratedSync(projectId,
                Collections.singletonList(new Want("bed", "rain", 1)), null, null);

        assertEquals(1, reuseOnly.reused);
        assertEquals(1, generating.generated);
        assertTrue(hasRow(old.getId()));
        assertTrue(holdsOldSound(bedFile));
        assertEquals(3, db.ambienceAssetDao().getForProject(projectId).size());
    }

    /** A wanted key's row whose file is gone is broken whatever made it: an unwanted one is still left alone. */
    @Test
    public void unwantedRowWithAMissingFileUntouched() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset bed = first.assets.get(DESERT_BED);
        assertTrue(new File(bed.getFilePath()).delete());

        repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertTrue(hasRow(bed.getId()));
    }

    /** Rows another generator made carry the same GENERATED tag; they are invisible to this one. */
    @Test
    public void foreignGeneratedRowUntouched() throws Exception
    {
        // What the ElevenLabs path stores for the same sound.
        AmbienceAsset eleven = foreignRow("desert", ELEVENLABS_LICENSE, ELEVENLABS_PROVENANCE, "eleven_desert_3.mp3");
        // This generator's key under another maker's licence, and its licence under another key.
        AmbienceAsset foreignLicence = foreignRow("gen:bed:desert:3", ELEVENLABS_LICENSE, ELEVENLABS_PROVENANCE,
                "foreign_licence.mp3");
        AmbienceAsset foreignKey = foreignRow("desert", "SA3-Generated", "old|genre=", "foreign_key.wav");
        // And a foreign row whose file is gone: still not this generator's to delete.
        AmbienceAsset foreignBroken = foreignRow("gen:bed:desert:3", ELEVENLABS_LICENSE, ELEVENLABS_PROVENANCE,
                "foreign_broken.mp3");
        assertTrue(new File(foreignBroken.getFilePath()).delete());

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals("a foreign row is not reused", 0, out.reused);
        assertEquals(1, out.generated);
        AmbienceAsset made = out.assets.get(DESERT_BED);
        assertEquals("SA3-Generated", made.getLicense());
        for (AmbienceAsset foreign : Arrays.asList(eleven, foreignLicence, foreignKey))
        {
            assertNotEquals(foreign.getId(), made.getId());
            assertTrue(foreign.getFilePath(), hasRow(foreign.getId()));
            assertTrue(foreign.getFilePath(), holdsOldSound(new File(foreign.getFilePath())));
        }
        assertTrue(hasRow(foreignBroken.getId()));
        assertEquals(5, db.ambienceAssetDao().getForProject(projectId).size());
    }

    /** Deleting an asset row deletes the scene layers that point at it: only a stored replacement may cost that. */
    @Test
    public void layersOfAnUnwantedOrFailedStaleSoundSurvive() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset old = first.assets.get(DESERT_BED);
        makeStale(old);
        int bookSourceId = (int) db.bookSourceDao().insert(
                new BookSource(projectId, "book.txt", 100, "UTF-8", new Date()));
        int sceneId = (int) db.sceneDao().insert(new Scene(projectId, bookSourceId, 0, 100));
        db.sceneLayerDao().insert(new SceneLayer(sceneId, old.getId(), "BED", 15, null, 0));

        // Another scene's call, which does not want the bed.
        repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertEquals(1, db.sceneLayerDao().getLayersForScene(sceneId).size());

        // A call that wants it, but cannot make it.
        engine.failure = new IOException("boom");
        repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, db.sceneLayerDao().getLayersForScene(sceneId).size());
        assertEquals(old.getId(), db.sceneLayerDao().getLayersForScene(sceneId).get(0).getAssetId());
    }

    /** Review Focus 4: two scene jobs needing the same new cue at once generate it once. */
    @Test
    public void concurrentCallsGenerateOnce() throws Exception
    {
        engine.delayMs = 150;
        List<Want> wants = Collections.singletonList(FOOTSTEPS);
        CountDownLatch start = new CountDownLatch(1);
        List<Outcome> outcomes = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<Throwable> error = new AtomicReference<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2; i++)
        {
            Thread t = new Thread(() -> {
                try
                {
                    start.await();
                    outcomes.add(new SoundGenRepository(context, db, engine, probe, heat)
                            .ensureGeneratedSync(projectId, wants, null, null));
                }
                catch (Throwable e)
                {
                    error.set(e);
                }
            });
            t.start();
            threads.add(t);
        }
        start.countDown();
        for (Thread t : threads)
        {
            t.join(SOON_MS);
            assertFalse(t.isAlive());
        }

        assertNull(error.get());
        assertEquals("the engine is called once in total", 1, engine.calls.get());
        assertEquals(2, outcomes.size());
        assertEquals(1, outcomes.get(0).generated + outcomes.get(1).generated);
        assertEquals(1, outcomes.get(0).reused + outcomes.get(1).reused);
        assertEquals(outcomes.get(0).assets.get(FOOTSTEPS).getId(), outcomes.get(1).assets.get(FOOTSTEPS).getId());
        assertEquals(1, db.ambienceAssetDao().getForProject(projectId).size());
    }

    @Test
    public void engineFailureCountsFailedNoRow() throws Exception
    {
        engine.failure = new IOException("the sound model is not installed");

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(0, out.generated);
        assertEquals(0, out.reused);
        assertEquals(2, out.failed);
        assertTrue(out.assets.isEmpty());
        assertTrue(db.ambienceAssetDao().getForProject(projectId).isEmpty());
        assertEquals("no .tmp (or any other) file is left", 0, filesOf(projectId).length);
    }

    @Test
    public void releasesGateOnFailure() throws Exception
    {
        engine.failure = new IllegalStateException("boom");

        repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertTrue(engine.leaseHeldDuringCall);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    // ---- the rulings -------------------------------------------------------------------------

    /** A native failure is an Error, not an Exception: it must not escape as one either. */
    @Test
    public void engineErrorCountsFailedAndReleasesTheGate() throws Exception
    {
        engine.error = new UnsatisfiedLinkError("no LiteRt in a JVM test");

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(2, out.failed);
        assertFalse(BigModelGate.isGeneratorActive());

        engine.error = null;
        Outcome next = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals("the engine thread survived it", 2, next.generated);
    }

    /** The re-read after the lease: what another job made while this one waited is reused. */
    @Test
    public void recheckAfterTheGateReusesWhatAppearedMeanwhile() throws Exception
    {
        AtomicInteger asked = new AtomicInteger();
        probe.onAsk = () -> {
            if (asked.getAndIncrement() == 0)
            {
                storeAsAnotherJobWould(DESERT_BED);
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, asked.get());
        assertEquals("nothing left to generate after the re-read", 0, engine.calls.get());
        assertEquals(0, out.generated);
        assertEquals(1, out.reused);
        assertEquals(0, out.failed);
        assertNotNull(out.assets.get(DESERT_BED));
        assertFalse(BigModelGate.isGeneratorActive());
    }

    @Test
    public void nothingMissingNeverTouchesTheGate() throws Exception
    {
        repo.ensureGeneratedSync(projectId, BOTH, null, null);
        probe.asked.set(0);

        Outcome reuse = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        Outcome none = repo.ensureGeneratedSync(projectId, Collections.<Want>emptyList(), null, null);

        assertEquals(2, reuse.reused);
        assertEquals(0, none.generated + none.reused + none.failed);
        assertTrue(none.assets.isEmpty());
        assertEquals("no lease is asked for when nothing is generated", 0, probe.asked.get());
    }

    /**
     * A call that needs nothing generated never queues. Another scene's batch has the engine thread
     * (for minutes, and longer while it cools down or waits for the lease): the call still answers
     * at once, on its own thread, and tells its listener nothing.
     */
    @Test
    public void pureReuseAnswersAtOnceWhileAnotherBatchHoldsTheEngineThread() throws Exception
    {
        storeAsAnotherJobWould(DESERT_BED);
        storeAsAnotherJobWould(FOOTSTEPS);
        CountDownLatch hold = new CountDownLatch(1);
        engine.beforeStage = (stage, i, step) -> awaitThroughInterrupts(hold);
        AtomicReference<Throwable> otherError = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try
            {
                repo.ensureGeneratedSync(projectId, Collections.singletonList(RAIN_BED), null, null);
            }
            catch (Throwable e)
            {
                otherError.set(e);
            }
        });
        other.start();
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<Outcome> reuse = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        try
        {
            assertTrue("the other scene's batch is inside the engine",
                    engine.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
            assertTrue(BigModelGate.isGeneratorActive());
            probe.asked.set(0);
            heat.statusReads.set(0);
            Thread job = new Thread(() -> {
                try
                {
                    reuse.set(repo.ensureGeneratedSync(projectId, BOTH, null, hearingEverything(events)));
                }
                catch (Throwable e)
                {
                    error.set(e);
                }
            });
            job.start();
            job.join(3_000);
            boolean answered = !job.isAlive();
            job.interrupt();   // a call that did queue must not stay behind
            job.join(SOON_MS);

            assertTrue("the call queued behind the other scene's batch", answered);
            assertNull(error.get());
            assertEquals(2, reuse.get().reused);
            assertEquals(0, reuse.get().generated);
            assertEquals(0, reuse.get().failed);
            assertNotNull(reuse.get().assets.get(DESERT_BED));
            assertNotNull(reuse.get().assets.get(FOOTSTEPS));
            assertTrue("no status of any kind: " + events, events.isEmpty());
            assertEquals("no lease is asked for", 0, probe.asked.get());
            assertEquals("the phone's heat is not read", 0, heat.statusReads.get());
            assertTrue("the other batch still holds the lease", BigModelGate.isGeneratorActive());
        }
        finally
        {
            hold.countDown();
            other.join(SOON_MS);
        }
        assertFalse(other.isAlive());
        assertNull(otherError.get());
        assertEquals("only the other scene's batch ran", 1, engine.calls.get());
    }

    /**
     * A call that has something to generate may stand behind another batch, which tells it nothing:
     * so it hears, once and on its own thread, that it queues, before anything else.
     */
    @Test
    public void aCallThatHasToGenerateHearsThatItQueuesBeforeItBlocks() throws Exception
    {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<Thread> queuedOn = new AtomicReference<>();
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onQueued()
            {
                queuedOn.set(Thread.currentThread());
                events.add("queued, engine calls so far: " + engine.calls.get());
            }

            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                events.add("wait " + r);
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                events.add("engine");
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, listener);

        assertEquals(2, out.generated);
        assertEquals("queued, engine calls so far: 0", events.get(0));
        assertEquals("told once", 1, Collections.frequency(events, "queued, engine calls so far: 0"));
        assertEquals("on the caller's own thread", Thread.currentThread(), queuedOn.get());
        assertTrue(events.toString(), events.contains("engine"));

        events.clear();
        Outcome reuse = repo.ensureGeneratedSync(projectId, BOTH, null, listener);

        assertEquals(2, reuse.reused);
        assertTrue("a call that only reuses does not queue: " + events, events.isEmpty());
    }

    @Test
    public void duplicateWantsAreGeneratedOnce() throws Exception
    {
        Outcome out = repo.ensureGeneratedSync(projectId,
                Arrays.asList(FOOTSTEPS, new Want("oneshot", "footsteps", 2)), null, null);

        assertEquals(1, out.generated);
        assertEquals(1, engine.requests.size());
    }

    @Test
    public void requestsCarryPromptLengthAndSeed() throws Exception
    {
        repo.ensureGeneratedSync(projectId, BOTH, "fantasy", null);

        assertEquals(2, engine.requests.size());
        Sa3Engine.Request bed = engine.requests.get(0);
        assertEquals(SoundGenPrompts.build("bed", "desert", 3, "fantasy"), bed.prompt);
        assertTrue(bed.prompt, bed.prompt.startsWith("intense ") && bed.prompt.endsWith(", fantasy"));
        assertEquals(65.38f, bed.seconds, 0f);
        assertEquals(65.38f, SoundGenRepository.BED_SECONDS, 0f);
        assertEquals("a bed fills DiT rung 704 exactly", 704, Sa3Engine.latents(bed.seconds));
        assertEquals("704 latents is a rung, not a length padded up to one", 704, Sa3Engine.ditRung(704));
        assertEquals(SoundGenKeys.seed(projectId, "gen:bed:desert:3"), bed.seed);

        Sa3Engine.Request shot = engine.requests.get(1);
        assertEquals(SoundGenPrompts.build("oneshot", "footsteps", 2, "fantasy"), shot.prompt);
        assertEquals(4.45f, shot.seconds, 0f);
        assertEquals("a one-shot fills DiT rung 48 exactly", 48, Sa3Engine.latents(shot.seconds));
        assertEquals(SoundGenKeys.seed(projectId, "gen:oneshot:footsteps:2"), shot.seed);
    }

    @Test
    public void bedIsLoopedAndOneShotTrimmedBothAtPackLoudness() throws Exception
    {
        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        // Bed: level over its whole 65.38 s, so all 65 whole seconds are kept; the 2 s crossfade is
        // folded away, whole-clip RMS at -21 dBFS.
        Wav bed = Wav.read(new File(out.assets.get(DESERT_BED).getFilePath()));
        assertEquals(65 * SR - 88200, bed.frames);
        assertEquals(-21.0, bed.rmsDbfs(0, bed.frames), 0.2);

        // One-shot: the fake's sound lasts 1 s; the silence after it is cut (plus the 50 ms fade),
        // and its sounding part sits at -13 dBFS.
        Wav shot = Wav.read(new File(out.assets.get(FOOTSTEPS).getFilePath()));
        assertEquals(SR + 2205, shot.frames);
        assertEquals(-13.0, shot.rmsDbfs(0, SR), 0.2);
    }

    // ---- beds: only the steady part is looped -------------------------------------------------

    /**
     * The shape the model gives about half its beds: a fade-in over the first 2 s and a tail that
     * falls 6 dB every second from 56 s on. Only seconds 2..56 are within 3 dB of the body.
     */
    @Test
    public void bedWithFadeInAndDecayIsCroppedToItsSteadyPart() throws Exception
    {
        engine.clipFor = req -> req.seconds < 10 ? FakeEngine.sound(req) : FakeEngine.shaped(req,
                second -> second == 0 ? -20 : second == 1 ? -8 : second < 56 ? 0 : -6 * (second - 55));

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(2, out.generated);
        assertEquals(0, out.failed);
        Wav bed = Wav.read(new File(out.assets.get(DESERT_BED).getFilePath()));
        int steadyFrames = (56 - 2) * SR;
        assertEquals("the steady part, less the 2 s folded into the loop", steadyFrames - 88200, bed.frames);
        double middle = bed.rmsDbfs(bed.frames / 2, bed.frames / 2 + SR);
        assertEquals("the loop ends as loud as its middle", middle, bed.rmsDbfs(bed.frames - SR, bed.frames), 1.5);
        assertEquals("and starts as loud", middle, bed.rmsDbfs(0, SR), 1.5);
        assertEquals(-21.0, bed.rmsDbfs(0, bed.frames), 0.2);
        assertEquals("a long steady part is not worth a warning", 0, warnings().size());
    }

    /** Loud and 10 dB quieter in turn, 8 s each: nothing is level for the 12 s a loop needs. */
    @Test
    public void bedSteadyForOnlyEightSecondsFailsAndLeavesNothing() throws Exception
    {
        engine.clipFor = req -> req.seconds < 10 ? FakeEngine.sound(req)
                : FakeEngine.shaped(req, second -> (second / 8) % 2 == 0 ? 0 : -10);

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, out.failed);
        assertEquals("the one-shot of the same batch is not affected", 1, out.generated);
        assertNull(out.assets.get(DESERT_BED));
        assertNotNull(out.assets.get(FOOTSTEPS));
        assertEquals(1, db.ambienceAssetDao().getForProject(projectId).size());
        assertEquals("only the one-shot's file: no bed .wav, no .tmp", 1, filesOf(projectId).length);
    }

    /** The limit itself: 12 s of steady sound makes a loop (of 10 s), 11 s does not. */
    @Test
    public void bedSteadyForTwelveSecondsIsKeptAndElevenFails() throws Exception
    {
        engine.clipFor = req -> FakeEngine.shaped(req, second -> (second / 12) % 2 == 0 ? 0 : -10);
        Outcome twelve = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, twelve.generated);
        assertEquals(12 * SR - 88200, Wav.read(new File(twelve.assets.get(DESERT_BED).getFilePath())).frames);

        Want wind = new Want("bed", "wind", 2);
        engine.clipFor = req -> FakeEngine.shaped(req, second -> (second / 11) % 2 == 0 ? 0 : -10);
        Outcome eleven = repo.ensureGeneratedSync(projectId, Collections.singletonList(wind), null, null);

        assertEquals(1, eleven.failed);
        assertNull(eleven.assets.get(wind));
        assertEquals("only the first bed's row", 1, db.ambienceAssetDao().getForProject(projectId).size());
    }

    /** Between 12 and 20 s the bed is used, and the log says that its loop is short. */
    @Test
    public void bedSteadyForFifteenSecondsIsKeptWithAWarning() throws Exception
    {
        engine.clipFor = req -> FakeEngine.shaped(req, second -> (second / 15) % 2 == 0 ? 0 : -10);

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, out.generated);
        Wav bed = Wav.read(new File(out.assets.get(DESERT_BED).getFilePath()));
        assertEquals(15 * SR - 88200, bed.frames);
        assertEquals(-21.0, bed.rmsDbfs(0, bed.frames), 0.2);
        assertEquals(1, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains(DESERT_BED.toString()));
    }

    /** A level 20 s is long enough to say nothing about. */
    @Test
    public void bedSteadyForTwentySecondsIsKeptWithoutAWarning() throws Exception
    {
        engine.clipFor = req -> FakeEngine.shaped(req, second -> (second / 20) % 2 == 0 ? 0 : -10);

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, out.generated);
        assertEquals(20 * SR - 88200, Wav.read(new File(out.assets.get(DESERT_BED).getFilePath())).frames);
        assertEquals(0, warnings().size());
    }

    /**
     * A sound that stops after 25 s and leaves 40 s of hiss at -80 dBFS: the 25 s are the clip's loud
     * part, so they are the bed. (Measured against the median, the hiss would have been.)
     */
    @Test
    public void bedThatStopsEarlyKeepsItsSoundingPart() throws Exception
    {
        engine.clipFor = req -> FakeEngine.shaped(req, second -> second < 25 ? 0 : -55.2);   // 0.1 -> 0.000173

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, out.generated);
        assertEquals("one take is enough", 1, engine.calls.get());
        Wav bed = Wav.read(new File(out.assets.get(DESERT_BED).getFilePath()));
        assertEquals(25 * SR - 88200, bed.frames);
        assertEquals(-21.0, bed.rmsDbfs(0, bed.frames), 0.2);
        assertEquals("the loop ends on the sound, not on the hiss", -21.0, bed.rmsDbfs(bed.frames - SR, bed.frames), 1.5);
    }

    /**
     * 10 s of sound and 55 s of hiss at -80 dBFS: now the hiss is the reference and the longest level
     * part, and normalizing would lift it by 59 dB into a bed. The clip as a whole is loud enough to
     * pass the raw check, so the part that is kept is judged too. Both takes are like that here.
     */
    @Test
    public void bedWhoseSteadyPartIsDeadAirFails() throws Exception
    {
        engine.clipFor = req -> FakeEngine.shaped(req, second -> second < 10 ? 0 : -55.2);

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, out.failed);
        assertEquals(0, out.generated);
        assertEquals(0, db.ambienceAssetDao().getForProject(projectId).size());
        assertEquals(0, filesOf(projectId).length);
    }

    /**
     * The shape that the median rule rejected on the phone: 13 s of fade-in, a 27 s plateau, 25 s of
     * decay. The plateau (with the first two seconds of the decay: seconds 13..41) is the bed.
     */
    @Test
    public void bedThatIsMostlyFadeKeepsItsPlateau() throws Exception
    {
        engine.clipFor = req -> FakeEngine.shaped(req,
                second -> SoundGenAudioTest.DESERT_65S_DBFS[Math.min(second, 64)] + 23.6);   // loudest second at 0 dB

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, out.generated);
        assertEquals("kept at the first take", 1, engine.calls.get());
        Wav bed = Wav.read(new File(out.assets.get(DESERT_BED).getFilePath()));
        assertEquals((42 - 13) * SR - 88200, bed.frames);
        for (int s = 0; s < bed.frames / SR; s++)
        {
            assertEquals("second " + s + " of the loop", -21.0, bed.rmsDbfs(s * SR, (s + 1) * SR), 3.0);
        }
        assertEquals("27 s is not a short loop", 0, warnings().size());
    }

    // ---- beds: one more take for a bed with no steady part -------------------------------------

    /** A swell and nothing else: it rises 2 dB a second to second 32 and falls again. No 12 s are level. */
    private static float[][] allSlope(Sa3Engine.Request req)
    {
        return FakeEngine.shaped(req, second -> -2.0 * Math.abs(second - 32));
    }

    @Test
    public void bedWithNoSteadyPartIsGeneratedAgainWithTheNextSeedAndStored() throws Exception
    {
        long firstSeed = SoundGenKeys.seed(projectId, "gen:bed:desert:3");
        engine.clipFor = req -> req.seed == firstSeed ? allSlope(req) : FakeEngine.sound(req);
        List<String> heard = Collections.synchronizedList(new ArrayList<>());
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                heard.add(done + "/" + total + " " + current + " " + stage + " " + step + "/" + steps);
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, "fantasy", listener);

        assertEquals(2, out.generated);
        assertEquals(0, out.failed);
        assertEquals("the batch, then the rejected bed alone", 2, engine.calls.get());
        assertEquals(3, engine.requests.size());
        Sa3Engine.Request first = engine.requests.get(0);
        Sa3Engine.Request again = engine.requests.get(2);
        assertEquals(firstSeed, first.seed);
        assertEquals("the next seed", firstSeed + 1, again.seed);
        assertEquals("the same sound is asked for", first.prompt, again.prompt);
        assertEquals(65.38f, again.seconds, 0f);
        assertTrue("the second take runs under the same lease", engine.leaseHeldDuringCall);
        assertFalse(BigModelGate.isGeneratorActive());

        AmbienceAsset bed = out.assets.get(DESERT_BED);
        assertEquals(1, rowsFor("gen:bed:desert:3"));
        Wav wav = Wav.read(new File(bed.getFilePath()));
        assertEquals("the second take is level over its 65 whole seconds", 65 * SR - 88200, wav.frames);
        assertEquals("the one-shot of the first batch is stored once", 1, rowsFor("gen:oneshot:footsteps:2"));
        // The second batch reports like any batch: its own three stages, counting its one bed.
        assertEquals(Arrays.asList(
                "0/1 bed:desert:3 TEXT 0/0",
                "0/1 bed:desert:3 DIFFUSION 1/2",
                "0/1 bed:desert:3 DIFFUSION 2/2",
                "0/1 bed:desert:3 DECODE 0/0"), heard.subList(8, heard.size()));
        // Both takes are in the log: the first one's rejection, and what the second one kept.
        assertEquals(1, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains("take 1 of 2"));
        assertTrue(infos().toString(), infos().get(infos().size() - 1).contains("take 2 of 2"));
    }

    @Test
    public void bedWithNoSteadyPartInEitherTakeFailsAfterExactlyTwoAttempts() throws Exception
    {
        engine.clipFor = req -> req.seconds < 10 ? FakeEngine.sound(req) : allSlope(req);

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, out.failed);
        assertEquals(1, out.generated);
        assertNull(out.assets.get(DESERT_BED));
        assertEquals("two attempts, not three", 2, engine.calls.get());
        assertEquals("the batch of two, then the bed alone", 3, engine.requests.size());
        long firstSeed = SoundGenKeys.seed(projectId, "gen:bed:desert:3");
        assertEquals(firstSeed, engine.requests.get(0).seed);
        assertEquals(firstSeed + 1, engine.requests.get(2).seed);
        assertEquals(0, rowsFor("gen:bed:desert:3"));
        assertEquals("only the one-shot's file: no bed .wav, no .tmp", 1, filesOf(projectId).length);
        assertEquals("each take's rejection is logged", 2, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains("take 1 of 2"));
        assertTrue(warnings().get(1), warnings().get(1).contains("take 2 of 2"));
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /** Only a bed with no steady part gets a second take: a NaN clip or a one-shot never does. */
    @Test
    public void otherFailuresAreNotGeneratedAgain() throws Exception
    {
        engine.clipFor = req -> {
            float[][] clip = FakeEngine.sound(req);
            clip[0][7] = Float.NaN;
            return clip;
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(2, out.failed);
        assertEquals(1, engine.calls.get());
    }

    /** The engine fails on the second take: the bed counts as failed, what the first batch stored stays. */
    @Test
    public void aFailingSecondTakeCostsOnlyTheRejectedBed() throws Exception
    {
        engine.clipFor = req -> {
            if (req.seconds < 10)
            {
                return FakeEngine.sound(req);
            }
            engine.failure = new IOException("engine gone");   // from the next call on
            return allSlope(req);
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, out.generated);
        assertEquals(1, out.failed);
        assertNotNull(out.assets.get(FOOTSTEPS));
        assertNull(out.assets.get(DESERT_BED));
        assertEquals(2, engine.calls.get());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /** An out-of-date bed stays until a take of its replacement is stored, the second take included. */
    @Test
    public void staleBedIsReplacedByTheSecondTake() throws Exception
    {
        Outcome first = repo.ensureGeneratedSync(projectId, BOTH, null, null);
        AmbienceAsset old = first.assets.get(DESERT_BED);
        File bedFile = makeStale(old);
        long firstSeed = SoundGenKeys.seed(projectId, "gen:bed:desert:3");
        List<String> duringTakes = Collections.synchronizedList(new ArrayList<>());
        engine.clipFor = req -> {
            duringTakes.add("old row " + hasRow(old.getId()) + ", old file " + holdsOldSound(bedFile));
            return req.seed == firstSeed ? allSlope(req) : FakeEngine.sound(req);
        };

        Outcome second = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(Arrays.asList("old row true, old file true", "old row true, old file true"), duringTakes);
        assertEquals(1, second.generated);
        assertEquals(1, second.reused);
        assertFalse("replaced by the second take", hasRow(old.getId()));
        assertTrue(SoundGenKeys.isCurrent(second.assets.get(DESERT_BED)));
        assertEquals(2, Wav.read(bedFile).channels);
    }

    /** A one-shot is not a loop: its shape is its sound, and nothing of it is cropped as "unsteady". */
    @Test
    public void oneShotIsNotJudgedForSteadiness() throws Exception
    {
        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertEquals("1 s of sound in a 4.45 s clip", 1, out.generated);
        assertEquals(SR + 2205, Wav.read(new File(out.assets.get(FOOTSTEPS).getFilePath())).frames);
    }

    /** R17: the RAW clip is judged, because post-processing would hide a NaN and lift near-silence. */
    @Test
    public void nanClipFailsAlone() throws Exception
    {
        engine.clipFor = req -> {
            float[][] clip = FakeEngine.sound(req);
            if (req.seconds < 10)
            {
                clip[1][1234] = Float.NaN;
            }
            return clip;
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, out.generated);
        assertEquals(1, out.failed);
        assertNotNull(out.assets.get(DESERT_BED));
        assertNull(out.assets.get(FOOTSTEPS));
        assertEquals(1, db.ambienceAssetDao().getForProject(projectId).size());
        assertEquals("only the bed's file", 1, filesOf(projectId).length);
    }

    @Test
    public void infiniteClipFails() throws Exception
    {
        engine.clipFor = req -> {
            float[][] clip = FakeEngine.sound(req);
            clip[0][0] = Float.POSITIVE_INFINITY;
            return clip;
        };

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertEquals(1, out.failed);
        assertEquals(0, filesOf(projectId).length);
    }

    @Test
    public void nearSilentClipFailsButAQuietRealOneIsKept() throws Exception
    {
        // Uniform noise of amplitude a has RMS a/sqrt(3): 0.0003 is -75 dBFS, 0.0008 is -67 dBFS.
        engine.clipFor = req -> FakeEngine.noise(req, req.seconds < 10 ? 0.0003f : 0.0008f, req.seconds);

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals("under -70 dBFS is a failed generation", 1, out.failed);
        assertNull(out.assets.get(FOOTSTEPS));
        assertEquals("-67 dBFS is quiet, not failed", 1, out.generated);
        Wav bed = Wav.read(new File(out.assets.get(DESERT_BED).getFilePath()));
        assertEquals(-21.0, bed.rmsDbfs(0, bed.frames), 0.2);
    }

    @Test
    public void emptyOrMissingClipFails() throws Exception
    {
        engine.clipFor = req -> req.seconds < 10 ? new float[2][0] : null;

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(2, out.failed);
        assertEquals(0, filesOf(projectId).length);
    }

    /** The row cannot be inserted (its project is gone): the file written for it is removed again. */
    @Test
    public void projectDeletedMidBatchFailsAndLeavesNoFile() throws Exception
    {
        engine.clipFor = req -> {
            db.projectWithMetadataDao().deleteProjectWithMetadataById(projectId);
            return FakeEngine.sound(req);
        };

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertEquals(0, out.generated);
        assertEquals(1, out.failed);
        assertTrue(out.assets.isEmpty());
        assertEquals(0, filesOf(projectId).length);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /**
     * The delete removed the project's sounds folder while the batch ran; storing the sound made
     * the folder again. Nothing of a deleted project may come back: not even the empty folder.
     */
    @Test
    public void projectDeletedMidBatchLeavesNoSoundsFolderBehind() throws Exception
    {
        engine.clipFor = req -> {
            db.projectWithMetadataDao().deleteProjectWithMetadataById(projectId);
            SoundGenRepository.deleteProjectFiles(context, projectId);   // as the delete does
            return FakeEngine.sound(req);
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(0, out.generated);
        assertEquals(2, out.failed);
        assertFalse("the deleted project's folder is not made again",
                SoundGenRepository.projectDir(context, projectId).exists());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /**
     * A call can wait for hours (another scene's batch, the lease, a hot phone). A project deleted
     * meanwhile gets no batch: no engine run, no file, no folder.
     */
    @Test
    public void aProjectDeletedWhileTheCallWaitedIsNotGeneratedFor() throws Exception
    {
        probe.onAsk = () -> {
            db.projectWithMetadataDao().deleteProjectWithMetadataById(projectId);
            SoundGenRepository.deleteProjectFiles(context, projectId);
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, "fantasy", null);

        assertTrue("the delete came during the wait for the lease", probe.asked.get() > 0);
        assertEquals("no batch for a book that is gone", 0, engine.calls.get());
        assertEquals(0, out.generated);
        assertEquals(0, out.reused);
        assertEquals(2, out.failed);
        assertTrue(out.assets.isEmpty());
        assertFalse(SoundGenRepository.projectDir(context, projectId).exists());
        assertFalse("the lease is given back", BigModelGate.isGeneratorActive());
    }

    @Test
    public void aFileThatCannotBeWrittenFailsAlone() throws Exception
    {
        // A directory sits where the one-shot's temporary file has to go.
        File dir = SoundGenRepository.projectDir(context, projectId);
        File blocker = new File(dir, "gen_oneshot_footsteps_2.wav.tmp");
        assertTrue(new File(blocker, "x").mkdirs());

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(1, out.generated);
        assertEquals(1, out.failed);
        assertNotNull(out.assets.get(DESERT_BED));
        assertNull(out.assets.get(FOOTSTEPS));
        assertEquals(1, db.ambienceAssetDao().getForProject(projectId).size());
        assertFalse(new File(dir, "gen_oneshot_footsteps_2.wav").exists());
    }

    @Test
    public void aCueWithNoPromptFailsAloneAndTheRestIsGenerated() throws Exception
    {
        Want unknown = new Want("bed", "no_such_key", 1);
        Want upperCaseRole = new Want("BED", "desert", 3);

        Outcome out = repo.ensureGeneratedSync(projectId, Arrays.asList(unknown, FOOTSTEPS, upperCaseRole),
                null, null);

        assertEquals(1, out.generated);
        assertEquals(2, out.failed);
        assertEquals("only the cue that has a prompt reaches the engine", 1, engine.requests.size());
        assertNotNull(out.assets.get(FOOTSTEPS));
    }

    @Test
    public void listenerHearsEachCueAndTheStatusEndsIdle() throws Exception
    {
        List<String> heard = Collections.synchronizedList(new ArrayList<>());
        List<SoundGenActivity.Phase> phases = Collections.synchronizedList(new ArrayList<>());
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                heard.add("waiting " + r);
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                heard.add(done + "/" + total + " " + current + " " + stage + " " + step + "/" + steps);
                SoundGenActivity.generating(12, "'" + current.semanticKey + "'", stage, done, total, step, steps, 0);
                phases.add(SoundGenActivity.current().phase);
            }
        };

        repo.ensureGeneratedSync(projectId, BOTH, null, listener);

        assertEquals(Arrays.asList(
                "0/2 bed:desert:3 TEXT 0/0",
                "1/2 oneshot:footsteps:2 TEXT 0/0",
                "0/2 bed:desert:3 DIFFUSION 1/2",
                "0/2 bed:desert:3 DIFFUSION 2/2",
                "1/2 oneshot:footsteps:2 DIFFUSION 1/2",
                "1/2 oneshot:footsteps:2 DIFFUSION 2/2",
                "0/2 bed:desert:3 DECODE 0/0",
                "1/2 oneshot:footsteps:2 DECODE 0/0"), heard);
        assertEquals(SoundGenActivity.Phase.GENERATING, phases.get(0));
        assertEquals("the batch's end puts the status back to idle",
                SoundGenActivity.Phase.IDLE, SoundGenActivity.current().phase);
    }

    @Test
    public void statusEndsIdleAfterAFailedBatchToo() throws Exception
    {
        engine.failure = new IOException("boom");
        SoundGenActivity.waiting(12, BigModelGate.WaitReason.VOICE_ENGINE);
        SoundGenActivity.State waiting = SoundGenActivity.current();
        assertEquals(SoundGenActivity.Phase.WAITING, waiting.phase);
        assertEquals(BigModelGate.WaitReason.VOICE_ENGINE, waiting.waitReason);
        assertEquals(12, waiting.sceneId);

        repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(SoundGenActivity.Phase.IDLE, SoundGenActivity.current().phase);
        assertNull(SoundGenActivity.current().waitReason);
    }

    @Test
    public void interruptedWhileWaitingThrowsHoldsNothingAndTheNextCallWorks() throws Exception
    {
        probe.analysisLoaded = true;   // the gate waits for the analysis model
        CountDownLatch waiting = new CountDownLatch(1);
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                if (r == BigModelGate.WaitReason.ANALYSIS_MODEL)
                {
                    waiting.countDown();
                }
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
            }
        };
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicReference<Boolean> flagRestored = new AtomicReference<>();
        Thread job = new Thread(() -> {
            try
            {
                repo.ensureGeneratedSync(projectId, BOTH, null, listener);
            }
            catch (Throwable e)
            {
                thrown.set(e);
                flagRestored.set(Thread.currentThread().isInterrupted());
            }
        });
        job.start();
        assertTrue(waiting.await(SOON_MS, TimeUnit.MILLISECONDS));

        job.interrupt();
        job.join(SOON_MS);

        assertFalse(job.isAlive());
        assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof InterruptedException);
        assertEquals("the caller's interrupt flag is restored", Boolean.TRUE, flagRestored.get());
        assertEquals(0, engine.calls.get());

        probe.analysisLoaded = false;
        Outcome next = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals("the engine thread and the lease are free again", 2, next.generated);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /** The only interrupt that arrives with the lease held: it must still be given back. */
    @Test
    public void interruptedInsideTheEngineThrowsAndReleasesTheLease() throws Exception
    {
        engine.delayMs = 60_000;   // the fake sleeps where the engine works; a sleep notices an interrupt
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread job = new Thread(() -> {
            try
            {
                repo.ensureGeneratedSync(projectId, BOTH, null, null);
            }
            catch (Throwable e)
            {
                thrown.set(e);
            }
        });
        job.start();
        assertTrue(engine.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        assertTrue(BigModelGate.isGeneratorActive());

        job.interrupt();
        job.join(SOON_MS);

        assertFalse(job.isAlive());
        assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof InterruptedException);

        engine.delayMs = 0;
        Outcome next = repo.ensureGeneratedSync(projectId, BOTH, null, null);   // runs after the aborted batch

        assertEquals(2, next.generated);
        assertEquals("nothing of the aborted batch was stored", 0, next.reused);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /**
     * The real engine is native and mostly runs on through an interrupt, so a cancelled call can come
     * back from its first batch with a rejected bed. It must not start the second take: the caller
     * gave up, and the lease is wanted by whoever is next.
     */
    @Test
    public void anInterruptedCallerGetsNoSecondTake() throws Exception
    {
        engine.clipFor = req -> {
            // Works on until the cancelled call's interrupt has arrived, and leaves the flag set.
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SOON_MS);
            while (!Thread.currentThread().isInterrupted() && System.nanoTime() < deadline)
            {
                LockSupport.parkNanos(1_000_000);
            }
            return allSlope(req);
        };
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread job = new Thread(() -> {
            try
            {
                repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);
            }
            catch (Throwable e)
            {
                thrown.set(e);
            }
        });
        job.start();
        assertTrue(engine.entered.await(SOON_MS, TimeUnit.MILLISECONDS));

        job.interrupt();
        job.join(SOON_MS);

        assertFalse(job.isAlive());
        assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof InterruptedException);

        engine.clipFor = FakeEngine::sound;
        Outcome next = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(1, next.generated);
        assertEquals("the cancelled call's one batch, then this call's: no second take in between",
                2, engine.calls.get());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /** The production engine without a model: the batch fails before anything native is touched. */
    @Test
    public void productionEngineWithoutAModelFailsTheBatch() throws Exception
    {
        SoundGenRepository.ClipEngine real =
                SoundGenRepository.sa3Engine(context, new SoundGenModelRepository(context));
        try
        {
            real.generate(Collections.singletonList(new Sa3Engine.Request("rain", 4.45f, 1L)), 4, null);
            throw new AssertionError("expected an IOException");
        }
        catch (IOException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("not installed"));
        }

        Outcome out = new SoundGenRepository(context, db, real, probe, heat)
                .ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals(2, out.failed);
        assertTrue(out.assets.isEmpty());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    @Test
    public void deleteProjectFilesRemovesOnlyThatProjectsSounds() throws Exception
    {
        int other = newProject();
        repo.ensureGeneratedSync(projectId, BOTH, null, null);
        repo.ensureGeneratedSync(other, Collections.singletonList(FOOTSTEPS), null, null);
        assertEquals(2, filesOf(projectId).length);

        SoundGenRepository.deleteProjectFiles(context, projectId);

        assertFalse(SoundGenRepository.projectDir(context, projectId).exists());
        assertEquals(1, filesOf(other).length);
        SoundGenRepository.deleteProjectFiles(context, projectId);   // nothing there: no error
    }

    // ---- heat pacing: a batch waits for the phone to cool, before it takes the lease -----------

    /** The brief's case: the safety floor alone (the cool-down setting is off). */
    @Test
    public void waitsWhileHotThenGenerates() throws Exception
    {
        cooldownSetting(false, null, null);
        heat.statuses = new int[]{3, 3, 3, 1};
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        probe.onAsk = () -> events.add("lease asked");

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, recording(events));

        assertEquals("three waits without the lease, and only then the lease and the engine",
                Arrays.asList("wait COOLING", "wait COOLING", "wait COOLING", "lease asked", "engine"), events);
        assertEquals("checked again every two seconds", Arrays.asList(2000L, 2000L, 2000L), heat.sleeps);
        assertEquals(2, out.generated);
        assertEquals(1, engine.calls.get());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    @Test
    public void pureReuseNeverWaitsForHeat() throws Exception
    {
        repo.ensureGeneratedSync(projectId, BOTH, null, null);
        heat.statuses = new int[]{4};
        heat.statusReads.set(0);
        List<String> events = Collections.synchronizedList(new ArrayList<>());

        Outcome reuse = repo.ensureGeneratedSync(projectId, BOTH, null, recording(events));

        assertEquals(2, reuse.reused);
        assertEquals("the phone's heat is not even read", 0, heat.statusReads.get());
        assertTrue(heat.sleeps.toString(), heat.sleeps.isEmpty());
        assertTrue(events.toString(), events.isEmpty());
    }

    @Test
    public void threadsTwoWhenAnotherJobBusy() throws Exception
    {
        repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, () -> true, null);
        assertTrue("the thread count is in the log: " + infos(), anyInfoContains("2 engine threads"));

        repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, () -> false, null);
        repo.ensureGeneratedSync(projectId, Collections.singletonList(new Want("bed", "rain", 1)), null, null);

        assertEquals("two beside another job, four alone, four when nobody says",
                Arrays.asList(2, 4, 4), engine.threads);
    }

    /** A call can wait for minutes before its batch starts: who else is busy is asked then. */
    @Test
    public void threadCountIsDecidedWhenTheBatchStarts() throws Exception
    {
        cooldownSetting(false, null, null);
        heat.statuses = new int[]{3, 1};
        AtomicBoolean busy = new AtomicBoolean(false);
        heat.onSleep = () -> busy.set(true);   // another scene job starts while this one cools

        repo.ensureGeneratedSync(projectId, BOTH, null, busy::get, null);

        assertEquals(Collections.singletonList(2), engine.threads);
    }

    /**
     * A bed's second take runs under the first one's lease: the rest BETWEEN batches (here "while
     * warm", after the first take has ended) is not taken again, and the threads are not decided again.
     */
    @Test
    public void aSecondTakeKeepsItsThreadsAndDoesNotRestFirst() throws Exception
    {
        analysisProvider(LlmProviderPreferences.VALUE_LOCAL);
        cooldownSetting(true, CooldownPolicy.MODE_WARM, null);
        long firstSeed = SoundGenKeys.seed(projectId, "gen:bed:desert:3");
        engine.clipFor = req -> req.seed == firstSeed ? allSlope(req) : FakeEngine.sound(req);
        heat.statuses = new int[]{0, 1};   // cool when the call is let in, warm (not severe) from then on
        AtomicBoolean busy = new AtomicBoolean(true);   // and the other job ends during the first take
        List<String> events = Collections.synchronizedList(new ArrayList<>());

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null,
                () -> busy.getAndSet(false), recording(events));

        assertEquals(1, out.generated);
        assertEquals("both takes", 2, engine.calls.get());
        assertEquals(Arrays.asList(2, 2), engine.threads);
        assertEquals("no rest before the second take", Collections.singletonList("engine"), events);
        assertTrue(heat.sleeps.toString(), heat.sleeps.isEmpty());
    }

    /** The owner's fixed pause: measured from the END of the batch before, whatever became of it. */
    @Test
    public void fixedPauseCountsFromTheEndOfTheLastBatch_alsoAFailedOne() throws Exception
    {
        analysisProvider(LlmProviderPreferences.VALUE_LOCAL);
        cooldownSetting(true, CooldownPolicy.MODE_FIXED, "30");
        engine.clipFor = req -> {
            heat.now.addAndGet(7_000);   // the batch takes seven seconds
            return FakeEngine.sound(req);
        };

        repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertTrue("the first batch of the process has nothing to rest from", heat.sleeps.isEmpty());

        engine.clipFor = FakeEngine::sound;
        engine.failure = new IOException("boom");
        heat.now.addAndGet(10_000);   // ten of the thirty seconds pass before the next scene asks
        List<String> events = Collections.synchronizedList(new ArrayList<>());

        Outcome failed = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null,
                recording(events));

        assertEquals("the other twenty seconds, two at a time", 10, heat.sleeps.size());
        assertEquals(Collections.nCopies(10, "wait COOLING"), events);
        assertEquals(1, failed.failed);

        engine.failure = null;
        heat.sleeps.clear();

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals("a failed batch heated the phone too: the whole thirty seconds", 15, heat.sleeps.size());
        assertEquals(1, out.generated);
    }

    /** A call that took the lease and then found its sounds already made ran no batch. */
    @Test
    public void aCallThatFoundNothingLeftToGenerateStartsNoPause() throws Exception
    {
        analysisProvider(LlmProviderPreferences.VALUE_LOCAL);
        cooldownSetting(true, CooldownPolicy.MODE_FIXED, "30");
        probe.onAsk = () -> storeAsAnotherJobWould(DESERT_BED);
        repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);
        assertEquals(0, engine.calls.get());
        probe.onAsk = null;

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertTrue("no batch ran before this one: " + heat.sleeps, heat.sleeps.isEmpty());
        assertEquals(1, out.generated);
    }

    /**
     * Critical for ten minutes and two seconds. The wait before the batch gives up at ten minutes and
     * the lease is kept although the phone is still hot (no second ten minutes); the batch's first
     * step then finds it hot and pauses for the two seconds that are left.
     */
    @Test
    public void aPhoneThatStaysHotIsWaitedForTenMinutesAndThenGeneratedForAnyway() throws Exception
    {
        cooldownSetting(false, null, null);
        long hotUntil = heat.now.get() + 10 * 60_000;
        heat.statusAt = now -> now <= hotUntil ? 4 : 0;
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        probe.onAsk = () -> events.add("lease asked");

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, recording(events));

        List<String> expected = new ArrayList<>(Collections.nCopies(300, "wait COOLING"));
        expected.addAll(Arrays.asList("lease asked", "wait COOLING holding the lease", "engine"));
        assertEquals(expected, events);
        assertEquals("ten minutes, two seconds at a time, and the two seconds more", 301, heat.sleeps.size());
        assertEquals(2, out.generated);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    // ---- R39: the heat floor is looked at again once the lease is held ---------------------------

    /** The wait for the lease has no time limit: the phone can be hot again when it ends. */
    @Test
    public void hotWhenTheLeaseIsTakenGivesItBackCoolsAndAsksAgain() throws Exception
    {
        cooldownSetting(false, null, null);
        // Cool when the call is let in; severe when it has the lease; severe twice more, then cool.
        heat.statuses = new int[]{0, 3, 3, 3, 1};
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        probe.onAsk = () -> events.add("lease asked at status " + heat.last);
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            private boolean engineSeen;

            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                events.add("wait " + r + (BigModelGate.isGeneratorActive() ? " holding the lease" : ""));
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                if (!engineSeen)
                {
                    engineSeen = true;
                    events.add("engine at status " + heat.last);
                }
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, BOTH, null, listener);

        assertEquals("the lease is given back before the phone cools, and asked for again after",
                Arrays.asList("lease asked at status 0", "wait COOLING", "wait COOLING",
                        "lease asked at status 1", "engine at status 1"), events);
        assertEquals(Arrays.asList(2000L, 2000L), heat.sleeps);
        assertEquals(2, out.generated);
        assertEquals(1, engine.calls.get());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /** Ten minutes of cooling per call, however often the lease is given back: then it generates. */
    @Test
    public void givingTheLeaseBackToCoolIsBoundedByTheSameTenMinutes() throws Exception
    {
        cooldownSetting(false, null, null);
        long start = heat.now.get();
        heat.statusAt = now -> now == start ? 0 : 3;   // cool for the first look, severe for ever after
        probe.onAsk = () -> {
            heat.now.addAndGet(1);   // the wait for the lease takes a moment
            if (probe.asked.get() > 5)
            {
                heat.statusAt = now -> 0;   // a generator that never stops giving the lease back: end the test
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        assertEquals(1, out.generated);
        assertEquals("asked twice: taken hot and given back, then, ten minutes later, taken for good",
                2, probe.asked.get());
        // Ten minutes before the batch (300 looks), then the batch's own ten at its first unit. Its other
        // three units find the phone as severe and go on at once.
        assertEquals(300 + 300, heat.sleeps.size());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    // ---- R40: a running batch pauses while the phone is severely hot -----------------------------

    /** The batch's own heat: severe at diffusion step 4. The engine is held in its callback until it drops. */
    @Test
    public void aBatchPausesAtAStepWhileThePhoneIsSevereAndGoesOnWhenItDrops() throws Exception
    {
        cooldownSetting(false, null, null);
        engine.steps = 8;
        engine.beforeStage = (stage, index, step) -> {
            if (stage == Sa3Engine.Stage.DIFFUSION && step == 4)
            {
                heat.statuses = new int[]{3, 3, 3, 2};
                heat.statusReads.set(0);
            }
        };
        List<String> heard = Collections.synchronizedList(new ArrayList<>());
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                heard.add("wait " + r + (BigModelGate.isGeneratorActive() ? " holding the lease" : ""));
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                heard.add(stage + " " + step + "/" + steps);
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, listener);

        assertEquals(Arrays.asList(
                "TEXT 0/0",
                "DIFFUSION 1/8", "DIFFUSION 2/8", "DIFFUSION 3/8",
                "wait COOLING holding the lease", "wait COOLING holding the lease",
                "wait COOLING holding the lease",
                "DIFFUSION 4/8", "DIFFUSION 5/8", "DIFFUSION 6/8", "DIFFUSION 7/8", "DIFFUSION 8/8",
                "DECODE 0/0"), heard);
        assertEquals("looked again every two seconds", Arrays.asList(2000L, 2000L, 2000L), heat.sleeps);
        assertEquals("one engine call: the pause is inside it", 1, engine.calls.get());
        assertEquals(1, out.generated);
        assertTrue(new File(out.assets.get(DESERT_BED).getFilePath()).isFile());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /**
     * R43: the pauses of one batch share ten minutes. Severe for good from diffusion step 2: the batch
     * waits its ten minutes there, then goes on without another pause and stores its sound.
     */
    @Test
    public void aBatchPausesTenMinutesInAllOnAPhoneThatStaysSevere() throws Exception
    {
        cooldownSetting(false, null, null);
        engine.steps = 8;
        engine.beforeStage = (stage, index, step) -> {
            if (stage == Sa3Engine.Stage.DIFFUSION && step == 2)
            {
                heat.statusAt = now -> 3;
            }
        };
        List<Integer> looksBeforeStep = Collections.synchronizedList(new ArrayList<>());
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                if (stage == Sa3Engine.Stage.DIFFUSION)
                {
                    looksBeforeStep.add(heat.sleeps.size());
                }
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, listener);

        assertEquals("step 2 goes on after ten minutes (300 looks); steps 3 to 8 do not wait again",
                Arrays.asList(0, 300, 300, 300, 300, 300, 300, 300), looksBeforeStep);
        assertEquals("nor does the decode", 300, heat.sleeps.size());
        assertEquals(1, out.generated);
        assertTrue(new File(out.assets.get(DESERT_BED).getFilePath()).isFile());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    /** The ten minutes are the call's: a bed's second take pauses only for what its first take left. */
    @Test
    public void aSecondTakePausesOnlyForWhatTheFirstTakeLeftOfTheTenMinutes() throws Exception
    {
        cooldownSetting(false, null, null);
        long firstSeed = SoundGenKeys.seed(projectId, "gen:bed:desert:3");
        engine.clipFor = req -> req.seed == firstSeed ? allSlope(req) : FakeEngine.sound(req);
        engine.beforeStage = (stage, index, step) -> {
            if (engine.calls.get() == 1 && stage == Sa3Engine.Stage.DIFFUSION && step == 2)
            {
                long coolAgainAt = heat.now.get() + 4 * 60_000;   // the first take: severe for four minutes
                heat.statusAt = now -> now < coolAgainAt ? 3 : 0;
            }
            else if (engine.calls.get() == 2 && stage == Sa3Engine.Stage.TEXT)
            {
                heat.statusAt = now -> 3;                         // the second take: severe for good
            }
        };
        List<Integer> looksAfterTake = Collections.synchronizedList(new ArrayList<>());
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                if (stage == Sa3Engine.Stage.DECODE)
                {
                    looksAfterTake.add(heat.sleeps.size());
                }
            }
        };

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, listener);

        assertEquals("four minutes in the first take (120 looks), the six that are left in the second (180)",
                Arrays.asList(120, 300), looksAfterTake);
        assertEquals(2, engine.calls.get());
        assertEquals(1, out.generated);
    }

    /** The caller gives up while the batch is paused: the engine is stopped there, not left to run on hot. */
    @Test
    public void interruptedWhileABatchIsPausedStopsTheBatchAndReleasesTheLease() throws Exception
    {
        cooldownSetting(false, null, null);
        engine.beforeStage = (stage, index, step) -> {
            if (stage == Sa3Engine.Stage.DIFFUSION && step == 1 && heat.statuses[0] == 0)
            {
                heat.statuses = new int[]{3};
                heat.blockInSleep = true;
            }
        };
        CountDownLatch paused = new CountDownLatch(1);
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                if (r == BigModelGate.WaitReason.COOLING && BigModelGate.isGeneratorActive())
                {
                    paused.countDown();
                }
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
            }
        };
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread job = new Thread(() -> {
            try
            {
                repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, listener);
            }
            catch (Throwable e)
            {
                thrown.set(e);
            }
        });
        job.start();
        assertTrue(paused.await(SOON_MS, TimeUnit.MILLISECONDS));

        job.interrupt();
        job.join(SOON_MS);

        assertFalse(job.isAlive());
        assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof InterruptedException);

        engine.beforeStage = null;
        heat.statuses = new int[]{0};
        heat.blockInSleep = false;
        Outcome next = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals("the paused batch was stopped: its sound was never stored", 1, next.generated);
        assertEquals(0, next.reused);
        assertEquals(2, engine.calls.get());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    // ---- R42: the on-device model's cool-down setting counts only while that model is selected ---

    @Test
    public void theCooldownSettingPacesOnlyWhileTheOnDeviceAnalysisModelIsSelected() throws Exception
    {
        cooldownSetting(true, CooldownPolicy.MODE_FIXED, "30");
        analysisProvider(LlmProviderPreferences.VALUE_OPENROUTER);
        repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);

        repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertTrue("a cloud provider: that setting's rows are not even shown: " + heat.sleeps,
                heat.sleeps.isEmpty());

        analysisProvider(LlmProviderPreferences.VALUE_LOCAL);
        repo.ensureGeneratedSync(projectId, Collections.singletonList(new Want("bed", "rain", 1)), null, null);

        assertEquals("the on-device model: the thirty seconds since the last batch", 15, heat.sleeps.size());
    }

    /** "While warm" is the setting's default: a cloud user must not be made to wait by it, only by the floor. */
    @Test
    public void withACloudProviderOnlyTheFloorWaits() throws Exception
    {
        cooldownSetting(true, CooldownPolicy.MODE_WARM, null);
        analysisProvider(LlmProviderPreferences.VALUE_GEMINI);
        repo.ensureGeneratedSync(projectId, Collections.singletonList(FOOTSTEPS), null, null);
        heat.statuses = new int[]{3, 3, 2};   // severe twice, then merely hot: "while warm" would wait on
        heat.statusReads.set(0);

        Outcome out = repo.ensureGeneratedSync(projectId, Collections.singletonList(DESERT_BED), null, null);

        assertEquals(Arrays.asList(2000L, 2000L), heat.sleeps);
        assertEquals(1, out.generated);
    }

    @Test
    public void interruptedWhileCoolingThrowsHoldsNothingAndTheNextCallWorks() throws Exception
    {
        cooldownSetting(false, null, null);
        heat.statuses = new int[]{3};
        heat.blockInSleep = true;
        CountDownLatch cooling = new CountDownLatch(1);
        SoundGenRepository.Listener listener = new SoundGenRepository.Listener()
        {
            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                if (r == BigModelGate.WaitReason.COOLING)
                {
                    cooling.countDown();
                }
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
            }
        };
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicReference<Boolean> flagRestored = new AtomicReference<>();
        Thread job = new Thread(() -> {
            try
            {
                repo.ensureGeneratedSync(projectId, BOTH, null, listener);
            }
            catch (Throwable e)
            {
                thrown.set(e);
                flagRestored.set(Thread.currentThread().isInterrupted());
            }
        });
        job.start();
        assertTrue(cooling.await(SOON_MS, TimeUnit.MILLISECONDS));

        job.interrupt();
        job.join(SOON_MS);

        assertFalse(job.isAlive());
        assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof InterruptedException);
        assertEquals("the caller's interrupt flag is restored", Boolean.TRUE, flagRestored.get());

        heat.statuses = new int[]{0};
        heat.statusReads.set(0);
        heat.blockInSleep = false;
        Outcome next = repo.ensureGeneratedSync(projectId, BOTH, null, null);

        assertEquals("the engine thread is free again", 2, next.generated);
        assertEquals("the interrupted call never reached the lease or the engine: only this one did",
                1, probe.asked.get());
        assertEquals(1, engine.calls.get());
        assertFalse(BigModelGate.isGeneratorActive());
    }

    // ---- helpers -----------------------------------------------------------------------------

    /** Settings -> "Let the phone cool down between steps", as stored (a null removes the value). */
    private void cooldownSetting(boolean enabled, String mode, String seconds)
    {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean(CooldownPolicy.KEY_ENABLED, enabled)
                .putString(CooldownPolicy.KEY_MODE, mode)
                .putString(CooldownPolicy.KEY_SECONDS, seconds)
                .commit();
    }

    /** Settings -> Book analysis -> the provider, as stored. */
    private void analysisProvider(String value)
    {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(LlmProviderPreferences.KEY_PROVIDER, value)
                .commit();
    }

    /**
     * An out-of-date row of the same key and file as {@code current}: what a crash between "new row
     * in" and "old row out" leaves behind.
     */
    private AmbienceAsset leftoverRowBeside(AmbienceAsset current)
    {
        AmbienceAsset leftover = new AmbienceAsset(projectId, current.getEffectKey(), "BED", 3,
                current.getFilePath(), 0, 0, "GENERATED", "SA3-Generated", "old|genre=");
        leftover.setId((int) db.ambienceAssetDao().insert(leftover));
        return leftover;
    }

    /** Waits like native code does: an interrupt does not end it. */
    private static void awaitThroughInterrupts(CountDownLatch latch)
    {
        boolean interrupted = false;
        while (latch.getCount() > 0)
        {
            try
            {
                latch.await();
            }
            catch (InterruptedException e)
            {
                interrupted = true;
            }
        }
        if (interrupted)
        {
            Thread.currentThread().interrupt();
        }
    }

    /** A listener that writes down everything it is told. */
    private static SoundGenRepository.Listener hearingEverything(List<String> events)
    {
        return new SoundGenRepository.Listener()
        {
            @Override
            public void onQueued()
            {
                events.add("queued");
            }

            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                events.add("wait " + r);
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                events.add("cue " + stage);
            }
        };
    }

    /** A listener that writes down each wait, and the engine's first callback of the call. */
    private static SoundGenRepository.Listener recording(List<String> events)
    {
        return new SoundGenRepository.Listener()
        {
            private boolean engineSeen;

            @Override
            public void onWaiting(BigModelGate.WaitReason r)
            {
                events.add("wait " + r + (BigModelGate.isGeneratorActive() ? " holding the lease" : ""));
            }

            @Override
            public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
            {
                if (!engineSeen)
                {
                    engineSeen = true;
                    events.add("engine");
                }
            }
        };
    }

    private static boolean anyInfoContains(String words)
    {
        for (String info : infos())
        {
            if (info.contains(words))
            {
                return true;
            }
        }
        return false;
    }

    private int newProject()
    {
        long rowId = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", "book", new Date(), new Date()));
        return db.projectWithMetadataDao().getProjectIdByRowId(rowId);
    }

    /** The repository's own WARN lines of this test. */
    private static List<String> warnings()
    {
        return logged(Log.WARN);
    }

    /** The repository's own INFO lines of this test. */
    private static List<String> infos()
    {
        return logged(Log.INFO);
    }

    private static List<String> logged(int level)
    {
        List<String> out = new ArrayList<>();
        for (ShadowLog.LogItem item : ShadowLog.getLogsForTag("SoundGenRepository"))
        {
            if (item.type == level)
            {
                out.add(item.msg);
            }
        }
        return out;
    }

    private int rowsFor(String effectKey)
    {
        int n = 0;
        for (AmbienceAsset row : db.ambienceAssetDao().getForProject(projectId))
        {
            if (effectKey.equals(row.getEffectKey()))
            {
                n++;
            }
        }
        return n;
    }

    private File[] filesOf(int project)
    {
        File[] files = SoundGenRepository.projectDir(context, project).listFiles();
        return files == null ? new File[0] : files;
    }

    /** Turns a stored sound into one an earlier generator made; its file gets recognisable content. */
    private File makeStale(AmbienceAsset row) throws IOException
    {
        row.setProvenance("old|genre=");
        db.ambienceAssetDao().update(row);
        File file = new File(row.getFilePath());
        Files.write(file.toPath(), OLD_SOUND);
        return file;
    }

    /** A GENERATED row of this project that is not this generator's, with an existing file. */
    private AmbienceAsset foreignRow(String effectKey, String license, String provenance, String fileName)
            throws IOException
    {
        File file = new File(context.getFilesDir(), fileName);
        Files.write(file.toPath(), OLD_SOUND);
        AmbienceAsset row = new AmbienceAsset(projectId, effectKey, "BED", 3, file.getAbsolutePath(), 0, 0,
                "GENERATED", license, provenance);
        row.setSemanticKey("desert");
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }

    private boolean hasRow(int id)
    {
        for (AmbienceAsset row : db.ambienceAssetDao().getForProject(projectId))
        {
            if (row.getId() == id)
            {
                return true;
            }
        }
        return false;
    }

    private static boolean holdsOldSound(File file)
    {
        try
        {
            return file.isFile() && Arrays.equals(OLD_SOUND, Files.readAllBytes(file.toPath()));
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
    }

    private static AmbienceAsset rowFor(List<AmbienceAsset> rows, String effectKey)
    {
        for (AmbienceAsset row : rows)
        {
            if (effectKey.equals(row.getEffectKey()))
            {
                return row;
            }
        }
        throw new AssertionError("no row for " + effectKey);
    }

    /** A current row and its file, as a batch that finished meanwhile leaves them. */
    private void storeAsAnotherJobWould(Want w)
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
        AmbienceAsset row = new AmbienceAsset(projectId, key, "BED", w.tier, file.getAbsolutePath(), 0, 0,
                "GENERATED", "SA3-Generated", SoundGenKeys.provenance(null));
        row.setSemanticKey(w.semanticKey);
        row.setBundleId("generated");
        db.ambienceAssetDao().insert(row);
    }

    /** Nothing loaded, unless a test says so. */
    private static final class FakeProbe implements BigModelGate.Probe
    {
        final AtomicInteger asked = new AtomicInteger();
        volatile boolean analysisLoaded;
        volatile Runnable onAsk;

        @Override
        public boolean analysisModelLoaded()
        {
            asked.incrementAndGet();
            Runnable r = onAsk;
            if (r != null)
            {
                r.run();
            }
            return analysisLoaded;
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

    /**
     * The phone's heat and the clock, as a test sets them. A sleep takes no real time: it moves the
     * clock on, so a wait that should not have begun still ends.
     */
    private static final class FakeHeat implements SoundGenRepository.Heat
    {
        /** The thermal status of each read, in order; the last one stays. */
        volatile int[] statuses = {0};
        /** Set: the thermal status follows the clock instead. */
        volatile LongToIntFunction statusAt;
        final AtomicInteger statusReads = new AtomicInteger();
        /** The status of the latest read. */
        volatile int last;
        /** Not 0: to the cool-down rule that is "no batch has ended yet". */
        final AtomicLong now = new AtomicLong(1_000_000);
        final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());
        volatile Runnable onSleep;
        /** A sleep blocks for real, until its thread is interrupted. */
        volatile boolean blockInSleep;

        @Override
        public int thermalStatus()
        {
            int[] s = statuses;
            int read = statusReads.getAndIncrement();
            LongToIntFunction byClock = statusAt;
            last = byClock != null ? byClock.applyAsInt(now.get()) : s[Math.min(read, s.length - 1)];
            return last;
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
        public void sleep(long millis) throws InterruptedException
        {
            sleeps.add(millis);
            Runnable r = onSleep;
            if (r != null)
            {
                r.run();
            }
            if (blockInSleep)
            {
                new CountDownLatch(1).await();
            }
            now.addAndGet(millis);
        }
    }

    /** Deterministic stereo noise per request; counts its calls and reports progress like the engine. */
    private static final class FakeEngine implements SoundGenRepository.ClipEngine
    {
        private static final int STEPS = 2;

        /** Called right before the engine reports a unit of work. */
        interface StageHook
        {
            void before(Sa3Engine.Stage stage, int requestIndex, int step);
        }

        /** Diffusion steps per sound. */
        volatile int steps = STEPS;
        volatile StageHook beforeStage;
        final AtomicInteger calls = new AtomicInteger();
        final List<Sa3Engine.Request> requests = Collections.synchronizedList(new ArrayList<>());
        /** The thread count each call was given, in order. */
        final List<Integer> threads = Collections.synchronizedList(new ArrayList<>());
        volatile Exception failure;
        volatile Error error;
        volatile long delayMs;
        volatile boolean leaseHeldDuringCall;
        final CountDownLatch entered = new CountDownLatch(1);
        volatile Function<Sa3Engine.Request, float[][]> clipFor = FakeEngine::sound;

        @Override
        public List<float[][]> generate(List<Sa3Engine.Request> reqs, int threads, Sa3Engine.Progress p)
                throws Exception
        {
            calls.incrementAndGet();
            this.threads.add(threads);
            requests.addAll(reqs);
            leaseHeldDuringCall = BigModelGate.isGeneratorActive();
            // Read before the test hears that the call began: it sets delayMs for its NEXT call then.
            long delay = delayMs;
            entered.countDown();
            if (delay > 0)
            {
                Thread.sleep(delay);
            }
            if (error != null)
            {
                throw error;
            }
            if (failure != null)
            {
                throw failure;
            }
            int n = reqs.size();
            int stepCount = steps;
            for (int i = 0; i < n; i++)
            {
                report(p, Sa3Engine.Stage.TEXT, i, n, 0, 0);
            }
            for (int i = 0; i < n; i++)
            {
                for (int step = 1; step <= stepCount; step++)
                {
                    report(p, Sa3Engine.Stage.DIFFUSION, i, n, step, stepCount);
                }
            }
            List<float[][]> clips = new ArrayList<>();
            for (int i = 0; i < n; i++)
            {
                report(p, Sa3Engine.Stage.DECODE, i, n, 0, 0);
                clips.add(clipFor.apply(reqs.get(i)));
            }
            return clips;
        }

        private void report(Sa3Engine.Progress p, Sa3Engine.Stage stage, int i, int n, int step, int stepCount)
        {
            StageHook hook = beforeStage;
            if (hook != null)
            {
                hook.before(stage, i, step);
            }
            p.onStage(stage, i, n, step, stepCount);
        }

        /** A bed sounds for its whole length; a one-shot for its first second, then silence. */
        static float[][] sound(Sa3Engine.Request req)
        {
            return noise(req, 0.1f, req.seconds < 10 ? 1f : req.seconds);
        }

        /**
         * A full-length clip of uniform noise (amplitude 0.1 at 0 dB) whose level is set second by
         * second: {@code dbAtSecond} gives each whole second's gain in dB (the last, partial second
         * included).
         */
        static float[][] shaped(Sa3Engine.Request req, IntToDoubleFunction dbAtSecond)
        {
            float[][] clip = noise(req, 0.1f, req.seconds);
            for (int i = 0; i < clip[0].length; i++)
            {
                float gain = (float) Math.pow(10, dbAtSecond.applyAsDouble(i / SR) / 20);
                clip[0][i] *= gain;
                clip[1][i] *= gain;
            }
            return clip;
        }

        /** {@code [2][round(seconds * 44100)]}: uniform noise of {@code amplitude} for {@code soundSeconds}. */
        static float[][] noise(Sa3Engine.Request req, float amplitude, float soundSeconds)
        {
            int frames = Math.round(req.seconds * SR);
            int sounding = Math.min(frames, Math.round(soundSeconds * SR));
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

    /** A parsed 16-bit PCM WAV with the canonical 44-byte header. */
    private static final class Wav
    {
        final int channels;
        final int sampleRate;
        final int bits;
        final int frames;
        private final short[] samples;

        private Wav(int channels, int sampleRate, int bits, short[] samples)
        {
            this.channels = channels;
            this.sampleRate = sampleRate;
            this.bits = bits;
            this.samples = samples;
            this.frames = samples.length / channels;
        }

        static Wav read(File f) throws IOException
        {
            byte[] bytes = Files.readAllBytes(f.toPath());
            assertEquals("RIFF", new String(bytes, 0, 4, StandardCharsets.US_ASCII));
            assertEquals("WAVE", new String(bytes, 8, 4, StandardCharsets.US_ASCII));
            assertEquals("data", new String(bytes, 36, 4, StandardCharsets.US_ASCII));
            ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            int dataBytes = b.getInt(40);
            assertEquals("the header's length is the file's", bytes.length - 44, dataBytes);
            short[] samples = new short[dataBytes / 2];
            b.position(44);
            b.asShortBuffer().get(samples);
            return new Wav(b.getShort(22), b.getInt(24), b.getShort(34), samples);
        }

        /** RMS over all channels of frames {@code [from, to)}, in dBFS. */
        double rmsDbfs(int from, int to)
        {
            double sum = 0;
            for (int i = from * channels; i < to * channels; i++)
            {
                double v = samples[i] / 32768.0;
                sum += v * v;
            }
            return 10 * Math.log10(sum / ((double) (to - from) * channels));
        }
    }
}
