package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.preference.PreferenceManager;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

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
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;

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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A scene job whose project is deleted while it runs: the real job chain of
 * {@link SceneAudioOrchestrator} over an in-memory database, a real audiobook folder, a fake bake
 * and a fake public Music collection. The delete is the real one
 * ({@link AudiobookRepository#deleteProjectWithMetadataById}) and runs to its END inside a step of
 * the job (a hook in the fake), so each test fixes one order of the two and needs no timing.
 *
 * <p>Every line's clip is already in the folder, so the job voices nothing: no TTS engine runs
 * here. The soundscape is off, so the page bakes without sounds.</p>
 *
 * <p>Projects 1 and 13 share the folder; project 13 is the one deleted.</p>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SceneJobOfDeletedProjectTest
{
    private static final String FOLDER = "New Audiobook";
    private static final String MUSIC = "Music/AudiobookCanvas/" + FOLDER + "/";

    /** A job that never ends, or a delete that never reports, fails the test instead of hanging the build. */
    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private Application app;
    private AudiobookProjectDatabase db;
    private FakeMusic music;
    private FakeBaker baker;
    private AudiobookRepository repository;
    private SceneAudioOrchestrator orchestrator;
    private File folder;
    /** Project 13's book source and its scene. */
    private int source;
    private int scene;
    private File ownClip;
    private File sharedClip;
    private File othersClip;
    private File othersPage;
    private File page;
    private File bakeOutput;

    @Before
    public void setUp() throws IOException
    {
        app = ApplicationProvider.getApplicationContext();
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putBoolean(SoundscapePreferences.KEY_SOUNDSCAPE_ENABLED, false)
                .commit();
        db = Room.inMemoryDatabaseBuilder(app, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        music = new FakeMusic();
        baker = new FakeBaker();
        repository = new AudiobookRepository(app, db, music);
        orchestrator = new SceneAudioOrchestrator(app, db, baker, music, music);
        folder = new File(app.getExternalFilesDir(null), FOLDER);
        assertTrue(folder.mkdirs() || folder.isDirectory());

        project(1);
        project(13);
        source = (int) db.bookSourceDao().insert(new BookSource(13, "book.txt", 100, "UTF-8", new Date()));
        scene = (int) db.sceneDao().insert(new Scene(13, source, 0, 100));
        character(13, "Speaker13", "voice-thirteen");
        character(13, "Narrator", "voice-shared");
        character(1, "Speaker1", "voice-one");
        character(1, "Narrator", "voice-shared");
        line(13, "Narrator", "Chapter One.", 0, 10);
        line(13, "Speaker13", "Only project thirteen says this.", 10, 20);
        line(1, "Narrator", "Chapter One.", 0, 10);
        line(1, "Speaker1", "Only project one says this.", 10, 20);
        // Every line is voiced already: the job has nothing to synthesize.
        sharedClip = clip("voice-shared", "Chapter One.");
        ownClip = clip("voice-thirteen", "Only project thirteen says this.");
        othersClip = clip("voice-one", "Only project one says this.");
        // The other book's page and Music copy, in the same folders.
        othersPage = file(folder, "1_scene_13.mp3");
        music.add("baked_1_scene_13.mp3", MUSIC);

        page = new File(folder, AudioFileNames.scenePageFileName(13, scene));
        bakeOutput = new File(folder, AudioFileNames.bakedPageFileName(page.getName()));
    }

    @After
    public void tearDown()
    {
        db.close();
    }

    // ---- the control: the harness really bakes and publishes -----------------------------------

    @Test
    public void aJobOfAProjectThatStaysPublishesItsPage()
    {
        Result result = runJob();

        assertEquals(1, baker.bakes.get());
        assertEquals("the bake got both lines' clips, in order",
                Collections.singletonList(sharedClip.getName() + "," + ownClip.getName()), baker.inputs);
        assertNull(result.error);
        assertEquals(page, result.page);
        assertTrue(page.isFile());
        assertFalse("the bake output was moved to Music", bakeOutput.exists());
        assertEquals(2, music.names().size());
        assertTrue(music.names().contains(MUSIC + bakeOutput.getName()));
        assertTrue(ownClip.exists());
        assertTrue(sharedClip.exists());
        assertTrue(othersClip.exists());
    }

    /** A job that fails for a project that is still there removes nothing of it. */
    @Test
    public void aFailedBakeOfAProjectThatStaysLeavesItsEarlierPageAndClips() throws IOException
    {
        File earlierPage = file(folder, page.getName());
        music.add(bakeOutput.getName(), MUSIC);
        baker.failure = "the encoder gave up";

        Result result = runJob();

        assertEquals(1, baker.bakes.get());
        assertEquals("the encoder gave up", result.error);
        assertTrue(earlierPage.exists());
        assertTrue(music.names().contains(MUSIC + bakeOutput.getName()));
        assertTrue(ownClip.exists());
        assertNotNull(db.textBlockWithDataDao().getProjectByIdSync(13));
    }

    // ---- deleted before the job starts ---------------------------------------------------------

    @Test
    public void aJobQueuedForADeletedProjectWritesNothing()
    {
        delete(13);

        Result result = runJob();

        assertEquals(0, baker.bakes.get());
        assertNotNull("the job reports an error, not a page", result.error);
        assertNull(result.page);
        assertNothingOfProject13IsLeft();
    }

    // ---- deleted while the job runs ------------------------------------------------------------

    /** The job is past its last read of the lines; the delete has cleaned up before the bake. */
    @Test
    public void deletedBeforeTheBake_theJobDoesNotBake()
    {
        baker.beforeDuration = once(() -> delete(13));

        Result result = runJob();

        assertEquals("the hook ran", 1, hooksRun.get());
        assertEquals("no bake for a book that is gone", 0, baker.bakes.get());
        assertNotNull("the job reports an error, not a page", result.error);
        assertNull(result.page);
        assertNothingOfProject13IsLeft();
    }

    /**
     * The delete ran to its end while the page was being baked, before the bake wrote its output:
     * the output appears after the delete's cleanup and must not be published.
     */
    @Test
    public void deletedDuringTheBake_theJobPublishesNothing()
    {
        baker.duringBake = once(() -> delete(13));

        Result result = runJob();

        assertEquals("the hook ran", 1, hooksRun.get());
        assertEquals(1, baker.bakes.get());
        assertNotNull("the job reports an error, not a page", result.error);
        assertNull("no page is reported for a book that is gone", result.page);
        assertEquals("nothing was exported to Music", 0, music.exports.get());
        assertNothingOfProject13IsLeft();
    }

    /**
     * The delete ran to its end between the job's last look at the project and the job's last
     * write: the delete's own cleanup found nothing of this page, so the job must remove what it
     * wrote afterwards (the page, the Music copy, a clip that landed late, a re-made sounds folder).
     */
    @Test
    public void deletedWhileThePageIsPublished_theJobRemovesWhatItWroteAfterwards() throws IOException
    {
        File sounds = SoundGenRepository.projectDir(app, 13);
        File[] lateClip = new File[1];
        boolean[] pageWasCopied = new boolean[1];
        boolean[] deleteRemovedIt = new boolean[1];
        music.duringExport = once(() -> {
            pageWasCopied[0] = page.isFile();
            delete(13);
            deleteRemovedIt[0] = !page.exists();
            // What a job can still write after the delete has cleaned up.
            lateClip[0] = unchecked(() -> clip("voice-thirteen", "A line that was still being voiced."));
            unchecked(() -> file(Files.createDirectories(sounds.toPath()).toFile(), "gen_bed_desert_3.wav"));
        });

        Result result = runJob();

        assertEquals("the hook ran", 1, hooksRun.get());
        assertEquals(1, music.exports.get());
        assertTrue("the page was already copied when the delete came", pageWasCopied[0]);
        assertTrue("the delete removed the page it found", deleteRemovedIt[0]);
        assertNotNull("the job reports an error, not a page", result.error);
        assertNull("no page is reported for a book that is gone", result.page);
        assertFalse("a clip only the deleted book spoke", lateClip[0].exists());
        assertFalse("the deleted book's generated sounds", sounds.exists());
        assertNothingOfProject13IsLeft();
    }

    /** Both of the deleted project's scenes were being made: neither leaves a page. */
    @Test
    public void twoRunningJobsOfTheDeletedProjectBothLeaveNothing()
    {
        int second = (int) db.sceneDao().insert(new Scene(13, source, 0, 100));
        baker.duringBake = once(() -> delete(13));
        Result first = new Result();
        Result other = new Result();

        orchestrator.enqueueScene(13, scene, true, first);
        orchestrator.enqueueScene(13, second, true, other);
        awaitIdle();

        assertEquals("the hook ran", 1, hooksRun.get());
        assertNull(first.page);
        assertNull(other.page);
        assertFalse(new File(folder, AudioFileNames.scenePageFileName(13, second)).exists());
        assertNothingOfProject13IsLeft();
    }

    // ---- what "nothing left" means -------------------------------------------------------------

    /** Project 13's page, bake output, Music copy and own clip are gone; project 1's files are all there. */
    private void assertNothingOfProject13IsLeft()
    {
        assertNull(db.textBlockWithDataDao().getProjectByIdSync(13));
        assertFalse("the page", page.exists());
        assertFalse("the bake output", bakeOutput.exists());
        assertEquals("only the other book's copy is in Music",
                Collections.singletonList(MUSIC + "baked_1_scene_13.mp3"), music.names());
        assertFalse("a clip only the deleted book spoke", ownClip.exists());
        assertTrue("the other book speaks it too", sharedClip.exists());
        assertTrue(othersClip.exists());
        assertTrue(othersPage.exists());
        File[] left = folder.listFiles();
        assertNotNull(left);
        assertEquals("the other book's page and two clips", 3, left.length);
    }

    // ---- driving the job -----------------------------------------------------------------------

    /** What the job told its listener. */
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

    /** Runs project 13's scene job (a manual re-bake) to its very end. */
    private Result runJob()
    {
        Result result = new Result();
        orchestrator.enqueueScene(13, scene, true, result);
        awaitIdle();
        return result;
    }

    /** Idle is reported after a job's last step, also the one that cleans up. */
    private void awaitIdle()
    {
        CountDownLatch idle = new CountDownLatch(1);
        orchestrator.runWhenIdle(idle::countDown);
        await(idle, "the job ends");
    }

    /** The real delete, from start to its report: its own cleanup is done when this returns. */
    private void delete(int projectId)
    {
        CountDownLatch done = new CountDownLatch(1);
        repository.deleteProjectWithMetadataById(projectId, done::countDown);
        await(done, "the delete reports back");
    }

    private static void await(CountDownLatch latch, String what)
    {
        try
        {
            assertTrue(what, latch.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            throw new AssertionError(e);
        }
    }

    private final AtomicInteger hooksRun = new AtomicInteger();

    /** A hook that runs the first time it is reached, and only then; {@code hooksRun} says that it did. */
    private Runnable once(Runnable hook)
    {
        return () -> {
            if (hooksRun.compareAndSet(0, 1))
            {
                hook.run();
            }
        };
    }

    private interface IoCall<T>
    {
        T call() throws IOException;
    }

    private static <T> T unchecked(IoCall<T> call)
    {
        try
        {
            return call.call();
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
    }

    // ---- fixtures ------------------------------------------------------------------------------

    private void project(int id)
    {
        AudiobookProject project = new AudiobookProject(
                "1", false, 0, "Book " + id, "in.txt", "out.xml", FOLDER, new Date(), new Date());
        project.setId(id);
        db.projectWithMetadataDao().insertProject(project);
        db.projectWithMetadataDao().insertAudiobookData(new AudiobookData(id, "Book", "Author", "en_US", ""));
    }

    private void character(int projectId, String name, String voice)
    {
        db.projectWithTextBlocksDao().insertCharacter(new StoryCharacter(name, "unknown", voice, projectId));
    }

    private void line(int projectId, String speaker, String text, long start, long end)
    {
        CharacterLine line = new CharacterLine(projectId, speaker, text);
        line.setStartOffset(start);
        line.setEndOffset(end);
        db.projectWithTextBlocksDao().setCharacterLines(Collections.singletonList(line));
    }

    /** A cached Android-TTS clip (the default engine), named from the literal components of its key. */
    private File clip(String voice, String text) throws IOException
    {
        return file(folder, AudioFileNames.clipFileName("ON_DEVICE", voice, "en_US", text, null));
    }

    private static File file(File dir, String name) throws IOException
    {
        File f = new File(dir, name);
        Files.write(f.toPath(), "audio".getBytes(StandardCharsets.UTF_8));
        return f;
    }

    /** The bake without MediaCodec: it writes the output file and reports. */
    private static final class FakeBaker implements SceneAudioOrchestrator.PageBaker
    {
        final AtomicInteger bakes = new AtomicInteger();
        /** Each bake's input clip names, comma-separated. */
        final List<String> inputs = Collections.synchronizedList(new ArrayList<>());
        /** Reached when the job measures its clips: after its last read of the lines, before the bake. */
        volatile Runnable beforeDuration;
        /** Reached inside the bake, before it writes its output. */
        volatile Runnable duringBake;
        /** Non-null: the bake fails with this message and leaves no output. */
        volatile String failure;

        @Override
        public long getDurationUs(File file)
        {
            Runnable hook = beforeDuration;
            if (hook != null)
            {
                hook.run();
            }
            return 1_000_000L;
        }

        @Override
        public void bakePage(List<File> lineClips, File ambienceWav, File outputFile,
                             MixingProcessListener listener)
        {
            bakes.incrementAndGet();
            StringBuilder names = new StringBuilder();
            for (File clip : lineClips)
            {
                names.append(names.length() == 0 ? "" : ",").append(clip.getName());
            }
            inputs.add(names.toString());
            if (failure != null)
            {
                listener.onError(failure);
                return;
            }
            Runnable hook = duringBake;
            if (hook != null)
            {
                hook.run();
            }
            unchecked(() -> file(outputFile.getParentFile(), outputFile.getName()));
            listener.onEnd();
        }
    }

    /**
     * The public Music collection as a list: what the delete lists and removes, and what the job
     * exports to. Like the real export it removes the file it was given once the copy is written.
     */
    private static final class FakeMusic
            implements ProjectAudioCleanup.PublicMusic, SceneAudioOrchestrator.MusicExport
    {
        private final List<PublicAudio> files = Collections.synchronizedList(new ArrayList<>());
        private final AtomicInteger nextId = new AtomicInteger(1);
        final AtomicInteger exports = new AtomicInteger();
        /** Reached inside the export: the page is being read, its copy is not in the collection yet. */
        volatile Runnable duringExport;

        void add(String displayName, String relativePath)
        {
            files.add(new PublicAudio(nextId.getAndIncrement(), displayName, relativePath));
        }

        /** {@code <relative path><name>} of every file in the collection, in the order they came. */
        List<String> names()
        {
            List<String> names = new ArrayList<>();
            synchronized (files)
            {
                for (PublicAudio f : files)
                {
                    names.add(f.relativePath + f.displayName);
                }
            }
            return names;
        }

        @Override
        public List<PublicAudio> listPublicAudio(String musicSubDir)
        {
            synchronized (files)
            {
                return new ArrayList<>(files);
            }
        }

        @Override
        public boolean deletePublicAudio(PublicAudio file)
        {
            return files.remove(file);
        }

        @Override
        public void moveFileToMusicDirectory(File bakedFile, String musicRelPath) throws IOException
        {
            exports.incrementAndGet();
            // The real export copies from an open stream: a file removed meanwhile is still copied.
            Files.readAllBytes(bakedFile.toPath());
            // Not under a lock: the hook runs a delete, which lists and removes on another thread.
            Runnable hook = duringExport;
            if (hook != null)
            {
                hook.run();
            }
            add(bakedFile.getName(), "Music/" + musicRelPath + "/");
            Files.deleteIfExists(bakedFile.toPath());
        }
    }
}
