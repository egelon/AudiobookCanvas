package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.BookSourceDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithMetadataDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Instrumented-only test for {@code SceneRepository.persistScenes} idempotency
 * (soundscape task 08). Persisting the SAME drafts twice over the same offset window
 * must yield the same scene rows (delete-then-insert), never duplicates.
 *
 * <p>Runs against the real app database singleton (DAO writes go through the static
 * {@code databaseWriteExecutor}); prerequisite {@code audiobookProject} +
 * {@code bookSource} parent rows are created to satisfy the scene FKs, and the
 * project is deleted (CASCADE) in tear-down. Needs a device/emulator.
 */
@RunWith(AndroidJUnit4.class)
public class SceneRepositoryIdempotencyTest {

    private AudiobookProjectDatabase db;
    private SceneDao sceneDao;
    private ProjectWithMetadataDao projectDao;
    private BookSourceDao bookSourceDao;
    private SceneRepository repository;

    private int projectId;
    private int bookSourceId;

    @Before
    public void setUp() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        db = AudiobookProjectDatabase.getInstance(app);
        sceneDao = db.sceneDao();
        projectDao = db.projectWithMetadataDao();
        bookSourceDao = db.bookSourceDao();
        repository = new SceneRepository(app);

        // Create parent rows on the DB executor (FKs: scene.project_id, scene.book_source_id).
        final long[] holder = new long[2];
        runOnDbExecutor(() -> {
            AudiobookProject project = new AudiobookProject(
                    "1", Boolean.FALSE, 0, "scene-idempotency-test",
                    null, null, null, new Date(), new Date());
            long rowId = projectDao.insertProject(project);
            holder[0] = projectDao.getProjectIdByRowId(rowId);
            BookSource source = new BookSource(
                    (int) holder[0], "/dev/null", 1000L, "UTF-8", new Date());
            holder[1] = bookSourceDao.insert(source);
        });
        projectId = (int) holder[0];
        bookSourceId = (int) holder[1];
    }

    @After
    public void tearDown() throws Exception {
        if (projectDao != null && projectId != 0) {
            runOnDbExecutor(() -> projectDao.deleteProjectWithMetadataById(projectId));
        }
    }

    @Test
    public void persistingSameDraftsTwiceDoesNotDuplicate() throws Exception {
        List<SceneDraft> drafts = new ArrayList<>();
        drafts.add(new SceneDraft(0L, 100L, -0.5, 0.9, "a tense fight"));
        drafts.add(new SceneDraft(100L, 250L, 0.6, 0.15, "a quiet morning"));
        drafts.add(new SceneDraft(250L, 400L, 0.7, 0.85, "the victory"));

        persistAndAwait(drafts);
        List<Scene> afterFirst = sceneDao.getScenesByProjectIdSync(projectId);
        assertEquals("first persist inserts all drafts", 3, afterFirst.size());

        persistAndAwait(drafts);
        List<Scene> afterSecond = sceneDao.getScenesByProjectIdSync(projectId);
        assertEquals("re-persisting the same window must not duplicate", 3, afterSecond.size());

        // scene_uid is stamped, lowercase, derived from id + atmosphere families.
        for (Scene s : afterSecond) {
            assertNotNull("scene_uid should be set", s.getSceneUid());
            assertTrue("scene_uid should start with scene_<id>_",
                    s.getSceneUid().startsWith("scene_" + s.getId() + "_"));
            assertEquals("scene_uid should be lowercase",
                    s.getSceneUid().toLowerCase(), s.getSceneUid());
            assertNotNull("primary atmosphere derived", s.getPrimaryAtmosphere());
            assertNotNull("secondary atmosphere derived", s.getSecondaryAtmosphere());
            assertTrue("intensity level in 1..4",
                    s.getIntensityLevel() >= 1 && s.getIntensityLevel() <= 4);
        }
    }

    private void persistAndAwait(List<SceneDraft> drafts) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        repository.persistScenes(projectId, bookSourceId, drafts, "ondevice",
                itemIds -> latch.countDown());
        assertTrue("persistScenes should complete", latch.await(10, TimeUnit.SECONDS));
    }

    private void runOnDbExecutor(Runnable work) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try {
                work.run();
            } finally {
                latch.countDown();
            }
        });
        assertTrue("DB work should complete", latch.await(10, TimeUnit.SECONDS));
    }
}
