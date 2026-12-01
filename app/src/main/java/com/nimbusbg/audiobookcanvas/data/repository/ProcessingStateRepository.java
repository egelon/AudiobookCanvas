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
 * from {@link AudiobookProjectDatabase#getInstance(android.content.Context)}. Both the read
 * and the write are synchronous: the callers ({@code ProcessTextFileViewModel}'s chunk
 * driver) are already on {@link AudiobookProjectDatabase#databaseWriteExecutor}, and the
 * automatic-audio gate must read a chunk's cursor right after it is written.
 *
 * <p>The row is shared with {@code TranslationRepository} (the translation glossary). Each of
 * the two writes only its own columns; see {@link ProjectProcessingStateDao}.</p>
 */
public class ProcessingStateRepository {

    private final ProjectProcessingStateDao projectProcessingStateDao;

    public ProcessingStateRepository(Application application) {
        this(AudiobookProjectDatabase.getInstance(application));
    }

    /** Over a given database (tests: an in-memory one). */
    ProcessingStateRepository(AudiobookProjectDatabase database) {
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
     * Synchronous save of the carry-forward state after chunk {@code lastProcessedChunkIndex};
     * it is stored when this returns. Must be called off the main thread (the caller is already
     * on the DB write executor).
     *
     * <p>Writes ONLY the carry-forward columns (open scene, genre label / confidence /
     * reasoning, chunk cursor, {@code updated_at}), creating the row when there is none. The
     * row's {@code translation_glossary_json} belongs to the scene jobs
     * ({@code TranslationRepository}) and is never touched here: a whole-row REPLACE built from
     * the chunk driver's mirror wiped the glossary after every chunk.</p>
     */
    public void saveCarryStateSync(int projectId, String openSceneJson, String genreLabel,
                                   double genreConfidence, String genreReasoning,
                                   int lastProcessedChunkIndex) {
        projectProcessingStateDao.saveCarryState(projectId, openSceneJson, genreLabel,
                genreConfidence, genreReasoning, lastProcessedChunkIndex,
                System.currentTimeMillis());
    }
}
