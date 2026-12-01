package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.MediaStore;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.repository.ProjectAudioCleanup.PublicAudio;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link MediaStorageRepository}'s side of {@link ProjectAudioCleanup.PublicMusic}: what it asks
 * the media library and how it reads the answer, against a stand-in provider registered for the
 * media authority. It does NOT show what the real MediaStore does (ownership, numbered names,
 * stored paths): that needs a device.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PublicMusicMediaStoreTest
{
    private FakeMediaProvider provider;
    private MediaStorageRepository repository;

    @Before
    public void setUp()
    {
        provider = Robolectric.buildContentProvider(FakeMediaProvider.class)
                .create(MediaStore.AUTHORITY).get();
        repository = new MediaStorageRepository((Application) ApplicationProvider.getApplicationContext());
    }

    @Test
    public void musicSubDir_isWhereThePagesAreCopied()
    {
        assertEquals("AudiobookCanvas/New Audiobook", MediaStorageRepository.musicSubDir("New Audiobook"));
    }

    @Test
    public void listing_asksTheAudioCollectionForTheFolder_andReadsEachRow()
    {
        provider.rows.add(new Object[]{41L, "baked_13_scene_499.mp3", "Music/AudiobookCanvas/New Audiobook/"});
        provider.rows.add(new Object[]{42L, "baked_13_scene_499 (1).mp3", "Music/AudiobookCanvas/New Audiobook/"});

        List<PublicAudio> listed = repository.listPublicAudio("AudiobookCanvas/New Audiobook");

        assertEquals(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, provider.queried);
        assertEquals(MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", provider.selection);
        assertEquals("Music/AudiobookCanvas/New Audiobook%", provider.selectionArgs[0]);
        assertEquals(2, listed.size());
        assertEquals(41L, listed.get(0).id);
        assertEquals("baked_13_scene_499.mp3", listed.get(0).displayName);
        assertEquals("Music/AudiobookCanvas/New Audiobook/", listed.get(0).relativePath);
        assertEquals(42L, listed.get(1).id);
        assertEquals("baked_13_scene_499 (1).mp3", listed.get(1).displayName);
    }

    @Test
    public void deleting_removesThatRowThroughTheLibrary()
    {
        PublicAudio file = new PublicAudio(41L, "baked_13_scene_499.mp3", "Music/AudiobookCanvas/New Audiobook/");

        assertTrue(repository.deletePublicAudio(file));

        assertEquals(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 41L),
                provider.deleted.get(0));
    }

    @Test
    public void deletingAFileThatIsGone_isFalse()
    {
        provider.deleteResult = 0;

        assertFalse(repository.deletePublicAudio(new PublicAudio(41L, "x.mp3", "Music/")));
    }

    @Test
    public void deletingAnotherAppsFile_throwsForTheCallerToCatch()
    {
        provider.refuse = true;
        try
        {
            repository.deletePublicAudio(new PublicAudio(41L, "x.mp3", "Music/"));
            fail("expected the library's SecurityException");
        }
        catch (SecurityException expected)
        {
            // ProjectAudioCleanup catches it per file (ProjectDeleteCleanupTest).
        }
    }

    /** Answers every query with {@link #rows} and records what it was asked. */
    public static final class FakeMediaProvider extends ContentProvider
    {
        final List<Object[]> rows = new ArrayList<>();
        final List<Uri> deleted = new ArrayList<>();
        Uri queried;
        String selection;
        String[] selectionArgs;
        int deleteResult = 1;
        boolean refuse;

        @Override
        public boolean onCreate()
        {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                            String sortOrder)
        {
            this.queried = uri;
            this.selection = selection;
            this.selectionArgs = selectionArgs;
            // The columns in the library's names, in the order the caller asked for them.
            MatrixCursor cursor = new MatrixCursor(projection);
            for (Object[] row : rows)
            {
                MatrixCursor.RowBuilder b = cursor.newRow();
                b.add(MediaStore.MediaColumns._ID, row[0]);
                b.add(MediaStore.MediaColumns.DISPLAY_NAME, row[1]);
                b.add(MediaStore.MediaColumns.RELATIVE_PATH, row[2]);
            }
            return cursor;
        }

        @Override
        public int delete(Uri uri, String selection, String[] selectionArgs)
        {
            if (refuse)
            {
                throw new SecurityException("no access to " + uri);
            }
            deleted.add(uri);
            return deleteResult;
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
        public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs)
        {
            return 0;
        }
    }
}
