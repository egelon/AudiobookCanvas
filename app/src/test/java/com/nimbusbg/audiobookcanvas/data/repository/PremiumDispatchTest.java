package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.repository.ProjectAudioCleanup.PublicAudio;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SecureKeyStore;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.VaultTestSupport;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Scene jobs voiced by a premium cloud engine: the real job chain of
 * {@link SceneAudioOrchestrator} over an in-memory database and a real audiobook folder, with a
 * fake bake and fake premium engines (the {@code PremiumVoiceEngine} seam). The fakes answer on
 * the caller's thread, as the repositories do for a request that never leaves the phone, so the
 * order of the requests is the order of the lines.
 *
 * <p>Three lines, every clip missing unless a test writes it. The soundscape is off. The rule
 * pinned here: a premium job never falls back, never bakes a page with a hole, and an
 * account-level failure stops the job's sending.</p>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PremiumDispatchTest
{
    private static final String FOLDER = "New Audiobook";
    private static final String LANG = "en_US";
    private static final PremiumKeys.Provider EL = PremiumKeys.Provider.ELEVENLABS;
    private static final PremiumKeys.Provider SNX = PremiumKeys.Provider.SONIOX;

    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private Application app;
    private AudiobookProjectDatabase db;
    private FakeBaker baker;
    private FakeMusic music;
    private FakeEngine elevenLabs;
    private FakeEngine soniox;
    private SceneAudioOrchestrator orchestrator;
    private File folder;
    private Scene scene;
    private File page;
    private final List<CharacterLine> lines = new ArrayList<>();
    private final List<StoryCharacter> roster = new ArrayList<>();

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        VaultTestSupport.install();
        PreferenceManager.getDefaultSharedPreferences(app).edit().clear()
                .putBoolean(SoundscapePreferences.KEY_SOUNDSCAPE_ENABLED, false)
                .putString(VoicePreferences.KEY_VOICE_ENGINE, VoicePreferences.ENGINE_ELEVENLABS)
                .commit();
        app.getSharedPreferences(SecureKeyStore.FILE, Context.MODE_PRIVATE).edit().clear().commit();
        db = Room.inMemoryDatabaseBuilder(app, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        baker = new FakeBaker();
        elevenLabs = new FakeEngine();
        soniox = new FakeEngine();
        Map<VoiceMode, SceneAudioOrchestrator.PremiumVoiceEngine> engines = new EnumMap<>(VoiceMode.class);
        engines.put(VoiceMode.ELEVENLABS, elevenLabs);
        engines.put(VoiceMode.SONIOX, soniox);
        music = new FakeMusic();
        orchestrator = new SceneAudioOrchestrator(app, db, baker, music, music, engines);
        folder = new File(app.getExternalFilesDir(null), FOLDER);
        assertTrue(folder.mkdirs() || folder.isDirectory());

        AudiobookProject project = new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", FOLDER, new Date(), new Date());
        project.setId(1);
        db.projectWithMetadataDao().insertProject(project);
        db.projectWithMetadataDao().insertAudiobookData(new AudiobookData(1, "Book", "Author", LANG, ""));
        int source = (int) db.bookSourceDao().insert(new BookSource(1, "book.txt", 100, "UTF-8", new Date()));
        scene = new Scene(1, source, 0, 100);
        scene.setId((int) db.sceneDao().insert(scene));
        character("Narrator", "none", "el:JBFqnCBsd6RMkjVDRZzb");
        character("Anna", "female", "el:EXAVITQu4vr4xnSDxMaL");
        line("Narrator", "Chapter One.", null, null, 0, 10);
        line("Anna", "Hello there.", "angry", "Hello <gasp> there.", 10, 20);
        line("Narrator", "She left.", null, null, 20, 30);
        page = new File(folder, AudioFileNames.scenePageFileName(1, scene.getId()));
    }

    @After
    public void tearDown()
    {
        db.close();
        VaultTestSupport.uninstall();
    }

    // ---- the page bakes only when every line was voiced ---------------------------------------

    @Test
    public void allLinesOk_pageBakes()
    {
        validatedKey(EL);

        Result result = runJob();

        assertNull(result.error);
        assertEquals(page, result.page);
        assertEquals(3, elevenLabs.calls.get());
        assertEquals("the Soniox engine is not asked", 0, soniox.calls.get());
        assertEquals(1, baker.bakes.get());
        for (CharacterLine line : lines)
        {
            assertTrue(clipOf(VoiceMode.ELEVENLABS, line).isFile());
        }
        assertTrue("the engine got the line's ElevenLabs tags",
                elevenLabs.texts.contains("[angry] Hello [gasps] there."));
    }

    @Test
    public void soniox_usesTheSonioxEngine()
    {
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putString(VoicePreferences.KEY_VOICE_ENGINE, VoicePreferences.ENGINE_SONIOX).commit();
        validatedKey(SNX);

        Result result = runJob();

        assertNull(result.error);
        assertEquals(page, result.page);
        assertEquals(3, soniox.calls.get());
        assertEquals(0, elevenLabs.calls.get());
        assertTrue(soniox.texts.contains("[angry] Hello [gasps] there."));
        for (CharacterLine line : lines)
        {
            assertTrue(clipOf(VoiceMode.SONIOX, line).isFile());
        }
    }

    @Test
    public void accountFailure_stopsSendingAndBakesNothing()
    {
        validatedKey(EL);
        elevenLabs.answer = (text, attempt) -> new PremiumFailure(EL, PremiumFailure.Kind.KEY_REJECTED, 401, 0);

        Result result = runJob();

        assertNotNull(result.error);
        assertTrue(result.error, result.error.contains("ElevenLabs"));
        assertTrue(result.error, result.error.contains("key rejected"));
        assertNull(result.page);
        assertEquals("lines 2 and 3 are never sent", 1, elevenLabs.calls.get());
        assertFalse(page.exists());
        assertEquals(0, baker.bakes.get());
    }

    /**
     * The engine answers from its own thread, as OkHttp does: lines 1 and 2 are in flight (both
     * permits taken) and the job thread waits for a permit for line 3. Line 1's account-level
     * failure is recorded before its permit goes back, so the job thread that takes that permit
     * never sends line 3.
     */
    @Test
    public void accountFailureFromTheNetworkThread_theLineWaitingForAPermitIsNeverSent() throws Exception
    {
        validatedKey(EL);
        HeldEngine held = new HeldEngine();
        Map<VoiceMode, SceneAudioOrchestrator.PremiumVoiceEngine> engines = new EnumMap<>(VoiceMode.class);
        engines.put(VoiceMode.ELEVENLABS, held);
        orchestrator = new SceneAudioOrchestrator(app, db, baker, music, music, engines);
        Result result = new Result();

        orchestrator.enqueueScene(1, scene.getId(), true, result);
        assertTrue("lines 1 and 2 are in flight",
                held.arrived.tryAcquire(SceneAudioOrchestrator.PREMIUM_CONCURRENCY, 30, TimeUnit.SECONDS));
        held.answerOnAnotherThread(0, null, new PremiumFailure(EL, PremiumFailure.Kind.KEY_REJECTED, 401, 0));
        held.answerOnAnotherThread(1, "ID3abc", null);
        awaitIdle();

        assertEquals("line 3 is never sent", 2, held.requests.size());
        assertNotNull(result.error);
        assertTrue(result.error, result.error.contains("key rejected"));
        assertNull(result.page);
        assertFalse(page.exists());
        assertEquals(0, baker.bakes.get());
    }

    @Test
    public void retryable_thenOk_bakes()
    {
        validatedKey(EL);
        elevenLabs.answer = (text, attempt) -> text.contains("Hello") && attempt == 1
                ? new PremiumFailure(EL, PremiumFailure.Kind.RETRYABLE, 429, 1) : null;

        Result result = runJob();

        assertNull(result.error);
        assertEquals(page, result.page);
        assertEquals(2, elevenLabs.callsFor("Hello"));
        assertEquals(4, elevenLabs.calls.get());
        assertEquals(1, baker.bakes.get());
    }

    /**
     * A line that stays RETRYABLE is tried {@code PREMIUM_MAX_ATTEMPTS} times, then fails the
     * scene (not account-level: the other lines are still voiced and stay cached).
     */
    @Test
    public void oneOffAfterRetries_bakesNothing()
    {
        validatedKey(EL);
        elevenLabs.answer = (text, attempt) -> text.contains("Hello")
                ? new PremiumFailure(EL, PremiumFailure.Kind.RETRYABLE, 503, 1) : null;

        Result result = runJob();

        assertNotNull(result.error);
        assertTrue(result.error, result.error.contains("ElevenLabs"));
        assertTrue(result.error, result.error.contains("503"));
        assertNull(result.page);
        assertEquals(SceneAudioOrchestrator.PREMIUM_MAX_ATTEMPTS, elevenLabs.callsFor("Hello"));
        assertFalse(page.exists());
        assertEquals(0, baker.bakes.get());
        assertTrue("a voiced line stays cached", clipOf(VoiceMode.ELEVENLABS, lines.get(0)).isFile());
        assertTrue("a voiced line stays cached", clipOf(VoiceMode.ELEVENLABS, lines.get(2)).isFile());
        assertFalse(clipOf(VoiceMode.ELEVENLABS, lines.get(1)).exists());
    }

    // ---- the key ------------------------------------------------------------------------------

    @Test
    public void noValidatedKey_failsBeforeAnyRequest()
    {
        Result result = runJob();

        assertEquals(0, elevenLabs.calls.get());
        assertNotNull(result.error);
        assertTrue(result.error, result.error.contains("ElevenLabs"));
        assertTrue(result.error, result.error.contains("no validated key"));
        assertNull(result.page);
        assertFalse(page.exists());
        assertEquals(0, baker.bakes.get());
    }

    /** A key that is stored but has not passed its check is no key to a job. */
    @Test
    public void keyNotValidated_failsBeforeAnyRequest()
    {
        PremiumKeys.setKey(app, EL, "k");

        Result result = runJob();

        assertEquals(0, elevenLabs.calls.get());
        assertNotNull(result.error);
        assertTrue(result.error, result.error.contains("no validated key"));
        assertNull(result.page);
    }

    @Test
    public void noValidatedKey_allClipsCached_stillBakes() throws IOException
    {
        for (CharacterLine line : lines)
        {
            Files.write(clipOf(VoiceMode.ELEVENLABS, line).toPath(), "ID3abc".getBytes(StandardCharsets.UTF_8));
        }

        Result result = runJob();

        assertNull(result.error);
        assertEquals(page, result.page);
        assertEquals(0, elevenLabs.calls.get());
        assertEquals(1, baker.bakes.get());
    }

    // ---- the positive invariant --------------------------------------------------------------

    @Test
    public void callbackOkButNoFile_bakesNothing()
    {
        validatedKey(EL);
        elevenLabs.writeFile = false;

        Result result = runJob();

        assertNotNull(result.error);
        assertTrue(result.error, result.error.contains("ElevenLabs"));
        assertNull(result.page);
        assertFalse(page.exists());
        assertEquals(0, baker.bakes.get());
    }

    // ---- driving the job -----------------------------------------------------------------------

    private void validatedKey(PremiumKeys.Provider provider)
    {
        PremiumKeys.setKey(app, provider, "k");
        PremiumKeys.markValidated(app, provider, "k");
        assertTrue(PremiumKeys.isReady(app, provider));
    }

    /** The clip the job writes for {@code line} under {@code mode}, named by the job's own helpers. */
    private File clipOf(VoiceMode mode, CharacterLine line)
    {
        Map<String, StoryCharacter> byName = SceneAudioOrchestrator.rosterByName(roster);
        String voice = SceneAudioOrchestrator.resolveVoice(line, scene, byName, mode);
        SceneAudioOrchestrator.SpokenInput in = SceneAudioOrchestrator.renderFor(mode, line, line.getLine(), false);
        return new File(folder, AudioFileNames.clipFileName(
                SceneAudioOrchestrator.clipModeKey(mode), voice, LANG, in.text, in.instructions));
    }

    private static final class Result implements SceneAudioOrchestrator.SceneAudioListener
    {
        volatile File page;
        volatile String error;

        @Override
        public void onProgress(double fraction)
        {
        }

        @Override
        public void onEnd(File pageFile)
        {
            page = pageFile;
        }

        @Override
        public void onError(String message)
        {
            error = message;
        }
    }

    /** Runs the scene's job (a manual re-bake) to its very end. */
    private Result runJob()
    {
        Result result = new Result();
        orchestrator.enqueueScene(1, scene.getId(), true, result);
        awaitIdle();
        return result;
    }

    /** Idle is reported after the job's last step. */
    private void awaitIdle()
    {
        CountDownLatch idle = new CountDownLatch(1);
        orchestrator.runWhenIdle(idle::countDown);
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
        StoryCharacter c = new StoryCharacter(name, gender, voice, 1);
        db.projectWithTextBlocksDao().insertCharacter(c);
        roster.add(c);
    }

    private void line(String speaker, String text, @Nullable String mood, @Nullable String performance,
                      long start, long end)
    {
        CharacterLine line = new CharacterLine(1, speaker, text);
        line.setMood(mood);
        line.setPerformance(performance);
        line.setStartOffset(start);
        line.setEndOffset(end);
        db.projectWithTextBlocksDao().setCharacterLines(Collections.singletonList(line));
        lines.add(line);
    }

    /** What a fake answers for a request: null = the clip is made. */
    private interface Answer
    {
        @Nullable
        PremiumFailure answer(String text, int attempt);
    }

    /** A premium engine that answers on the caller's thread. */
    private static final class FakeEngine implements SceneAudioOrchestrator.PremiumVoiceEngine
    {
        final AtomicInteger calls = new AtomicInteger();
        final List<String> texts = Collections.synchronizedList(new ArrayList<>());
        private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
        volatile Answer answer = (text, attempt) -> null;
        /** False: report the clip as made without writing it. */
        volatile boolean writeFile = true;

        int callsFor(String part)
        {
            int n = 0;
            for (Map.Entry<String, AtomicInteger> e : attempts.entrySet())
            {
                if (e.getKey().contains(part))
                {
                    n += e.getValue().get();
                }
            }
            return n;
        }

        @Override
        public void synthesize(String text, String voiceId, String lang, File out, CloudTtsListener l)
        {
            calls.incrementAndGet();
            texts.add(text);
            int attempt = attempts.computeIfAbsent(text, t -> new AtomicInteger()).incrementAndGet();
            PremiumFailure failure = answer.answer(text, attempt);
            if (failure != null)
            {
                l.onFailed(failure);
                return;
            }
            if (writeFile)
            {
                try
                {
                    Files.write(out.toPath(), "ID3abc".getBytes(StandardCharsets.UTF_8));
                }
                catch (IOException e)
                {
                    throw new AssertionError(e);
                }
            }
            l.onDone(out);
        }
    }

    /** A premium engine that holds every request until the test answers it, from a thread of its own. */
    private static final class HeldEngine implements SceneAudioOrchestrator.PremiumVoiceEngine
    {
        /** Each request's clip path and listener, in the order they were sent. */
        final List<Object[]> requests = Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.Semaphore arrived = new java.util.concurrent.Semaphore(0);

        @Override
        public void synthesize(String text, String voiceId, String lang, File out, CloudTtsListener l)
        {
            requests.add(new Object[]{out, l});
            arrived.release();
        }

        /** Answers request {@code index} on a new thread and waits for that answer to be handled. */
        void answerOnAnotherThread(int index, @Nullable String bytes, @Nullable PremiumFailure failure)
                throws InterruptedException
        {
            File out = (File) requests.get(index)[0];
            CloudTtsListener l = (CloudTtsListener) requests.get(index)[1];
            Thread network = new Thread(() -> {
                if (failure != null)
                {
                    l.onFailed(failure);
                    return;
                }
                try
                {
                    Files.write(out.toPath(), bytes.getBytes(StandardCharsets.UTF_8));
                }
                catch (IOException e)
                {
                    throw new AssertionError(e);
                }
                l.onDone(out);
            });
            network.start();
            network.join(30_000);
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
