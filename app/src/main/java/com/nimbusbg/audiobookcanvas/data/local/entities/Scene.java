package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;

/**
 * A scene is a byte-offset span into the immutable per-project source file, tagged
 * with a mood (valence/arousal + atmosphere families + intensity level). Created by
 * the scene-analysis tasks (Phase B). Offsets are UTF-8 BYTE offsets, consistent with
 * {@code textBlock.start_offset}/{@code end_offset} and {@code BookSourceRepository.readSpan}.
 *
 * Column order / types / NOT NULL / defaults / FKs mirror {@code MIGRATION_6_7} so
 * Room's exported v7 schema and runtime identity check match byte-for-byte.
 */
@Entity(tableName = "scene",
        foreignKeys = {
                @ForeignKey(entity = AudiobookProject.class,
                        parentColumns = "id",
                        childColumns = "project_id",
                        onDelete = ForeignKey.CASCADE),
                @ForeignKey(entity = BookSource.class,
                        parentColumns = "id",
                        childColumns = "book_source_id",
                        onDelete = ForeignKey.CASCADE)},
        indices = {
                @Index(value = "project_id", name = "index_scene_project_id"),
                @Index(value = "book_source_id", name = "index_scene_book_source_id")})
public class Scene implements Serializable {

    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @ColumnInfo(name = "project_id")
    private int projectId;

    @ColumnInfo(name = "book_source_id")
    private int bookSourceId;

    @ColumnInfo(name = "start_offset")
    private long startOffset;

    @ColumnInfo(name = "end_offset")
    private long endOffset;

    @ColumnInfo(name = "scene_uid")
    private String sceneUid;

    @ColumnInfo(name = "description")
    private String description;

    @ColumnInfo(name = "sound_cues_json")
    private String soundCuesJson;

    @ColumnInfo(name = "primary_atmosphere")
    private String primaryAtmosphere;

    @ColumnInfo(name = "secondary_atmosphere")
    private String secondaryAtmosphere;

    @ColumnInfo(name = "valence", defaultValue = "0")
    private double valence;

    @ColumnInfo(name = "arousal", defaultValue = "0")
    private double arousal;

    @ColumnInfo(name = "intensity_level", defaultValue = "1")
    private int intensityLevel;

    @ColumnInfo(name = "analysis_source")
    private String analysisSource;

    @NonNull
    @ColumnInfo(name = "state", defaultValue = "DETECTED")
    private String state = "DETECTED";

    // NULLABLE: canonical name of this scene's first-person POV character, emitted by
    // scene_breakdown. Null = third-person narration for this scene. At synthesis time the
    // Narrator voice redirects to this character's voice (dynamic per-scene redirect —
    // see the 2026-07-04 scene-anchored plan, amendment C).
    @ColumnInfo(name = "pov_character_name")
    private String povCharacterName;

    // NULLABLE (v15): why this scene's last premium job baked no page, in words ("ElevenLabs:
    // out of credits"). Set and cleared by SceneAudioOrchestrator through SceneDao.setLastError
    // (set by a premium failure, cleared when a page is published); the scene list shows it.
    // Whole-row writes (SceneRepository.tileScenesSync) carry it back as they read it.
    @Nullable
    @ColumnInfo(name = "last_error")
    private String lastError;

    public Scene(int projectId, int bookSourceId, long startOffset, long endOffset) {
        this.projectId = projectId;
        this.bookSourceId = bookSourceId;
        this.startOffset = startOffset;
        this.endOffset = endOffset;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getProjectId() {
        return projectId;
    }

    public void setProjectId(int projectId) {
        this.projectId = projectId;
    }

    public int getBookSourceId() {
        return bookSourceId;
    }

    public void setBookSourceId(int bookSourceId) {
        this.bookSourceId = bookSourceId;
    }

    public long getStartOffset() {
        return startOffset;
    }

    public void setStartOffset(long startOffset) {
        this.startOffset = startOffset;
    }

    public long getEndOffset() {
        return endOffset;
    }

    public void setEndOffset(long endOffset) {
        this.endOffset = endOffset;
    }

    public String getSceneUid() {
        return sceneUid;
    }

    public void setSceneUid(String sceneUid) {
        this.sceneUid = sceneUid;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getSoundCuesJson() {
        return soundCuesJson;
    }

    public void setSoundCuesJson(String soundCuesJson) {
        this.soundCuesJson = soundCuesJson;
    }

    public String getPrimaryAtmosphere() {
        return primaryAtmosphere;
    }

    public void setPrimaryAtmosphere(String primaryAtmosphere) {
        this.primaryAtmosphere = primaryAtmosphere;
    }

    public String getSecondaryAtmosphere() {
        return secondaryAtmosphere;
    }

    public void setSecondaryAtmosphere(String secondaryAtmosphere) {
        this.secondaryAtmosphere = secondaryAtmosphere;
    }

    public double getValence() {
        return valence;
    }

    public void setValence(double valence) {
        this.valence = valence;
    }

    public double getArousal() {
        return arousal;
    }

    public void setArousal(double arousal) {
        this.arousal = arousal;
    }

    public int getIntensityLevel() {
        return intensityLevel;
    }

    public void setIntensityLevel(int intensityLevel) {
        this.intensityLevel = intensityLevel;
    }

    public String getAnalysisSource() {
        return analysisSource;
    }

    public void setAnalysisSource(String analysisSource) {
        this.analysisSource = analysisSource;
    }

    @NonNull
    public String getState() {
        return state;
    }

    public void setState(@NonNull String state) {
        this.state = state;
    }

    public String getPovCharacterName() {
        return povCharacterName;
    }

    public void setPovCharacterName(String povCharacterName) {
        this.povCharacterName = povCharacterName;
    }

    @Nullable
    public String getLastError() {
        return lastError;
    }

    public void setLastError(@Nullable String lastError) {
        this.lastError = lastError;
    }
}
