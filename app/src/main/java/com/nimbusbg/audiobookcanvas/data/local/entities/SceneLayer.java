package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;

/**
 * One layer in a scene's soundscape mix (soundscape Phase C, task 11): a chosen
 * {@link AmbienceAsset} placed under a {@link Scene} with a role + volume. One-shots
 * carry a frequency; the {@code seed} drives deterministic one-shot scheduling
 * (task 14).
 *
 * Column order / types / NOT NULL / defaults / FKs mirror {@code MIGRATION_7_8} so
 * Room's exported v8 schema and runtime identity check match byte-for-byte. Note
 * {@code oneshot_frequency_per_min} is NULLABLE (boxed {@link Integer}; one-shots only).
 */
@Entity(tableName = "sceneLayer",
        foreignKeys = {
                @ForeignKey(entity = Scene.class,
                        parentColumns = "id",
                        childColumns = "scene_id",
                        onDelete = ForeignKey.CASCADE),
                @ForeignKey(entity = AmbienceAsset.class,
                        parentColumns = "id",
                        childColumns = "asset_id",
                        onDelete = ForeignKey.CASCADE)},
        indices = {
                @Index(value = "scene_id", name = "index_sceneLayer_scene_id"),
                @Index(value = "asset_id", name = "index_sceneLayer_asset_id")})
public class SceneLayer implements Serializable {

    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @ColumnInfo(name = "scene_id")
    private int sceneId;

    @ColumnInfo(name = "asset_id")
    private int assetId;

    // "BED" | "ONESHOT" | "MUSIC"
    @NonNull
    @ColumnInfo(name = "role")
    private String role;

    @ColumnInfo(name = "volume", defaultValue = "15")
    private int volume;

    // NULLABLE: one-shots only.
    @ColumnInfo(name = "oneshot_frequency_per_min")
    private Integer oneshotFrequencyPerMin;

    @ColumnInfo(name = "seed", defaultValue = "0")
    private long seed;

    // NULLABLE (v16): where in the text the layer is heard, CueTiming JSON in absolute book bytes; null = untimed.
    @ColumnInfo(name = "timing_json")
    private String timingJson;

    public SceneLayer(int sceneId, int assetId, @NonNull String role, int volume,
                      Integer oneshotFrequencyPerMin, long seed) {
        this.sceneId = sceneId;
        this.assetId = assetId;
        this.role = role;
        this.volume = volume;
        this.oneshotFrequencyPerMin = oneshotFrequencyPerMin;
        this.seed = seed;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getSceneId() {
        return sceneId;
    }

    public void setSceneId(int sceneId) {
        this.sceneId = sceneId;
    }

    public int getAssetId() {
        return assetId;
    }

    public void setAssetId(int assetId) {
        this.assetId = assetId;
    }

    @NonNull
    public String getRole() {
        return role;
    }

    public void setRole(@NonNull String role) {
        this.role = role;
    }

    public int getVolume() {
        return volume;
    }

    public void setVolume(int volume) {
        this.volume = volume;
    }

    public Integer getOneshotFrequencyPerMin() {
        return oneshotFrequencyPerMin;
    }

    public void setOneshotFrequencyPerMin(Integer oneshotFrequencyPerMin) {
        this.oneshotFrequencyPerMin = oneshotFrequencyPerMin;
    }

    public long getSeed() {
        return seed;
    }

    public String getTimingJson() {
        return timingJson;
    }

    public void setTimingJson(String timingJson) {
        this.timingJson = timingJson;
    }

    public void setSeed(long seed) {
        this.seed = seed;
    }
}
