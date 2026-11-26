package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;

/**
 * One attributed speech/narration segment, SPAN-ANCHORED to the project's immutable
 * {@link BookSource}: {@code start_offset}/{@code end_offset} are UTF-8 BYTE offsets
 * {@code [start, end)}, consistent with {@code scene.start_offset} and
 * {@code BookSourceRepository.readSpan}. Container membership (which scene owns the
 * line) is an overlap query, never a stored FK — Phase 5 of the 2026-07-04
 * scene-anchored plan removed the legacy {@code text_block_id}/{@code start_index}
 * block anchoring and added the project FK.
 */
@Entity(tableName = "characterLine",
        foreignKeys = {
                @ForeignKey(entity = AudiobookProject.class,
                        parentColumns = "id",
                        childColumns = "project_id",
                        onDelete = ForeignKey.CASCADE)
        },
        indices = {
                @Index(value = {"project_id", "start_offset"})
        })
public class CharacterLine implements Serializable {
    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @ColumnInfo(name = "project_id", defaultValue = "0")
    private int projectId;

    // UTF-8 BYTE span [start, end) into the project's BookSource file.
    @ColumnInfo(name = "start_offset", defaultValue = "0")
    private long startOffset;

    @ColumnInfo(name = "end_offset", defaultValue = "0")
    private long endOffset;

    @NonNull
    @ColumnInfo(name = "character_name")
    private String characterName;

    @NonNull
    @ColumnInfo(name = "line")
    private String line;

    // Nullable performance direction for the TTS 'instructions' field (emotion/pacing/tone),
    // emitted by NER for dialogue lines only — always null for Narrator lines.
    @ColumnInfo(name = "emotion")
    private String emotion;

    // Nullable closed-vocabulary delivery mood (PerformanceTags.MOODS) for the Kitten engine;
    // dialogue only - null for Narrator lines and lines without a valid mood.
    @ColumnInfo(name = "mood")
    private String mood;

    // Nullable sanitized performance markup (the line + vocal-event tags / (((stress)))); dialogue
    // only - null for Narrator lines and when sanitisation rejects the model's text.
    @ColumnInfo(name = "performance")
    private String performance;

    public CharacterLine(int projectId, String characterName, String line) {
        this.projectId = projectId;
        this.characterName = characterName;
        this.line = line;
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

    public String getCharacterName() {
        return characterName;
    }

    public void setCharacterName(String characterName) {
        this.characterName = characterName;
    }

    public String getLine() {
        return line;
    }

    public void setLine(String line) {
        this.line = line;
    }

    public String getEmotion() {
        return emotion;
    }

    public void setEmotion(String emotion) {
        this.emotion = emotion;
    }

    public String getMood() {
        return mood;
    }

    public void setMood(String mood) {
        this.mood = mood;
    }

    public String getPerformance() {
        return performance;
    }

    public void setPerformance(String performance) {
        this.performance = performance;
    }
}
