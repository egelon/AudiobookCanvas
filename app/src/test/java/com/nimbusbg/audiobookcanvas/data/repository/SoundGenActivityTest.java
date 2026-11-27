package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import android.content.Context;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.soundgen.Sa3Engine;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Date;

/**
 * What the generator card and the notification rely on in the data layer: a failure is taken down
 * with the job that posted it and never takes another scene's status with it
 * ({@link SoundGenActivity#clearFailed}), the "n of m" a state gives
 * ({@link SoundGenActivity.State#soundNumber}), and the scene number the list shows
 * ({@code SceneDao.countScenesUpTo}).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SoundGenActivityTest
{
    @After
    public void resetTheGenerator()
    {
        SoundGenActivity.idle();
    }

    // ---- clearFailed ---------------------------------------------------------------------------

    @Test
    public void clearFailed_takesDownTheFailureOfThatScene()
    {
        SoundGenActivity.failed(7, "no sounds");

        SoundGenActivity.clearFailed(7);

        assertEquals(SoundGenActivity.Phase.IDLE, SoundGenActivity.current().phase);
    }

    @Test
    public void clearFailed_leavesAnotherScenesFailure()
    {
        SoundGenActivity.failed(7, "no sounds");

        SoundGenActivity.clearFailed(8);

        assertEquals(SoundGenActivity.Phase.FAILED, SoundGenActivity.current().phase);
        assertEquals(7, SoundGenActivity.current().sceneId);
    }

    /** The scene's own later batch, or another scene's, posted since: the job's end wipes nothing. */
    @Test
    public void clearFailed_leavesEveryStatusThatIsNotAFailure()
    {
        SoundGenActivity.generating(7, "'desert' bed (intense)", Sa3Engine.Stage.DIFFUSION, 0, 2, 1, 8, 0);
        SoundGenActivity.clearFailed(7);
        assertEquals(SoundGenActivity.Phase.GENERATING, SoundGenActivity.current().phase);

        SoundGenActivity.waiting(7, BigModelGate.WaitReason.VOICE_ENGINE);
        SoundGenActivity.clearFailed(7);
        assertEquals(SoundGenActivity.Phase.WAITING, SoundGenActivity.current().phase);

        SoundGenActivity.loading(7, 2);
        SoundGenActivity.clearFailed(7);
        assertEquals(SoundGenActivity.Phase.LOADING, SoundGenActivity.current().phase);
    }

    // ---- soundNumber ---------------------------------------------------------------------------

    @Test
    public void soundNumber_isTheSceneCaptionsCount_andZeroOutsideGenerating()
    {
        SoundGenActivity.generating(7, "x", Sa3Engine.Stage.TEXT, 2, 4, 0, 0, 0);
        assertEquals(1, SoundGenActivity.current().soundNumber());
        SoundGenActivity.generating(7, "x", Sa3Engine.Stage.DIFFUSION, 1, 4, 5, 8, 0);
        assertEquals(2, SoundGenActivity.current().soundNumber());
        SoundGenActivity.generating(7, "x", Sa3Engine.Stage.DECODE, 0, 4, 0, 0, 0);
        assertEquals(4, SoundGenActivity.current().soundNumber());

        SoundGenActivity.loading(7, 4);
        assertEquals(0, SoundGenActivity.current().soundNumber());
        SoundGenActivity.idle();
        assertEquals(0, SoundGenActivity.current().soundNumber());
    }

    // ---- the scene number ----------------------------------------------------------------------

    /** Row numbers follow book order (start_offset) within ONE project, whatever the ids are. */
    @Test
    public void countScenesUpTo_isTheScenesRowNumberInItsOwnBook()
    {
        Context context = ApplicationProvider.getApplicationContext();
        AudiobookProjectDatabase db = Room.inMemoryDatabaseBuilder(context, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        try
        {
            int book = newProject(db, "1");
            int otherBook = newProject(db, "2");
            int source = (int) db.bookSourceDao().insert(new BookSource(book, "a.txt", 900, "UTF-8", new Date()));
            int otherSource = (int) db.bookSourceDao().insert(
                    new BookSource(otherBook, "b.txt", 900, "UTF-8", new Date()));
            // Inserted out of book order, with another book's scenes in between.
            db.sceneDao().insert(new Scene(book, source, 600, 900));
            db.sceneDao().insert(new Scene(otherBook, otherSource, 0, 50));
            db.sceneDao().insert(new Scene(book, source, 0, 300));
            db.sceneDao().insert(new Scene(otherBook, otherSource, 50, 400));
            db.sceneDao().insert(new Scene(book, source, 300, 600));

            assertEquals(1, db.sceneDao().countScenesUpTo(book, 0));
            assertEquals(2, db.sceneDao().countScenesUpTo(book, 300));
            assertEquals(3, db.sceneDao().countScenesUpTo(book, 600));
            assertEquals(2, db.sceneDao().countScenesUpTo(otherBook, 50));
        }
        finally
        {
            db.close();
        }
    }

    private static int newProject(AudiobookProjectDatabase db, String uid)
    {
        long rowId = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                uid, false, 0, "Book " + uid, "in.txt", "out.xml", "book" + uid, new Date(), new Date()));
        return db.projectWithMetadataDao().getProjectIdByRowId(rowId);
    }
}
