package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;

/**
 * A per-language translation of one {@link CharacterLine} — a presentation OVERLAY over
 * the original line, never a second span space: the original {@code BookSource} bytes
 * remain the only source of truth. Unique on {@code (line_id, lang)} so multiple target
 * languages coexist per line; the CASCADE FK means an idempotent line re-persist
 * (delete + re-insert of lines in a range) drops stale translations for free.
 * See the 2026-07-04 scene-anchored plan, amendment D.
 */
@Entity(tableName = "lineTranslation",
        foreignKeys = {
                @ForeignKey(entity = CharacterLine.class,
                        parentColumns = "id",
                        childColumns = "line_id",
                        onDelete = ForeignKey.CASCADE)
        },
        indices = {
                @Index(value = {"line_id", "lang"}, unique = true),
                @Index(value = "line_id")
        })
public class LineTranslation implements Serializable {

    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @NonNull
    @ColumnInfo(name = "line_id")
    private int lineId;

    // ISO language code of the translation target (e.g. "bg_BG", "fr_FR").
    @NonNull
    @ColumnInfo(name = "lang")
    private String lang;

    @NonNull
    @ColumnInfo(name = "text")
    private String text;

    public LineTranslation(int lineId, @NonNull String lang, @NonNull String text) {
        this.lineId = lineId;
        this.lang = lang;
        this.text = text;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getLineId() {
        return lineId;
    }

    public void setLineId(int lineId) {
        this.lineId = lineId;
    }

    @NonNull
    public String getLang() {
        return lang;
    }

    public void setLang(@NonNull String lang) {
        this.lang = lang;
    }

    @NonNull
    public String getText() {
        return text;
    }

    public void setText(@NonNull String text) {
        this.text = text;
    }
}
