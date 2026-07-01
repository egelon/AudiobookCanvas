package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;

/**
 * One entry in the soundscape asset catalog (soundscape Phase C, task 11). A row is
 * either a GLOBAL bundled CC0 asset ({@code project_id == null}) or a per-project
 * GENERATED asset ({@code project_id} set). The {@code effect_key} + {@code category}
 * + {@code intensity_level} + V-A coordinates let the selection step (task 13) pick
 * an asset for a scene's mood.
 *
 * Column order / types / NOT NULL / defaults / FKs mirror {@code MIGRATION_7_8} so
 * Room's exported v8 schema and runtime identity check match byte-for-byte. Note
 * {@code project_id} is NULLABLE (boxed {@link Integer}).
 */
@Entity(tableName = "ambienceAsset",
        foreignKeys = @ForeignKey(entity = AudiobookProject.class,
                parentColumns = "id",
                childColumns = "project_id",
                onDelete = ForeignKey.CASCADE),
        indices = {@Index(value = "project_id", name = "index_ambienceAsset_project_id")})
public class AmbienceAsset implements Serializable {

    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    // NULLABLE: null = global bundled asset; set = generated for that project.
    @ColumnInfo(name = "project_id")
    private Integer projectId;

    @NonNull
    @ColumnInfo(name = "effect_key")
    private String effectKey;

    // "BED" | "ONESHOT" | "MUSIC"
    @NonNull
    @ColumnInfo(name = "category")
    private String category;

    @ColumnInfo(name = "intensity_level", defaultValue = "1")
    private int intensityLevel;

    // For bundled assets, a resource/asset reference; for generated, an absolute file path.
    @NonNull
    @ColumnInfo(name = "file_path")
    private String filePath;

    @ColumnInfo(name = "valence", defaultValue = "0")
    private double valence;

    @ColumnInfo(name = "arousal", defaultValue = "0")
    private double arousal;

    // "BUNDLED" | "GENERATED"
    @NonNull
    @ColumnInfo(name = "source", defaultValue = "BUNDLED")
    private String source = "BUNDLED";

    @ColumnInfo(name = "license")
    private String license;

    // CC0 URL or generation seed/params.
    @ColumnInfo(name = "provenance")
    private String provenance;

    // Owning bundle (logical FK to soundBundle.bundle_id; plain TEXT, no Room @ForeignKey,
    // mirroring the merged_into_id precedent). Existing rows backfill to 'core'.
    @NonNull
    @ColumnInfo(name = "bundle_id", defaultValue = "core")
    private String bundleId = "core";

    // Genre-neutral semantic key the asset realizes (Phase 4 selection bridge). Nullable
    // until normalized from effect_key.
    @ColumnInfo(name = "semantic_key")
    private String semanticKey;

    public AmbienceAsset(Integer projectId, @NonNull String effectKey, @NonNull String category,
                         int intensityLevel, @NonNull String filePath, double valence, double arousal,
                         @NonNull String source, String license, String provenance) {
        this.projectId = projectId;
        this.effectKey = effectKey;
        this.category = category;
        this.intensityLevel = intensityLevel;
        this.filePath = filePath;
        this.valence = valence;
        this.arousal = arousal;
        this.source = source;
        this.license = license;
        this.provenance = provenance;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public Integer getProjectId() {
        return projectId;
    }

    public void setProjectId(Integer projectId) {
        this.projectId = projectId;
    }

    @NonNull
    public String getEffectKey() {
        return effectKey;
    }

    public void setEffectKey(@NonNull String effectKey) {
        this.effectKey = effectKey;
    }

    @NonNull
    public String getCategory() {
        return category;
    }

    public void setCategory(@NonNull String category) {
        this.category = category;
    }

    public int getIntensityLevel() {
        return intensityLevel;
    }

    public void setIntensityLevel(int intensityLevel) {
        this.intensityLevel = intensityLevel;
    }

    @NonNull
    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(@NonNull String filePath) {
        this.filePath = filePath;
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

    @NonNull
    public String getSource() {
        return source;
    }

    public void setSource(@NonNull String source) {
        this.source = source;
    }

    public String getLicense() {
        return license;
    }

    public void setLicense(String license) {
        this.license = license;
    }

    public String getProvenance() {
        return provenance;
    }

    public void setProvenance(String provenance) {
        this.provenance = provenance;
    }

    @NonNull
    public String getBundleId() {
        return bundleId;
    }

    public void setBundleId(@NonNull String bundleId) {
        this.bundleId = bundleId;
    }

    public String getSemanticKey() {
        return semanticKey;
    }

    public void setSemanticKey(String semanticKey) {
        this.semanticKey = semanticKey;
    }
}
