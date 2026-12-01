package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Query;
import androidx.room.Transaction;

import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;

/**
 * The row has TWO writers on different threads: the chunk driver (carry-forward state: open
 * scene, genre, chunk cursor; DB write executor) and the scene jobs (translation glossary; job
 * threads). Each writes ONLY its own columns, through the two transactions below. Never store a
 * whole {@link ProjectProcessingState} here ({@code BaseDao.insert} is a REPLACE): built by one
 * writer, it wipes or puts back an old value of the other's columns.
 */
@Dao
public interface ProjectProcessingStateDao extends BaseDao<ProjectProcessingState> {

    @Query("SELECT * FROM projectProcessingState WHERE project_id = :projectId")
    ProjectProcessingState getByProjectId(int projectId);

    @Query("SELECT translation_glossary_json FROM projectProcessingState WHERE project_id = :projectId")
    String getGlossaryJson(int projectId);

    /** A row of column defaults (no chunk processed, no genre, no glossary) unless one exists. */
    @Query("INSERT OR IGNORE INTO projectProcessingState (project_id) VALUES (:projectId)")
    void insertIfAbsent(int projectId);

    @Query("UPDATE projectProcessingState SET open_scene_json = :openSceneJson, "
            + "genre_label = :genreLabel, genre_confidence = :genreConfidence, "
            + "genre_reasoning = :genreReasoning, "
            + "last_processed_chunk_index = :lastProcessedChunkIndex, updated_at = :updatedAt "
            + "WHERE project_id = :projectId")
    void updateCarryColumns(int projectId, String openSceneJson, String genreLabel,
                            double genreConfidence, String genreReasoning,
                            int lastProcessedChunkIndex, long updatedAt);

    @Query("UPDATE projectProcessingState SET translation_glossary_json = :glossaryJson, "
            + "updated_at = :updatedAt WHERE project_id = :projectId")
    void updateGlossaryColumn(int projectId, String glossaryJson, long updatedAt);

    /** The chunk driver's write: the carry-forward columns only, creating the row if needed. */
    @Transaction
    default void saveCarryState(int projectId, String openSceneJson, String genreLabel,
                                double genreConfidence, String genreReasoning,
                                int lastProcessedChunkIndex, long updatedAt) {
        insertIfAbsent(projectId);
        updateCarryColumns(projectId, openSceneJson, genreLabel, genreConfidence, genreReasoning,
                lastProcessedChunkIndex, updatedAt);
    }

    /** The scene jobs' write: the glossary column only, creating the row if needed. */
    @Transaction
    default void saveGlossary(int projectId, String glossaryJson, long updatedAt) {
        insertIfAbsent(projectId);
        updateGlossaryColumn(projectId, glossaryJson, updatedAt);
    }
}
