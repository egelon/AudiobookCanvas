package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.repository.ProjectAudioCleanup.PublicAudio;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;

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
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * What deleting a project leaves on the device, through {@link AudiobookRepository}'s delete
 * methods over an in-memory database, real folders and a fake public Music collection. The delete
 * dialog promises "permanently removes its audio": the project's baked pages (app folder AND the
 * public Music copies) and the line clips no other project needs go; another project's files never
 * do (ids 1 and 13 share a folder here); the copy of the imported book stays (owner decision).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ProjectDeleteCleanupTest
{
    private static final String FOLDER = "New Audiobook";
    private static final String MUSIC = "Music/AudiobookCanvas/" + FOLDER + "/";

    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private Application app;
    private AudiobookProjectDatabase db;
    private FakeMusic music;
    private AudiobookRepository repository;
    /** The folder both projects keep their pages and clips in (same audiobook name). */
    private File folder;

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(app, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        music = new FakeMusic();
        repository = new AudiobookRepository(app, db, music);
        project(1, FOLDER);
        project(13, FOLDER);
        folder = new File(app.getExternalFilesDir(null), FOLDER);
        assertTrue(folder.mkdirs() || folder.isDirectory());
    }

    @After
    public void tearDown()
    {
        db.close();
    }

    // ---- the pages in the app's own folder -----------------------------------------------------

    @Test
    public void deletingAProjectRemovesItsPagesFromTheAppFolder() throws IOException
    {
        File page = file(folder, "13_scene_499.mp3");
        File translatedPage = file(folder, "13_scene_500_bg_BG.mp3");
        File unmovedBake = file(folder, "baked_13_scene_501.mp3");
        File othersPage = file(folder, "1_scene_13.mp3");
        File othersBake = file(folder, "baked_1_scene_13.mp3");
        File longerId = file(folder, "131_scene_4.mp3");
        File stranger = file(folder, "notes.txt");

        delete(13);

        assertFalse(page.exists());
        assertFalse(translatedPage.exists());
        assertFalse("a bake whose move to Music failed", unmovedBake.exists());
        assertTrue("project 1's page of scene 13", othersPage.exists());
        assertTrue(othersBake.exists());
        assertTrue("project 131 is not project 13", longerId.exists());
        assertTrue(stranger.exists());
        assertNull(db.textBlockWithDataDao().getProjectByIdSync(13));
    }

    @Test
    public void onlyTheProjectsOwnFolderIsCleaned() throws IOException
    {
        File otherFolder = new File(app.getExternalFilesDir(null), "Another Book");
        assertTrue(otherFolder.mkdirs());
        File sameNameElsewhere = file(otherFolder, "13_scene_499.mp3");
        music.add(7, "baked_13_scene_499.mp3", "Music/AudiobookCanvas/Another Book/");

        delete(13);

        assertTrue(sameNameElsewhere.exists());
        assertEquals(Collections.singletonList(7L), music.ids());
    }

    // ---- the copies in the public Music folder -------------------------------------------------

    @Test
    public void deletingAProjectRemovesItsCopiesFromThePublicMusicFolder()
    {
        music.add(1, "baked_13_scene_499.mp3", MUSIC);
        music.add(2, "baked_13_scene_500.mp3", MUSIC);
        music.add(3, "baked_13_scene_500 (1).mp3", MUSIC);          // baked again: the library numbers it
        music.add(4, "baked_13_scene_501_bg_BG.mp3", MUSIC);
        music.add(5, "baked_1_scene_13.mp3", MUSIC);                // project 1's page of scene 13
        music.add(6, "baked_131_scene_4.mp3", MUSIC);
        music.add(7, "baked_13_textBlock_4.mp3", MUSIC);            // not a scene page
        music.add(8, "baked_13_scene_499.mp3", "Music/Some Player/");
        music.add(9, "My own recording.mp3", MUSIC);

        delete(13);

        assertEquals(Arrays.asList(5L, 6L, 7L, 8L, 9L), music.ids());
        assertEquals("asked for the project's own Music folder",
                Collections.singletonList("AudiobookCanvas/" + FOLDER), music.asked);
    }

    @Test
    public void aCopyTheAppMayNotDeleteDoesNotStopTheDelete() throws IOException
    {
        File page = file(folder, "13_scene_499.mp3");
        music.add(1, "baked_13_scene_499.mp3", MUSIC);
        music.add(2, "baked_13_scene_500.mp3", MUSIC);              // another app's file now
        music.add(3, "baked_13_scene_501.mp3", MUSIC);              // gone by the time it is deleted
        music.add(4, "baked_13_scene_502.mp3", MUSIC);
        music.notOwned.add(2L);
        music.alreadyGone.add(3L);

        delete(13);

        assertEquals("the others are still removed", Collections.singletonList(2L), music.ids());
        assertFalse(page.exists());
        assertNull(db.textBlockWithDataDao().getProjectByIdSync(13));
    }

    @Test
    public void aMusicLibraryThatCannotBeReadDoesNotStopTheDelete() throws IOException
    {
        File page = file(folder, "13_scene_499.mp3");
        File clip = clip("voice-thirteen", "Only project thirteen says this.");
        line(13, "Only project thirteen says this.");
        music.listFails = true;

        delete(13);

        assertFalse(page.exists());
        assertFalse("the steps after the library still run", clip.exists());
        assertNull(db.textBlockWithDataDao().getProjectByIdSync(13));
    }

    // ---- the line clips ------------------------------------------------------------------------

    @Test
    public void deletingAProjectRemovesTheClipsNoOtherProjectNeeds() throws IOException
    {
        character(1, "Narrator", "voice-shared");
        character(13, "Narrator", "voice-shared");
        line(13, "Only project thirteen says this.");
        line(13, "Narrator", "Chapter One.");
        line(1, "Narrator", "Chapter One.");
        line(1, "Only project one says this.");
        File own = clip("voice-thirteen", "Only project thirteen says this.");
        File shared = clip("voice-shared", "Chapter One.");
        File others = clip("voice-one", "Only project one says this.");

        delete(13);

        assertFalse("only the deleted project spoke it", own.exists());
        assertTrue("project 1 still speaks it", shared.exists());
        assertTrue(others.exists());
    }

    // ---- what stays, and what already went -----------------------------------------------------

    @Test
    public void deletingAProjectLeavesTheBookCopyOnTheDevice() throws IOException
    {
        File book = new BookSourceRepository(app).sourceFileFor(13);
        Files.write(book.toPath(), "Call me Ishmael.".getBytes(StandardCharsets.UTF_8));
        file(folder, "13_scene_499.mp3");

        delete(13);

        assertTrue("owner decision: the imported book's copy stays", book.exists());
        assertEquals("Call me Ishmael.", new String(Files.readAllBytes(book.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void deletingAProjectStillRemovesItsGeneratedSounds() throws IOException
    {
        File sounds = new File(new File(app.getFilesDir(), "ambience_gen"), "13");
        assertTrue(sounds.mkdirs());
        File wind = file(sounds, "gen_bed_desert_3.wav");
        File othersSounds = new File(new File(app.getFilesDir(), "ambience_gen"), "1");
        assertTrue(othersSounds.mkdirs());
        File rain = file(othersSounds, "gen_bed_rain_1.wav");
        // And the ElevenLabs sounds, which live in a folder of their own.
        File paid = new File(new File(app.getFilesDir(), "ambience_el"), "13");
        assertTrue(paid.mkdirs());
        File paidWind = file(paid, "el_bed_desert_3.wav");
        File othersPaid = new File(new File(app.getFilesDir(), "ambience_el"), "1");
        assertTrue(othersPaid.mkdirs());
        File paidRain = file(othersPaid, "el_bed_rain_1.wav");

        delete(13);

        assertFalse(wind.exists());
        assertFalse(sounds.exists());
        assertTrue(rain.exists());
        assertFalse(paidWind.exists());
        assertFalse(paid.exists());
        assertTrue(paidRain.exists());
    }

    // ---- every way a project is deleted --------------------------------------------------------

    @Test
    public void deletingSeveralProjectsCleansUpAfterEachOfThem() throws IOException
    {
        project(2, FOLDER);
        File page1 = file(folder, "1_scene_13.mp3");
        File page13 = file(folder, "13_scene_499.mp3");
        File page2 = file(folder, "2_scene_7.mp3");
        music.add(1, "baked_1_scene_13.mp3", MUSIC);
        music.add(2, "baked_13_scene_499.mp3", MUSIC);
        music.add(3, "baked_2_scene_7.mp3", MUSIC);
        CountDownLatch done = new CountDownLatch(1);

        repository.deleteProjectsWithMetadataByIds(Arrays.asList(1, 13), done::countDown);
        await(done);

        assertFalse(page1.exists());
        assertFalse(page13.exists());
        assertTrue(page2.exists());
        assertEquals(Collections.singletonList(3L), music.ids());
    }

    @Test
    public void theOlderDeleteByProjectIdCleansUpToo() throws IOException
    {
        File page = file(folder, "13_scene_499.mp3");
        music.add(1, "baked_13_scene_499.mp3", MUSIC);
        CountDownLatch done = new CountDownLatch(1);

        repository.deleteTextBlocksByProjectId(13, done::countDown);
        await(done);

        assertFalse(page.exists());
        assertTrue(music.ids().isEmpty());
    }

    @Test
    public void deletingAProjectThatIsAlreadyGoneStillReports()
    {
        music.add(1, "baked_99_scene_1.mp3", MUSIC);

        delete(99);

        assertEquals("no folder is known for it: nothing is guessed", Collections.singletonList(1L), music.ids());
    }

    // ---- fixtures ------------------------------------------------------------------------------

    private void delete(int projectId)
    {
        CountDownLatch done = new CountDownLatch(1);
        repository.deleteProjectWithMetadataById(projectId, done::countDown);
        await(done);
    }

    private static void await(CountDownLatch done)
    {
        try
        {
            assertTrue("the delete reports back", done.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            throw new AssertionError(e);
        }
    }

    private void project(int id, String audiobookFolder)
    {
        AudiobookProject project = new AudiobookProject(
                "1", false, 0, "Book " + id, "in.txt", "out.xml", audiobookFolder, new Date(), new Date());
        project.setId(id);
        db.projectWithMetadataDao().insertProject(project);
        db.projectWithMetadataDao().insertAudiobookData(new AudiobookData(id, "Book", "Author", "en_US", ""));
    }

    private void character(int projectId, String name, String voice)
    {
        db.projectWithTextBlocksDao().insertCharacter(new StoryCharacter(name, "unknown", voice, projectId));
    }

    /** A line of the project's own speaker, whose voice is {@code voice-one} / {@code voice-thirteen}. */
    private void line(int projectId, String text)
    {
        String speaker = "Speaker" + projectId;
        character(projectId, speaker, projectId == 13 ? "voice-thirteen" : "voice-one");
        line(projectId, speaker, text);
    }

    private void line(int projectId, String speaker, String text)
    {
        CharacterLine line = new CharacterLine(projectId, speaker, text);
        line.setStartOffset(0);
        line.setEndOffset(10);   // a real span: the sweep reads lines by span overlap
        db.projectWithTextBlocksDao().setCharacterLines(Collections.singletonList(line));
    }

    /** A cached Android-TTS clip, named from the literal components of its content key. */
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

    /** The public Music collection as a list; it answers with MORE than it was asked for. */
    private static final class FakeMusic implements ProjectAudioCleanup.PublicMusic
    {
        final List<PublicAudio> files = new ArrayList<>();
        final List<String> asked = new ArrayList<>();
        final Set<Long> notOwned = new HashSet<>();
        final Set<Long> alreadyGone = new HashSet<>();
        boolean listFails;

        void add(long id, String displayName, String relativePath)
        {
            files.add(new PublicAudio(id, displayName, relativePath));
        }

        /** The ids still in the collection, ascending. */
        List<Long> ids()
        {
            Set<Long> ids = new TreeSet<>();
            for (PublicAudio f : files)
            {
                ids.add(f.id);
            }
            return new ArrayList<>(ids);
        }

        @Override
        public synchronized List<PublicAudio> listPublicAudio(String musicSubDir)
        {
            asked.add(musicSubDir);
            if (listFails)
            {
                throw new IllegalStateException("media library unavailable");
            }
            return new ArrayList<>(files);
        }

        @Override
        public synchronized boolean deletePublicAudio(PublicAudio file)
        {
            if (notOwned.contains(file.id))
            {
                throw new SecurityException("not this app's file");
            }
            if (alreadyGone.contains(file.id))
            {
                files.remove(file);
                return false;
            }
            return files.remove(file);
        }
    }
}
