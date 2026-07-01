package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;

@Entity(tableName = "storyCharacter",
        foreignKeys = {
                @ForeignKey(entity = AudiobookProject.class,
                        parentColumns = "id",
                        childColumns = "project_id",
                        onDelete = ForeignKey.CASCADE)},
        indices = {
                @Index(value = {"name", "project_id"}, unique = true),
                @Index(value = {"merged_into_id"})}) // Unique constraint)
public class StoryCharacter  implements Serializable {
    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;
    
    @NonNull
    @ColumnInfo(name = "name")
    private String name;

    @NonNull
    @ColumnInfo(name = "gender")
    private String gender;

    @NonNull
    @ColumnInfo(name = "age")
    private String age = "unknown";

    // Narrative ROLE (function). defaultValue mirrors MIGRATION_8_9.
    @NonNull
    @ColumnInfo(name = "role", defaultValue = "other")
    private String role = "other";

    // PROMINENCE tier (narrative weight). defaultValue mirrors MIGRATION_8_9.
    @NonNull
    @ColumnInfo(name = "prominence", defaultValue = "minor")
    private String prominence = "minor";

    @NonNull
    @ColumnInfo(name = "voice")
    private String voice;
    
    @NonNull
    @ColumnInfo(name = "project_id")
    private int projectId;

    // Soft-merge tombstone: when non-null, this character was merged INTO the
    // StoryCharacter whose id this holds (survivor). Tombstoned rows are excluded
    // from active listings. Logical FK only (not a Room @ForeignKey) so the v2->v3
    // additive ADD COLUMN migration matches the entity schema. Nullable -> Integer.
    @ColumnInfo(name = "merged_into_id")
    private Integer mergedIntoId;

    public StoryCharacter(String name, String gender, String voice, final int projectId) {
        this.name = name;
        this.gender = gender;
        this.voice = voice;
        this.projectId = projectId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getGender() {
        return gender;
    }

    public void setGender(String gender) {
        this.gender = gender;
    }

    public String getAge() {
        return age;
    }

    public void setAge(String age) {
        this.age = age;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getProminence() {
        return prominence;
    }

    public void setProminence(String prominence) {
        this.prominence = prominence;
    }

    public String getVoice() {
        return voice;
    }

    public void setVoice(String voice) {
        this.voice = voice;
    }
    
    public int getProjectId()
    {
        return projectId;
    }
    
    public void setProjectId(int projectId)
    {
        this.projectId = projectId;
    }
    
    public int getId()
    {
        return id;
    }
    
    public void setId(int id)
    {
        this.id = id;
    }

    public Integer getMergedIntoId()
    {
        return mergedIntoId;
    }

    public void setMergedIntoId(Integer mergedIntoId)
    {
        this.mergedIntoId = mergedIntoId;
    }
}