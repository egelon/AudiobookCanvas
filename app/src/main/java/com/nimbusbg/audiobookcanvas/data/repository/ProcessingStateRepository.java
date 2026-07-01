package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectProcessingStateDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;

/**
 * Thin repository over the persisted per-project carry-forward
 * {@link ProjectProcessingState} (open scene, detected genre, resumable
 * {@code last_processed_chunk_index} cursor).
 *
 * <p>Follows the repository convention (cf. {@code SceneRepository}): DAOs are obtained
 * from {@link AudiobookProjectDatabase#getInstance(android.content.Context)} and writes
 * run on {@link AudiobookProjectDatabase#databaseWriteExecutor}. The read here is
 * synchronous because the only caller is already on a background thread.
 */
public class ProcessingStateRepository {

    private final ProjectProcessingStateDao projectProcessingStateDao;

    public ProcessingStateRepository(Application application) {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        projectProcessingStateDao = database.projectProcessingStateDao();
    }

    /**
     * Synchronous read of the carry-forward state for {@code projectId}, or {@code null}
     * if none has been persisted yet. Must be called off the main thread — the caller is
     * already on a background thread.
     */
    public ProjectProcessingState getByProjectIdSync(int projectId) {
        return projectProcessingStateDao.getByProjectId(projectId);
    }

    /**
     * Upsert the carry-forward {@code state} on the DB write executor. {@code BaseDao.insert}
     * is {@code OnConflictStrategy.REPLACE}, so this inserts a fresh row or replaces the
     * existing one keyed on the {@code project_id} primary key.
     */
    public void save(ProjectProcessingState state) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() ->
                projectProcessingStateDao.insert(state));
    }
}
