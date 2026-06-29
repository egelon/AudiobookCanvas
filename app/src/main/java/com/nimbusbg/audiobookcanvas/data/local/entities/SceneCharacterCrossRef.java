package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;

import java.io.Serializable;

/**
 * Composite-key join table linking a {@link Scene} to the {@link StoryCharacter}s
 * present in it. Both FKs CASCADE so a deleted scene or character drops its links.
 * Mirrors the {@code sceneCharacterCrossRef} table created in {@code MIGRATION_6_7}.
 */
@Entity(tableName = "sceneCharacterCrossRef",
        primaryKeys = {"scene_id", "character_id"},
        foreignKeys = {
                @ForeignKey(entity = Scene.class,
                        parentColumns = "id",
                        childColumns = "scene_id",
                        onDelete = ForeignKey.CASCADE),
                @ForeignKey(entity = StoryCharacter.class,
                        parentColumns = "id",
                        childColumns = "character_id",
                        onDelete = ForeignKey.CASCADE)},
        indices = {
                @Index(value = "scene_id", name = "index_sceneCharacterCrossRef_scene_id"),
                @Index(value = "character_id", name = "index_sceneCharacterCrossRef_character_id")})
public class SceneCharacterCrossRef implements Serializable {

    @ColumnInfo(name = "scene_id")
    private int sceneId;

    @ColumnInfo(name = "character_id")
    private int characterId;

    public SceneCharacterCrossRef(int sceneId, int characterId) {
        this.sceneId = sceneId;
        this.characterId = characterId;
    }

    public int getSceneId() {
        return sceneId;
    }

    public void setSceneId(int sceneId) {
        this.sceneId = sceneId;
    }

    public int getCharacterId() {
        return characterId;
    }

    public void setCharacterId(int characterId) {
        this.characterId = characterId;
    }
}
