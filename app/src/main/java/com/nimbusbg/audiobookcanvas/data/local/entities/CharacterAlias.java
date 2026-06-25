package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;

@Entity(tableName = "characterAlias",
        foreignKeys = {
                @ForeignKey(entity = AudiobookProject.class,
                        parentColumns = "id",
                        childColumns = "project_id",
                        onDelete = ForeignKey.CASCADE),
                @ForeignKey(entity = StoryCharacter.class,
                        parentColumns = "id",
                        childColumns = "canonical_character_id",
                        onDelete = ForeignKey.CASCADE)},
        indices = {
                @Index(value = {"project_id", "alias"}, unique = true),
                @Index(value = {"canonical_character_id"})})
public class CharacterAlias implements Serializable {
    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @NonNull
    @ColumnInfo(name = "project_id")
    private int projectId;

    @NonNull
    @ColumnInfo(name = "alias")
    private String alias;

    @NonNull
    @ColumnInfo(name = "canonical_character_id")
    private int canonicalCharacterId;

    public CharacterAlias(final int projectId, String alias, final int canonicalCharacterId) {
        this.projectId = projectId;
        this.alias = alias;
        this.canonicalCharacterId = canonicalCharacterId;
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }

    public int getProjectId() { return projectId; }
    public void setProjectId(int projectId) { this.projectId = projectId; }

    public String getAlias() { return alias; }
    public void setAlias(String alias) { this.alias = alias; }

    public int getCanonicalCharacterId() { return canonicalCharacterId; }
    public void setCanonicalCharacterId(int canonicalCharacterId) { this.canonicalCharacterId = canonicalCharacterId; }
}
