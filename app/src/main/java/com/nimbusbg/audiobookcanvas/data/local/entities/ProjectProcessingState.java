package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.PrimaryKey;

import java.io.Serializable;

/**
 * Per-project soundscape/processing scratch state: the currently-open scene (as JSON),
 * the detected genre (label + confidence + reasoning) and a resumable
 * {@code last_processed_chunk_index} cursor. Keyed 1:1 to its {@link AudiobookProject}
 * via {@code project_id} (CASCADE delete).
 *
 * {@code genreConfidence} and {@code lastProcessedChunkIndex} rely on {@code defaultValue}
 * for fresh rows; {@code lastProcessedChunkIndex} also carries a {@code -1} field
 * initializer. {@code updatedAt} is NULLABLE (boxed {@link Long}).
 */
@Entity(tableName = "projectProcessingState",
        foreignKeys = @ForeignKey(entity = AudiobookProject.class,
                parentColumns = "id",
                childColumns = "project_id",
                onDelete = ForeignKey.CASCADE))
public class ProjectProcessingState implements Serializable {

    @PrimaryKey
    @ColumnInfo(name = "project_id")
    private int projectId;

    @ColumnInfo(name = "open_scene_json")
    private String openSceneJson;

    @ColumnInfo(name = "genre_label")
    private String genreLabel;

    @ColumnInfo(name = "genre_confidence", defaultValue = "0")
    private double genreConfidence;

    @ColumnInfo(name = "genre_reasoning")
    private String genreReasoning;

    @ColumnInfo(name = "last_processed_chunk_index", defaultValue = "-1")
    private int lastProcessedChunkIndex = -1;

    // NULLABLE: epoch-millis timestamp of the last update.
    @ColumnInfo(name = "updated_at")
    private Long updatedAt;

    // NULLABLE: per-language translation glossary (character-name renderings, recurring
    // terms) carried forward scene-to-scene, as JSON — the same carry-forward pattern as
    // the genre reasoning above. See the 2026-07-04 scene-anchored plan, amendment D.
    @ColumnInfo(name = "translation_glossary_json")
    private String translationGlossaryJson;

    public ProjectProcessingState(int projectId) {
        this.projectId = projectId;
    }

    public int getProjectId() {
        return projectId;
    }

    public void setProjectId(int projectId) {
        this.projectId = projectId;
    }

    public String getOpenSceneJson() {
        return openSceneJson;
    }

    public void setOpenSceneJson(String openSceneJson) {
        this.openSceneJson = openSceneJson;
    }

    public String getGenreLabel() {
        return genreLabel;
    }

    public void setGenreLabel(String genreLabel) {
        this.genreLabel = genreLabel;
    }

    public double getGenreConfidence() {
        return genreConfidence;
    }

    public void setGenreConfidence(double genreConfidence) {
        this.genreConfidence = genreConfidence;
    }

    public String getGenreReasoning() {
        return genreReasoning;
    }

    public void setGenreReasoning(String genreReasoning) {
        this.genreReasoning = genreReasoning;
    }

    public int getLastProcessedChunkIndex() {
        return lastProcessedChunkIndex;
    }

    public void setLastProcessedChunkIndex(int lastProcessedChunkIndex) {
        this.lastProcessedChunkIndex = lastProcessedChunkIndex;
    }

    public Long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Long updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getTranslationGlossaryJson() {
        return translationGlossaryJson;
    }

    public void setTranslationGlossaryJson(String translationGlossaryJson) {
        this.translationGlossaryJson = translationGlossaryJson;
    }
}
