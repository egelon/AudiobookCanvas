package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.util.ProjectDeleteSummary;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What the delete dialog is told about the projects it is about to delete
 * ({@link AudiobookRepository#loadProjectDeleteSummaries}), over an in-memory database and a
 * document provider that knows one book file.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ProjectDeleteSummariesTest
{
    private static final String AUTHORITY = "books.test";
    /** A document the provider answers for. */
    private static final String KNOWN_BOOK = "content://" + AUTHORITY + "/document/41";
    /** A document nobody answers for (its provider is gone, or the read grant is). */
    private static final String LOST_BOOK = "content://nobody.test/document/primary%3ABooks%2Femma.txt";

    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private AudiobookProjectDatabase db;
    private AudiobookRepository repository;

    @Before
    public void setUp()
    {
        Application app = ApplicationProvider.getApplicationContext();
        Robolectric.buildContentProvider(OneBookProvider.class).create(AUTHORITY);
        db = Room.inMemoryDatabaseBuilder(app, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        repository = new AudiobookRepository(app, db, null);
    }

    @After
    public void tearDown()
    {
        db.close();
    }

    @Test
    public void aProjectIsSummedUpByItsNames_itsBookFileName_andItsSceneCount()
    {
        project(7, "New Project", KNOWN_BOOK);
        scenes(7, 3);
        project(8, "New Project", KNOWN_BOOK);
        scenes(8, 1);

        ProjectDeleteSummary summary = load(7).get(0);

        assertEquals(7, summary.projectId);
        assertEquals("the title its shelf card shows", "Book of 7", summary.bookTitle);
        assertEquals("New Project", summary.projectName);
        assertEquals("dune.epub", summary.sourceFileName);
        assertEquals("only its own scenes", 3, summary.sceneCount);
    }

    /** A project row without its book data (never written by the app, but nothing forbids it). */
    @Test
    public void aProjectWithoutBookData_hasNoTitle()
    {
        AudiobookProject project = new AudiobookProject(
                "1", false, 0, "Bare", KNOWN_BOOK, "out.xml", "New Audiobook", new Date(), new Date());
        project.setId(7);
        db.projectWithMetadataDao().insertProject(project);

        ProjectDeleteSummary summary = load(7).get(0);

        assertEquals("", summary.bookTitle);
        assertEquals("Bare", summary.projectName);
    }

    @Test
    public void aProjectWithoutScenes_countsNone()
    {
        project(7, "Dune", KNOWN_BOOK);

        assertEquals(0, load(7).get(0).sceneCount);
    }

    @Test
    public void theSummariesComeInTheOrderAsked_withoutTheProjectsThatAreGone()
    {
        project(3, "Three", KNOWN_BOOK);
        project(5, "Five", KNOWN_BOOK);
        project(9, "Nine", KNOWN_BOOK);

        List<ProjectDeleteSummary> summaries = load(9, 4, 3, 5);

        assertEquals(3, summaries.size());
        assertEquals("Nine", summaries.get(0).projectName);
        assertEquals("Three", summaries.get(1).projectName);
        assertEquals("Five", summaries.get(2).projectName);
    }

    @Test
    public void aProjectWithoutABookFile_hasNoFileName()
    {
        project(7, "Dune", "");

        assertEquals("", load(7).get(0).sourceFileName);
    }

    /** As the project screen's file row: the last part of the address when nobody answers for it. */
    @Test
    public void aBookFileNobodyAnswersFor_isNamedByTheLastPartOfItsAddress()
    {
        project(7, "Emma", LOST_BOOK);

        assertEquals("primary:Books/emma.txt", load(7).get(0).sourceFileName);
    }

    /** A raw {@code content://} address must never be shown in the dialog. */
    @Test
    public void aBookFileWithNoNameAtAll_hasNoFileName()
    {
        project(7, "Emma", "content://nobody.test");
        project(8, "Emma", "not a uri at all");

        assertEquals("", load(7).get(0).sourceFileName);
        assertEquals("", load(8).get(0).sourceFileName);
    }

    @Test
    public void theReadRunsOffTheCallersThread()
    {
        project(7, "Dune", KNOWN_BOOK);
        AtomicReference<Thread> reader = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        repository.loadProjectDeleteSummaries(Collections.singletonList(7), summaries -> {
            reader.set(Thread.currentThread());
            done.countDown();
        });
        await(done);

        assertNotSame(Thread.currentThread(), reader.get());
    }

    // ---- helpers -------------------------------------------------------------------------------

    private List<ProjectDeleteSummary> load(Integer... ids)
    {
        AtomicReference<List<ProjectDeleteSummary>> loaded = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        repository.loadProjectDeleteSummaries(Arrays.asList(ids), summaries -> {
            loaded.set(summaries);
            done.countDown();
        });
        await(done);
        assertNotNull(loaded.get());
        return loaded.get();
    }

    private static void await(CountDownLatch done)
    {
        try
        {
            assertTrue("the summaries are reported", done.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            throw new AssertionError(e);
        }
    }

    private void project(int id, String name, String inputFileUri)
    {
        AudiobookProject project = new AudiobookProject(
                "1", false, 0, name, inputFileUri, "out.xml", "New Audiobook", new Date(), new Date());
        project.setId(id);
        db.projectWithMetadataDao().insertProject(project);
        db.projectWithMetadataDao().insertAudiobookData(new AudiobookData(id, "Book of " + id, "Author", "en_US", ""));
    }

    private void scenes(int projectId, int count)
    {
        int source = (int) db.bookSourceDao().insert(
                new BookSource(projectId, "book.txt", 100L * count, "UTF-8", new Date()));
        for (int i = 0; i < count; i++)
        {
            db.sceneDao().insert(new Scene(projectId, source, 100L * i, 100L * (i + 1)));
        }
    }

    /** Answers every document of its authority with the display name {@code dune.epub}. */
    public static final class OneBookProvider extends ContentProvider
    {
        @Override
        public boolean onCreate()
        {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                            String sortOrder)
        {
            MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME});
            cursor.addRow(new Object[]{"dune.epub"});
            return cursor;
        }

        @Override
        public String getType(Uri uri)
        {
            return null;
        }

        @Override
        public Uri insert(Uri uri, ContentValues values)
        {
            return null;
        }

        @Override
        public int delete(Uri uri, String selection, String[] selectionArgs)
        {
            return 0;
        }

        @Override
        public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs)
        {
            return 0;
        }
    }
}
