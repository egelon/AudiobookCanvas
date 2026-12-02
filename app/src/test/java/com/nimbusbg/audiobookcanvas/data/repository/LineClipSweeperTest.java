package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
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
import java.util.EnumSet;
import java.util.List;

/**
 * {@link LineClipSweeper} over an in-memory Room database and a real folder: the clip folder is
 * shared by every project imported under the same audiobook name, so a sweep may only remove a
 * clip that NO project still needs. Expected clip names are built from literal key components
 * ({@link AudioFileNames#clipFileName}), never from the sweeper's own key builder.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class LineClipSweeperTest
{
    private static final String ON_DEVICE = "ON_DEVICE";
    private static final String EN = "en_US";
    private static final String BG = "bg_BG";
    private static final LineClipSweeper.LiveModes ANDROID_ONLY =
            (projectId, bookLang) -> EnumSet.of(VoiceMode.ON_DEVICE);

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private AudiobookProjectDatabase db;
    /** The one clip folder both books share (same audiobook name). */
    private File folder;
    private int dune;
    private int emma;

    @Before
    public void setUp() throws IOException
    {
        Context context = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(context, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        folder = tmp.newFolder("New Audiobook");
        dune = project(EN);
        emma = project(EN);
        character(dune, "Paul", "voice-paul");
        character(emma, "Emma", "voice-emma");
    }

    @After
    public void tearDown()
    {
        db.close();
    }

    // ---- the bug: one project's job swept the other projects' clips ----------------------------

    @Test
    public void aJobInOneProjectKeepsTheOtherProjectsClips() throws IOException
    {
        line(dune, "Paul", "I must not fear.", 0, 10);
        line(emma, "Emma", "Handsome, clever and rich.", 0, 10);
        File dunes = clip(ON_DEVICE, "voice-paul", EN, "I must not fear.", null);
        File emmas = clip(ON_DEVICE, "voice-emma", EN, "Handsome, clever and rich.", null);

        int removed = LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY);

        assertTrue("the job's own clip", dunes.exists());
        assertTrue("the other book's clip must survive a job of this book", emmas.exists());
        assertEquals(0, removed);
    }

    @Test
    public void aPremiumStagingFileAKilledDownloadLeft_isRemoved_aLiveOneIsKept() throws IOException
    {
        long hourAndMore = System.currentTimeMillis() - LineClipSweeper.STALE_TEMP_MILLIS - 60_000;
        File oldPremium = new File(folder, "premium-123.tmp");
        File oldSoniox = new File(folder, "soniox-456.tmp");
        File livePremium = new File(folder, "premium-789.tmp");
        File otherTmp = new File(folder, "notes.tmp");
        for (File f : new File[]{oldPremium, oldSoniox, livePremium, otherTmp})
        {
            Files.write(f.toPath(), new byte[]{1, 2, 3});
        }
        assertTrue(oldPremium.setLastModified(hourAndMore));
        assertTrue(oldSoniox.setLastModified(hourAndMore));
        assertTrue(otherTmp.setLastModified(hourAndMore));

        int removed = LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY);

        assertFalse(oldPremium.exists());
        assertFalse(oldSoniox.exists());
        assertTrue("a download may still be writing it", livePremium.exists());
        assertTrue("not a premium staging file", otherTmp.exists());
        assertEquals(2, removed);
    }

    @Test
    public void aClipOnlyAnotherProjectStillNeedsIsKept() throws IOException
    {
        // Both books once had this line in the same voice; this book's line was edited since.
        character(dune, "Narrator", "voice-shared");
        character(emma, "Narrator", "voice-shared");
        line(dune, "Narrator", "Chapter One, revised.", 0, 10);
        line(emma, "Narrator", "Chapter One.", 0, 10);
        File shared = clip(ON_DEVICE, "voice-shared", EN, "Chapter One.", null);

        LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY);

        assertTrue("the other book still speaks this clip", shared.exists());
    }

    @Test
    public void aProjectInAnotherLanguageIsKeyedByItsOwnLanguage() throws IOException
    {
        int pod = project(BG);
        character(pod, "Иван", "voice-ivan");
        line(dune, "Paul", "I must not fear.", 0, 10);
        line(pod, "Иван", "Добър ден.", 0, 10);
        File bulgarian = clip(ON_DEVICE, "voice-ivan", BG, "Добър ден.", null);
        // The same words keyed with the JOB's book language are nobody's clip.
        File wrongLang = clip(ON_DEVICE, "voice-ivan", EN, "Добър ден.", null);

        LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY);

        assertTrue("keyed by its own book's language", bulgarian.exists());
        assertFalse("no project produces this key", wrongLang.exists());
    }

    @Test
    public void eachProjectKeepsItsOwnLiveModes() throws IOException
    {
        character(emma, "Knightley", "alloy");
        line(dune, "Paul", "I must not fear.", 0, 10);
        CharacterLine angry = new CharacterLine(emma, "Knightley", "Badly done, Emma!");
        angry.setStartOffset(0);
        angry.setEndOffset(10);
        angry.setEmotion("angrily");
        db.projectWithTextBlocksDao().setCharacterLines(Collections.singletonList(angry));
        File emmasOpenAi = clip("OPENAI", "alloy", EN, "Badly done, Emma!", "angrily");
        File emmasAndroid = clip(ON_DEVICE, "alloy", EN, "Badly done, Emma!", null);
        List<String> asked = new ArrayList<>();

        LineClipSweeper.sweep(db, folder, dune, (projectId, bookLang) -> {
            asked.add(projectId + ":" + bookLang);
            return projectId == emma ? EnumSet.of(VoiceMode.OPENAI) : EnumSet.of(VoiceMode.ON_DEVICE);
        });

        assertTrue("live under the other book's own mode", emmasOpenAi.exists());
        assertFalse("not a mode the other book keeps live", emmasAndroid.exists());
        assertTrue(asked.toString(), asked.contains(dune + ":" + EN));
        assertTrue(asked.toString(), asked.contains(emma + ":" + EN));
    }

    @Test
    public void anotherProjectsTranslatedClipsStayWarm() throws IOException
    {
        line(dune, "Paul", "I must not fear.", 0, 10);
        CharacterLine original = line(emma, "Emma", "Good morning.", 0, 10);
        db.lineTranslationDao().insert(new LineTranslation(original.getId(), BG, "Добро утро."));
        File translated = clip(ON_DEVICE, "voice-emma", BG, "Добро утро.", null);

        LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY);

        assertTrue("the other book's translated clip", translated.exists());
    }

    @Test
    public void anotherProjectsNarratorFollowsItsOwnScenesPov() throws IOException
    {
        line(dune, "Paul", "I must not fear.", 0, 10);
        character(emma, "Narrator", "voice-narrator");
        long source = db.bookSourceDao().insert(new BookSource(emma, "book.txt", 100, "UTF-8", new Date()));
        Scene firstPerson = new Scene(emma, (int) source, 0, 50);
        firstPerson.setPovCharacterName("Emma");
        db.sceneDao().insert(firstPerson);
        line(emma, "Narrator", "I walked to Highbury.", 10, 20);
        File inEmmasVoice = clip(ON_DEVICE, "voice-emma", EN, "I walked to Highbury.", null);
        File inNarratorsVoice = clip(ON_DEVICE, "voice-narrator", EN, "I walked to Highbury.", null);

        LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY);

        assertTrue("first-person narration is spoken by the scene's POV character", inEmmasVoice.exists());
        assertFalse(inNarratorsVoice.exists());
    }

    @Test
    public void withNoProjectToStartWith_everyProjectsClipsAreKept() throws IOException
    {
        line(dune, "Paul", "I must not fear.", 0, 10);
        line(emma, "Emma", "Handsome, clever and rich.", 0, 10);
        File dunes = clip(ON_DEVICE, "voice-paul", EN, "I must not fear.", null);
        File emmas = clip(ON_DEVICE, "voice-emma", EN, "Handsome, clever and rich.", null);
        File orphan = clip(ON_DEVICE, "voice-paul", EN, "A line nobody has any more.", null);

        int removed = LineClipSweeper.sweep(db, folder, LineClipSweeper.NO_PROJECT, ANDROID_ONLY);

        assertTrue(dunes.exists());
        assertTrue(emmas.exists());
        assertFalse(orphan.exists());
        assertEquals(1, removed);
    }

    @Test
    public void aDeletedProjectsClipsGo_exceptThoseAnotherProjectNeeds() throws IOException
    {
        character(dune, "Narrator", "voice-shared");
        character(emma, "Narrator", "voice-shared");
        line(dune, "Paul", "I must not fear.", 0, 10);
        line(dune, "Narrator", "Chapter One.", 10, 20);
        line(emma, "Narrator", "Chapter One.", 0, 10);
        File dunesOwn = clip(ON_DEVICE, "voice-paul", EN, "I must not fear.", null);
        File shared = clip(ON_DEVICE, "voice-shared", EN, "Chapter One.", null);
        db.projectWithMetadataDao().deleteProjectWithMetadataById(dune);

        LineClipSweeper.sweep(db, folder, LineClipSweeper.NO_PROJECT, ANDROID_ONLY);

        assertFalse("only the deleted book spoke it", dunesOwn.exists());
        assertTrue("the remaining book still speaks it", shared.exists());
    }

    // ---- cost: the sweep runs before every scene job --------------------------------------------

    @Test
    public void aFolderWithoutOrphansReadsOnlyUntilEveryClipIsClaimed() throws IOException
    {
        line(dune, "Paul", "I must not fear.", 0, 10);
        line(emma, "Emma", "Handsome, clever and rich.", 0, 10);
        clip(ON_DEVICE, "voice-emma", EN, "Handsome, clever and rich.", null);
        List<Integer> read = new ArrayList<>();

        LineClipSweeper.sweep(db, folder, emma, (projectId, bookLang) -> {
            read.add(projectId);
            return EnumSet.of(VoiceMode.ON_DEVICE);
        });

        assertEquals("the job's own project claims the only clip: no other project is read",
                Collections.singletonList(emma), read);
    }

    @Test
    public void aFolderWithNoClipsReadsNoProject() throws IOException
    {
        line(dune, "Paul", "I must not fear.", 0, 10);
        file(AudioFileNames.scenePageFileName(dune, 5));
        List<Integer> read = new ArrayList<>();

        LineClipSweeper.sweep(db, folder, dune, (projectId, bookLang) -> {
            read.add(projectId);
            return EnumSet.of(VoiceMode.ON_DEVICE);
        });

        assertTrue(read.toString(), read.isEmpty());
    }

    // ---- what the sweep always did, and must keep doing ----------------------------------------

    @Test
    public void orphansLegacyClipsAndTheMarkerGo_pagesAndOtherFilesStay() throws IOException
    {
        line(dune, "Paul", "I must not fear.", 0, 10);
        File live = clip(ON_DEVICE, "voice-paul", EN, "I must not fear.", null);
        File otherVoice = clip(ON_DEVICE, "voice-old", EN, "I must not fear.", null);
        File otherEngine = clip("OPENAI", "voice-paul", EN, "I must not fear.", null);
        File legacy = file("textBlock_3_Line_7.mp3");
        File marker = file(VoicePreferences.CLIP_CACHE_MODE_MARKER);
        File page = file(AudioFileNames.scenePageFileName(dune, 5));
        File translatedPage = file(AudioFileNames.scenePageFileName(dune, 5, BG));
        File stranger = file("notes.txt");

        int removed = LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY);

        assertTrue(live.exists());
        assertFalse("a voice no line resolves to any more", otherVoice.exists());
        assertFalse("an engine that is not live", otherEngine.exists());
        assertFalse(legacy.exists());
        assertFalse(marker.exists());
        assertTrue("scene pages are never touched", page.exists());
        assertTrue(translatedPage.exists());
        assertTrue(stranger.exists());
        assertEquals(4, removed);
    }

    @Test
    public void aMissingOrEmptyFolderIsNothingToSweep()
    {
        assertEquals(0, LineClipSweeper.sweep(db, folder, dune, ANDROID_ONLY));
        assertEquals(0, LineClipSweeper.sweep(db, new File(folder, "absent"), dune, ANDROID_ONLY));
    }

    // ---- fixtures ------------------------------------------------------------------------------

    private int project(String lang)
    {
        long rowId = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", "New Audiobook", new Date(), new Date()));
        int id = db.projectWithMetadataDao().getProjectIdByRowId(rowId);
        db.projectWithMetadataDao().insertAudiobookData(new AudiobookData(id, "Book", "Author", lang, ""));
        return id;
    }

    private void character(int projectId, String name, String voice)
    {
        db.projectWithTextBlocksDao().insertCharacter(new StoryCharacter(name, "unknown", voice, projectId));
    }

    private CharacterLine line(int projectId, String speaker, String text, long start, long end)
    {
        CharacterLine line = new CharacterLine(projectId, speaker, text);
        line.setStartOffset(start);
        line.setEndOffset(end);
        long id = db.projectWithTextBlocksDao().setCharacterLines(Collections.singletonList(line)).get(0);
        line.setId((int) id);
        return line;
    }

    /** A cached clip, named from the literal components of its content key. */
    private File clip(String modeKey, String voice, String lang, String text, String instructions)
            throws IOException
    {
        return file(AudioFileNames.clipFileName(modeKey, voice, lang, text, instructions));
    }

    private File file(String name) throws IOException
    {
        File f = new File(folder, name);
        Files.write(f.toPath(), "audio".getBytes(StandardCharsets.UTF_8));
        return f;
    }
}
