package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;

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
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * "Clear audio cache" on a book's setup screen ({@link AudiobookRepository#clearLineClipCache}),
 * over an in-memory database and a real clip folder that two books share (ids 1 and 13, same
 * audiobook name). It clears the OPEN book's voice clips: the clips that book produces and no
 * other book needs. Another book's clips, also one both books speak, stay.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ClearAudioCacheTest
{
    private static final String FOLDER = "New Audiobook";

    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private Application app;
    private AudiobookProjectDatabase db;
    private AudiobookRepository repository;
    private File folder;

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(app, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        repository = new AudiobookRepository(app, db, new NoMusic());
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

    @Test
    public void clearingABooksCacheRemovesTheClipsOnlyThatBookSpeaks() throws IOException
    {
        line(13, "Only project thirteen says this.");
        line(1, "Only project one says this.");
        File own = clip("ON_DEVICE", "voice-thirteen", "Only project thirteen says this.");
        File others = clip("ON_DEVICE", "voice-one", "Only project one says this.");

        clear(13);

        assertFalse("the open book's own clip", own.exists());
        assertTrue("another book's clip in the same folder", others.exists());
    }

    @Test
    public void aClipAnotherBookSpeaksTooIsKept() throws IOException
    {
        character(1, "Narrator", "voice-shared");
        character(13, "Narrator", "voice-shared");
        line(13, "Narrator", "Chapter One.");
        line(1, "Narrator", "Chapter One.");
        File shared = clip("ON_DEVICE", "voice-shared", "Chapter One.");

        clear(13);

        assertTrue("project 1 still speaks it", shared.exists());
    }

    @Test
    public void anotherBooksClipsAreKeptUnderEveryVoiceEngine() throws IOException
    {
        // The other book's lines were voiced with OpenAI earlier: its next job may reuse them,
        // whatever engine is selected while this book's cache is cleared.
        character(1, "Narrator", "alloy");
        line(1, "Narrator", "Chapter One.");
        File othersOpenAi = clip("OPENAI", "alloy", "Chapter One.");

        clear(13);

        assertTrue(othersOpenAi.exists());
    }

    @Test
    public void theBooksOwnClipsGoUnderEveryVoiceEngine() throws IOException
    {
        character(13, "Narrator", "alloy");
        line(13, "Narrator", "Chapter Thirteen.");
        File openAi = clip("OPENAI", "alloy", "Chapter Thirteen.");
        File android = clip("ON_DEVICE", "alloy", "Chapter Thirteen.");

        clear(13);

        assertFalse(openAi.exists());
        assertFalse(android.exists());
    }

    @Test
    public void staleFilesGo_pagesAndTheBookItselfStay() throws IOException
    {
        line(13, "Only project thirteen says this.");
        File orphan = clip("ON_DEVICE", "voice-nobody", "A line no book has any more.");
        File legacy = file("textBlock_4_Line_17.mp3");
        File marker = file(VoicePreferences.CLIP_CACHE_MODE_MARKER);
        File page = file("13_scene_499.mp3");
        File othersPage = file("1_scene_13.mp3");
        File stranger = file("notes.txt");

        clear(13);

        assertFalse("a clip no book produces is stale for all of them", orphan.exists());
        assertFalse("legacy block-named clips always go", legacy.exists());
        assertFalse(marker.exists());
        assertTrue("the baked pages are not the cache", page.exists());
        assertTrue(othersPage.exists());
        assertTrue(stranger.exists());
        assertNotNull("clearing the cache deletes no row", db.textBlockWithDataDao().getProjectByIdSync(13));
        assertEquals(1, db.characterLineDao().getLinesInRangeSync(13, 0, Long.MAX_VALUE).size());
    }

    @Test
    public void aBookInAnotherFolderKeepsItsClips() throws IOException
    {
        project(2, "Another Book");
        File otherFolder = new File(app.getExternalFilesDir(null), "Another Book");
        assertTrue(otherFolder.mkdirs());
        File elsewhere = new File(otherFolder,
                AudioFileNames.clipFileName("ON_DEVICE", "voice-nobody", "en_US", "Anything.", null));
        Files.write(elsewhere.toPath(), "audio".getBytes(StandardCharsets.UTF_8));

        clear(13);

        assertTrue("only the open book's folder is looked at", elsewhere.exists());
    }

    @Test
    public void clearingTheCacheOfABookThatIsGoneStillReports() throws IOException
    {
        File clip = clip("ON_DEVICE", "voice-nobody", "A line no book has any more.");

        clear(99);

        assertTrue("no folder is known for it: nothing is touched", clip.exists());
    }

    // ---- fixtures ------------------------------------------------------------------------------

    private void clear(int projectId)
    {
        CountDownLatch done = new CountDownLatch(1);
        repository.clearLineClipCache(projectId, done::countDown);
        try
        {
            assertTrue("the clear reports back", done.await(30, TimeUnit.SECONDS));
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

    /** A cached clip, named from the literal components of its content key. */
    private File clip(String modeKey, String voice, String text) throws IOException
    {
        return file(AudioFileNames.clipFileName(modeKey, voice, "en_US", text, null));
    }

    private File file(String name) throws IOException
    {
        File f = new File(folder, name);
        Files.write(f.toPath(), "audio".getBytes(StandardCharsets.UTF_8));
        return f;
    }

    /** Clearing the cache never asks the public Music collection for anything. */
    private static final class NoMusic implements ProjectAudioCleanup.PublicMusic
    {
        @Override
        public List<PublicAudio> listPublicAudio(String musicSubDir)
        {
            throw new AssertionError("the public Music folder is not the clip cache");
        }

        @Override
        public boolean deletePublicAudio(PublicAudio file)
        {
            throw new AssertionError("the public Music folder is not the clip cache");
        }
    }
}
