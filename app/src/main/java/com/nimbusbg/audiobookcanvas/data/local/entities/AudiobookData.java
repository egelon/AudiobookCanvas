package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.PrimaryKey;

import java.io.Serializable;


@Entity(tableName = "audiobookData",
        foreignKeys = @ForeignKey(entity = AudiobookProject.class,
                parentColumns = "id",
                childColumns = "project_id",
                onDelete = ForeignKey.CASCADE))
public class AudiobookData implements Serializable {

    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @NonNull
    @ColumnInfo(name = "project_id")
    private int project_id;

    @ColumnInfo(name = "book_title")
    private String bookTitle;

    @ColumnInfo(name = "author")
    private String author;

    @NonNull
    @ColumnInfo(name = "book_language")
    private String language;

    @ColumnInfo(name = "description")
    private String description;

    @ColumnInfo(name = "genre")
    private String genre;

    @ColumnInfo(name = "musical_world")
    private String musicalWorld;

    // NULLABLE: the book's narration point of view, emitted by book_profile —
    // "first_person" / "third_person" / "mixed". Carried reasoning context only (keeps
    // per-scene POV attributions consistent across chunks); it never drives voice
    // directly — the per-scene scene.pov_character_name does that.
    @ColumnInfo(name = "narration_pov")
    private String narrationPov;

    public AudiobookData(int project_id, String bookTitle, String author, @NonNull String language, String description) {
        this.project_id = project_id;
        this.bookTitle = bookTitle;
        this.author = author;
        this.language = language;
        this.description = description;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getProject_id() {
        return project_id;
    }

    public void setProject_id(int project_id) {
        this.project_id = project_id;
    }

    public String getBookTitle() {
        return bookTitle;
    }

    public void setBookTitle(String bookTitle) {
        this.bookTitle = bookTitle;
    }

    public String getAuthor() {
        return author;
    }

    public void setAuthor(String author) {
        this.author = author;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getGenre() {
        return genre;
    }

    public void setGenre(String genre) {
        this.genre = genre;
    }

    public String getMusicalWorld() {
        return musicalWorld;
    }

    public void setMusicalWorld(String musicalWorld) {
        this.musicalWorld = musicalWorld;
    }

    public String getNarrationPov() {
        return narrationPov;
    }

    public void setNarrationPov(String narrationPov) {
        this.narrationPov = narrationPov;
    }
}
