package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;
import androidx.preference.PreferenceManager;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.repository.ProjectAudioCleanup.PublicAudio;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.GenerationPreferences;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SecureKeyStore;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.VaultTestSupport;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;
import com.nimbusbg.audiobookcanvas.viewmodels.SettingsViewModel;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What a premium failure leaves behind, and how the automatic path pauses for it: the real job
 * chain of {@link SceneAudioOrchestrator} over an in-memory database, with a fake bake and a fake
 * ElevenLabs engine (the {@code PremiumVoiceEngine} seam, as in {@code PremiumDispatchTest}).
 *
 * <p>One READY scene (a processed chunk covers it) of three lines, voiced by ElevenLabs, the
 * soundscape off. The rules pinned here: a failed scene stores its error words; an account-level
 * failure pauses the provider for the automatic path, a one-off one does not; a manual Generate
 * ends the pause and tries; a baked page clears the stored error; and clearing the pause resumes
 * the automatic path for the books that have a failed scene.</p>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PremiumPauseTest
{
    private static final String FOLDER = "New Audiobook";
    private static final String LANG = "en_US";
    private static final PremiumKeys.Provider EL = PremiumKeys.Provider.ELEVENLABS;

    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private Application app;
    private AudiobookProjectDatabase db;
    private FakeEngine elevenLabs;
    private FakeBaker baker;
    private SceneAudioOrchestrator orchestrator;
    private Scene scene;

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        VaultTestSupport.install();
        PreferenceManager.getDefaultSharedPreferences(app).edit().clear()
                .putBoolean(SoundscapePreferences.KEY_SOUNDSCAPE_ENABLED, false)
                .putBoolean(GenerationPreferences.KEY_AUTO_GENERATE_AUDIO, true)
                .putString(VoicePreferences.KEY_VOICE_ENGINE, VoicePreferences.ENGINE_ELEVENLABS)
                .commit();
        app.getSharedPreferences(SecureKeyStore.FILE, Context.MODE_PRIVATE).edit().clear().commit();
        db = Room.inMemoryDatabaseBuilder(app, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        elevenLabs = new FakeEngine();
        Map<VoiceMode, SceneAudioOrchestrator.PremiumVoiceEngine> engines = new EnumMap<>(VoiceMode.class);
        engines.put(VoiceMode.ELEVENLABS, elevenLabs);
        FakeMusic music = new FakeMusic();
        baker = new FakeBaker();
        orchestrator = new SceneAudioOrchestrator(app, db, baker, music, music, engines);
        File folder = new File(app.getExternalFilesDir(null), FOLDER);
        assertTrue(folder.mkdirs() || folder.isDirectory());

        AudiobookProject project = new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", FOLDER, new Date(), new Date());
        project.setId(1);
        db.projectWithMetadataDao().insertProject(project);
        db.projectWithMetadataDao().insertAudiobookData(new AudiobookData(1, "Book", "Author", LANG, ""));
        int source = (int) db.bookSourceDao().insert(new BookSource(1, "book.txt", 100, "UTF-8", new Date()));
        scene = new Scene(1, source, 0, 100);
        scene.setId((int) db.sceneDao().insert(scene));
        // The one chunk is processed, so the scene is READY for the automatic path.
        TextBlock chunk = new TextBlock(1, "out", "Chapter One. Hello there. She left.");
        chunk.setStartOffset(0);
        chunk.setEndOffset(100);
        chunk.setState(BlockState.NOT_REVIEWED);
        db.projectWithTextBlocksDao().insertTextBlocks(Collections.singletonList(chunk));
        character("Narrator", "none", "el:JBFqnCBsd6RMkjVDRZzb");
        character("Anna", "female", "el:EXAVITQu4vr4xnSDxMaL");
        line("Narrator", "Chapter One.", 0, 10);
        line("Anna", "Hello there.", 10, 20);
        line("Narrator", "She left.", 20, 30);
    }

    @After
    public void tearDown()
    {
        // Nothing may still run over the database when it closes.
        elevenLabs.release();
        awaitIdle();
        db.close();
        VaultTestSupport.uninstall();
    }

    // ---- what a failure leaves --------------------------------------------------------------

    @Test
    public void accountFailure_storesErrorAndPauses()
    {
        validatedKey();
        elevenLabs.answer = text -> new PremiumFailure(EL, PremiumFailure.Kind.KEY_REJECTED, 401, 0);

        runJob(true);

        String stored = lastError();
        assertNotNull("the scene keeps its error", stored);
        assertTrue(stored, stored.contains("ElevenLabs"));
        assertTrue(stored, stored.contains("key rejected"));
        String paused = PremiumKeys.pausedReason(app, EL);
        assertNotNull("ElevenLabs is paused for the automatic path", paused);
        assertTrue(paused, paused.contains("key rejected"));
    }

    @Test
    public void oneOffFailure_noPause()
    {
        validatedKey();
        elevenLabs.answer = text -> text.contains("Hello")
                ? new PremiumFailure(EL, PremiumFailure.Kind.ONE_OFF, 422, 0) : null;

        runJob(true);

        String stored = lastError();
        assertNotNull("the failed scene keeps its error", stored);
        assertTrue(stored, stored.contains("ElevenLabs"));
        assertNull("a one-off failure pauses nothing", PremiumKeys.pausedReason(app, EL));
    }

    @Test
    public void successfulBake_clearsLastError()
    {
        validatedKey();
        db.sceneDao().setLastError(scene.getId(), "ElevenLabs: out of credits");

        runJob(true);

        assertEquals(3, elevenLabs.calls.get());
        assertNull("a baked page clears the stored error", lastError());
    }

    /**
     * ElevenLabs sounds without a validated ElevenLabs key: the job fails before its voices (here
     * Soniox's, with a key), stores the error, pauses ElevenLabs and bakes no page. No silent
     * fallback to the packs.
     */
    @Test
    public void elevenLabsSounds_noValidatedKey_failsBeforeVoicesAndBakesNothing()
    {
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putString(VoicePreferences.KEY_VOICE_ENGINE, VoicePreferences.ENGINE_SONIOX)
                .putBoolean(SoundscapePreferences.KEY_SOUNDSCAPE_ENABLED, true)
                .putString(SoundscapePreferences.KEY_SOUND_SOURCE, SoundscapePreferences.SOURCE_ELEVENLABS)
                .commit();
        PremiumKeys.setKey(app, PremiumKeys.Provider.SONIOX, "k");
        PremiumKeys.markValidated(app, PremiumKeys.Provider.SONIOX, "k");
        Map<VoiceMode, SceneAudioOrchestrator.PremiumVoiceEngine> engines = new EnumMap<>(VoiceMode.class);
        FakeEngine soniox = new FakeEngine();
        engines.put(VoiceMode.SONIOX, soniox);
        FakeMusic music = new FakeMusic();
        SceneAudioOrchestrator sonioxJobs = new SceneAudioOrchestrator(app, db, new FakeBaker(), music, music, engines);
        List<String> errors = Collections.synchronizedList(new ArrayList<>());

        sonioxJobs.enqueueScene(1, scene.getId(), true, new SceneAudioOrchestrator.SceneAudioListener()
        {
            @Override
            public void onProgress(double fraction)
            {
            }

            @Override
            public void onEnd(File pageFile)
            {
                errors.add("baked " + pageFile);
            }

            @Override
            public void onError(String message)
            {
                errors.add(message);
            }
        });
        awaitIdle(sonioxJobs);

        assertEquals(0, soniox.calls.get());
        assertEquals(1, errors.size());
        assertTrue(errors.get(0), errors.get(0).contains("ElevenLabs") && errors.get(0).contains("no validated key"));
        String stored = lastError();
        assertNotNull(stored);
        assertTrue(stored, stored.contains("ElevenLabs"));
        assertNotNull("ElevenLabs is paused for the automatic path", PremiumKeys.pausedReason(app, EL));
        assertNull(PremiumKeys.pausedReason(app, PremiumKeys.Provider.SONIOX));
        File page = new File(new File(app.getExternalFilesDir(null), FOLDER),
                AudioFileNames.scenePageFileName(1, scene.getId(), null));
        assertFalse(page.exists());
    }

    // ---- the automatic path while paused --------------------------------------------------------

    @Test
    public void pausedProvider_autoEnqueueQueuesNothing()
    {
        validatedKey();
        PremiumKeys.setPaused(app, EL, "out of credits");

        orchestrator.enqueueReadyScenes(1);

        assertEquals(0, orchestrator.getPendingSceneCount());
        assertEquals(0, elevenLabs.calls.get());
    }

    /** The control for the test above: the same READY scene is queued when nothing is paused. */
    @Test
    public void notPaused_autoEnqueueQueuesTheReadyScene()
    {
        validatedKey();
        elevenLabs.hold();

        orchestrator.enqueueReadyScenes(1);

        assertEquals(1, orchestrator.getPendingSceneCount());
    }

    /**
     * A scene already queued by the automatic path when the pause lands (the rest of one
     * {@code enqueueReadyScenes} call, say) sends nothing: it ends without a request, and without
     * an error of its own.
     */
    @Test
    public void pausedProvider_queuedAutoJobSendsNothing()
    {
        validatedKey();
        PremiumKeys.setPaused(app, EL, "out of credits");

        runJob(false);

        assertEquals(0, elevenLabs.calls.get());
        assertNull(lastError());
        assertNotNull("still paused", PremiumKeys.pausedReason(app, EL));
    }

    /** A book on another engine keeps auto-generating while ElevenLabs is paused. */
    @Test
    public void pausedProvider_otherEngineBook_stillQueued()
    {
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putString(VoicePreferences.KEY_VOICE_ENGINE, VoicePreferences.ENGINE_SONIOX).commit();
        PremiumKeys.setPaused(app, EL, "out of credits");
        Map<VoiceMode, SceneAudioOrchestrator.PremiumVoiceEngine> engines = new EnumMap<>(VoiceMode.class);
        FakeEngine soniox = new FakeEngine();
        soniox.hold();
        engines.put(VoiceMode.SONIOX, soniox);
        FakeMusic music = new FakeMusic();
        SceneAudioOrchestrator sonioxJobs = new SceneAudioOrchestrator(app, db, new FakeBaker(), music, music, engines);
        PremiumKeys.setKey(app, PremiumKeys.Provider.SONIOX, "k");
        PremiumKeys.markValidated(app, PremiumKeys.Provider.SONIOX, "k");

        sonioxJobs.enqueueReadyScenes(1);

        assertEquals(1, sonioxJobs.getPendingSceneCount());
        soniox.release();
        awaitIdle(sonioxJobs);
    }

    // ---- the three ends of a pause ---------------------------------------------------------------

    @Test
    public void manualGenerate_clearsPauseAndTries()
    {
        validatedKey();
        PremiumKeys.setPaused(app, EL, "out of credits");

        runJob(true);

        assertTrue("the manual Generate tried", elevenLabs.calls.get() > 0);
        assertNull("and it worked: the pause is over", PremiumKeys.pausedReason(app, EL));
        assertNull(lastError());
    }

    @Test
    public void resumeAfterPauseCleared_requeuesFailedScenesProject() throws InterruptedException
    {
        validatedKey();
        db.sceneDao().setLastError(scene.getId(), "ElevenLabs: out of credits");
        PremiumKeys.setPaused(app, EL, "out of credits");
        PremiumKeys.clearPause(app, EL);
        elevenLabs.hold();

        orchestrator.resumeAfterPauseCleared(EL);

        long deadline = System.currentTimeMillis() + 20_000;
        while (orchestrator.getPendingSceneCount() == 0 && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(10);
        }
        assertTrue("the failed scene's book is queued again", orchestrator.getPendingSceneCount() > 0);
    }

    // ---- books held back before any job ran (no stored error) ----------------------------------

    @Test
    public void pausedProvider_autoEnqueue_remembersTheBook()
    {
        validatedKey();
        PremiumKeys.setPaused(app, EL, "out of credits");

        orchestrator.enqueueReadyScenes(1);

        assertEquals(Collections.singleton(1), PremiumKeys.blockedProjects(app, EL));
        assertTrue(PremiumKeys.blockedProjects(app, PremiumKeys.Provider.SONIOX).isEmpty());
    }

    /**
     * The pause held the book's automatic audio back before any of its jobs ran: no scene stores an
     * error, so only the remembered book brings it back when the pause ends.
     */
    @Test
    public void bookHeldBackByThePause_noStoredError_isQueuedAfterResume() throws InterruptedException
    {
        validatedKey();
        PremiumKeys.setPaused(app, EL, "out of credits");
        orchestrator.enqueueReadyScenes(1);
        assertEquals(0, orchestrator.getPendingSceneCount());
        assertNull("nothing ran, so nothing is stored on a scene", lastError());
        PremiumKeys.markValidated(app, EL, "k");   // a VALID verdict ends the pause
        elevenLabs.hold();

        orchestrator.resumeAfterPauseCleared(EL);

        awaitPending(orchestrator);
        assertTrue("the held-back book is queued", orchestrator.getPendingSceneCount() > 0);
        assertTrue("and forgotten", PremiumKeys.blockedProjects(app, EL).isEmpty());
    }

    /** A key that was edited and not validated again holds the automatic path back: nothing is queued. */
    @Test
    public void keyNotValidated_autoEnqueueQueuesNothingAndRemembersTheBook()
    {
        PremiumKeys.setKey(app, EL, "k");   // stored, never validated

        orchestrator.enqueueReadyScenes(1);

        assertEquals(0, orchestrator.getPendingSceneCount());
        assertEquals(0, elevenLabs.calls.get());
        assertEquals(Collections.singleton(1), PremiumKeys.blockedProjects(app, EL));
    }

    /**
     * An automatic job queued while the key was validated, started after an edit: it sends nothing,
     * stores nothing and pauses nothing (nothing was tried), and its book is remembered.
     */
    @Test
    public void keyNotValidated_queuedAutoJobSendsNothingAndRemembersTheBook()
    {
        PremiumKeys.setKey(app, EL, "k");

        runJob(false);

        assertEquals(0, elevenLabs.calls.get());
        assertNull(lastError());
        assertNull(PremiumKeys.pausedReason(app, EL));
        assertEquals(Collections.singleton(1), PremiumKeys.blockedProjects(app, EL));
    }

    @Test
    public void pausedProvider_queuedAutoJob_remembersTheBook()
    {
        validatedKey();
        PremiumKeys.setPaused(app, EL, "out of credits");

        runJob(false);

        assertEquals(Collections.singleton(1), PremiumKeys.blockedProjects(app, EL));
    }

    /**
     * Settings: editing the key ends the pause but resumes nothing (the new key is not validated, and
     * the jobs could spend on translation and sounds before failing); the VALID verdict for the
     * stored key is what queues the held-back book.
     */
    @Test
    public void keyEdit_queuesNothing_validVerdictQueuesTheHeldBackBook() throws InterruptedException
    {
        validatedKey();
        PremiumKeys.setPaused(app, EL, "key rejected");
        orchestrator.enqueueReadyScenes(1);
        elevenLabs.hold();
        // The Timeout rule runs this body off Robolectric's main thread, and the ViewModel's LiveData
        // insist on it: let every thread count as the main one for this test.
        ArchTaskExecutor.getInstance().setDelegate(new TaskExecutor()
        {
            @Override
            public void executeOnDiskIO(@NonNull Runnable runnable)
            {
                runnable.run();
            }

            @Override
            public void postToMainThread(@NonNull Runnable runnable)
            {
                runnable.run();
            }

            @Override
            public boolean isMainThread()
            {
                return true;
            }
        });
        try
        {
            SettingsViewModel settings = new SettingsViewModel(app);
            List<PremiumKeys.Provider> resumed = Collections.synchronizedList(new ArrayList<>());
            settings.setAutomaticAudioResumeForTest(p -> {
                resumed.add(p);
                orchestrator.resumeAfterPauseCleared(p);
            });

            settings.onPremiumKeyEdited(EL, "new");   // the field's listener runs before the value is stored
            PremiumKeys.setKey(app, EL, "new");        // then the field's data store

            assertTrue("an edit resumes nothing", resumed.isEmpty());
            assertNull("the edit ended the pause", PremiumKeys.pausedReason(app, EL));
            orchestrator.enqueueReadyScenes(1);        // the next chunk, say: the new key is not validated
            assertEquals(0, orchestrator.getPendingSceneCount());

            settings.onPremiumKeyVerdict(EL, "new", ApiKeyPreferences.Verdict.VALID, "10000");

            assertEquals(Collections.singletonList(EL), resumed);
            awaitPending(orchestrator);
            assertTrue("the VALID verdict queues the held-back book", orchestrator.getPendingSceneCount() > 0);
            assertTrue(PremiumKeys.blockedProjects(app, EL).isEmpty());
        }
        finally
        {
            ArchTaskExecutor.getInstance().setDelegate(null);
        }
    }

    // ---- ElevenLabs sounds forgotten while a job uses them --------------------------------------

    /**
     * "Regenerate ElevenLabs sounds" lands while the job voices the scene, after its sound step handed
     * out the stored sound: the job's layer write finds the sound gone, so the job ends with a ONE_OFF
     * ElevenLabs failure and no page (not a page that silently lost its ambience).
     */
    @Test
    public void elevenLabsSoundForgottenWhileVoicing_failsOneOffWithoutAPage()
    {
        validatedKey();
        elevenLabsSoundsFor(DESERT_BED);
        AtomicBoolean forgotten = new AtomicBoolean();
        elevenLabs.answer = text -> {
            if (forgotten.compareAndSet(false, true))
            {
                new ElevenLabsSoundRepository(app, db).forgetProjectSounds(1);
            }
            return null;
        };

        runJob(true);

        assertTrue(forgotten.get());
        assertEquals("nothing is baked", 0, baker.bakes.get());
        assertFalse(pageFile().exists());
        String stored = lastError();
        assertNotNull("the scene keeps its error", stored);
        assertTrue(stored, stored.contains("ElevenLabs"));
        assertNull("a one-off failure pauses nothing", PremiumKeys.pausedReason(app, EL));
        assertTrue("no layer points at a forgotten sound",
                db.sceneLayerDao().getLayersForScene(scene.getId()).isEmpty());
    }

    /** The control: the same job with its sound still stored bakes its page over that sound. */
    @Test
    public void elevenLabsSoundStillStored_bakesThePage()
    {
        validatedKey();
        AmbienceAsset bed = elevenLabsSoundsFor(DESERT_BED);

        runJob(true);

        assertEquals(1, baker.bakes.get());
        assertTrue(pageFile().isFile());
        assertNull(lastError());
        assertEquals(1, db.sceneLayerDao().getLayersForScene(scene.getId()).size());
        assertEquals(bed.getId(), db.sceneLayerDao().getLayersForScene(scene.getId()).get(0).getAssetId());
    }

    // ---- driving the job -----------------------------------------------------------------------

    private static final Want DESERT_BED = new Want("bed", "desert", 3);

    /**
     * Turns the ElevenLabs sound source on for the scene (one bed cue) and stores the book's
     * ElevenLabs sound for {@code want} as {@link ElevenLabsSoundRepository} stores it, so the job's
     * sound step only reuses it (no request).
     */
    private AmbienceAsset elevenLabsSoundsFor(Want want)
    {
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putBoolean(SoundscapePreferences.KEY_SOUNDSCAPE_ENABLED, true)
                .putString(SoundscapePreferences.KEY_SOUND_SOURCE, SoundscapePreferences.SOURCE_ELEVENLABS)
                .commit();
        scene.setSoundCuesJson("[{\"key\":\"" + want.semanticKey + "\",\"role\":\"" + want.role
                + "\",\"intensity\":7,\"prominence\":5}]");
        db.sceneDao().update(scene);
        String key = ElevenLabsSoundRepository.effectKey(want);
        File dir = ElevenLabsSoundRepository.projectDir(app, 1);
        File file = new File(dir, ElevenLabsSoundRepository.fileName(key));
        try
        {
            assertTrue(dir.isDirectory() || dir.mkdirs());
            Files.write(file.toPath(), "a stored sound".getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
        AmbienceAsset row = new AmbienceAsset(1, key, "BED", want.tier, file.getAbsolutePath(), 0, 0,
                "GENERATED", "ElevenLabs-BYO", "elevenlabs/eleven_text_to_sound_v3/r1|genre=");
        row.setSemanticKey(want.semanticKey);
        row.setBundleId("elevenlabs");
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }

    private File pageFile()
    {
        return new File(new File(app.getExternalFilesDir(null), FOLDER),
                AudioFileNames.scenePageFileName(1, scene.getId(), null));
    }

    /** Waits (bounded) until a job is queued: the resume queues on its own thread. */
    private static void awaitPending(SceneAudioOrchestrator jobs) throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + 20_000;
        while (jobs.getPendingSceneCount() == 0 && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(10);
        }
    }

    private void validatedKey()
    {
        PremiumKeys.setKey(app, EL, "k");
        PremiumKeys.markValidated(app, EL, "k");
        assertTrue(PremiumKeys.isReady(app, EL));
    }

    @Nullable
    private String lastError()
    {
        return db.sceneDao().getSceneByIdSync(scene.getId()).getLastError();
    }

    /** Runs the scene's job to its very end: a manual Generate ({@code force}) or the automatic path. */
    private void runJob(boolean force)
    {
        orchestrator.enqueueScene(1, scene.getId(), force, null);
        awaitIdle();
    }

    private void awaitIdle()
    {
        awaitIdle(orchestrator);
    }

    private static void awaitIdle(SceneAudioOrchestrator jobs)
    {
        CountDownLatch idle = new CountDownLatch(1);
        jobs.runWhenIdle(idle::countDown);
        try
        {
            assertTrue("the job ends", idle.await(45, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            throw new AssertionError(e);
        }
    }

    // ---- fixtures ------------------------------------------------------------------------------

    private void character(String name, String gender, String voice)
    {
        db.projectWithTextBlocksDao().insertCharacter(new StoryCharacter(name, gender, voice, 1));
    }

    private void line(String speaker, String text, long start, long end)
    {
        CharacterLine line = new CharacterLine(1, speaker, text);
        line.setStartOffset(start);
        line.setEndOffset(end);
        db.projectWithTextBlocksDao().setCharacterLines(Collections.singletonList(line));
    }

    /** What the fake answers for a request: null = the clip is made. */
    private interface Answer
    {
        @Nullable
        PremiumFailure answer(String text);
    }

    /**
     * A premium engine that answers on the caller's thread. While held, each request waits until
     * {@link #release} (so a queued job stays pending for as long as a test looks at it).
     */
    private static final class FakeEngine implements SceneAudioOrchestrator.PremiumVoiceEngine
    {
        final AtomicInteger calls = new AtomicInteger();
        volatile Answer answer = text -> null;
        private volatile CountDownLatch held = new CountDownLatch(0);

        void hold()
        {
            held = new CountDownLatch(1);
        }

        void release()
        {
            held.countDown();
        }

        @Override
        public void synthesize(String text, String voiceId, String lang, File out, CloudTtsListener l)
        {
            calls.incrementAndGet();
            try
            {
                held.await(45, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            PremiumFailure failure = answer.answer(text);
            if (failure != null)
            {
                l.onFailed(failure);
                return;
            }
            try
            {
                Files.write(out.toPath(), "ID3abc".getBytes(StandardCharsets.UTF_8));
            }
            catch (IOException e)
            {
                throw new AssertionError(e);
            }
            l.onDone(out);
        }
    }

    /** The bake without MediaCodec: it writes the output file and reports. */
    private static final class FakeBaker implements SceneAudioOrchestrator.PageBaker
    {
        final AtomicInteger bakes = new AtomicInteger();

        @Override
        public long getDurationUs(File file)
        {
            return 1_000_000L;
        }

        @Override
        public void bakePage(List<File> lineClips, File ambienceWav, File outputFile,
                             MixingProcessListener listener)
        {
            bakes.incrementAndGet();
            try
            {
                Files.write(outputFile.toPath(), "page".getBytes(StandardCharsets.UTF_8));
            }
            catch (IOException e)
            {
                listener.onError(e.getMessage());
                return;
            }
            listener.onEnd();
        }
    }

    /** The public Music collection: the export removes the file it was given, as the real one does. */
    private static final class FakeMusic
            implements ProjectAudioCleanup.PublicMusic, SceneAudioOrchestrator.MusicExport
    {
        @Override
        public List<PublicAudio> listPublicAudio(String musicSubDir)
        {
            return new ArrayList<>();
        }

        @Override
        public boolean deletePublicAudio(PublicAudio file)
        {
            return false;
        }

        @Override
        public void moveFileToMusicDirectory(File bakedFile, String musicRelPath) throws IOException
        {
            Files.deleteIfExists(bakedFile.toPath());
        }
    }
}
