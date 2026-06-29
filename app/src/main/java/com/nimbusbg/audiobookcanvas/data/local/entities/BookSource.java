package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.io.Serializable;
import java.util.Date;

@Entity(tableName = "bookSource",
        foreignKeys = @ForeignKey(entity = AudiobookProject.class,
                parentColumns = "id",
                childColumns = "project_id",
                onDelete = ForeignKey.CASCADE),
        indices = {@Index(value = "project_id", name = "index_bookSource_project_id")})
public class BookSource implements Serializable {

    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @NonNull
    @ColumnInfo(name = "project_id")
    private int project_id;

    @NonNull
    @ColumnInfo(name = "file_path")
    private String filePath;

    @ColumnInfo(name = "byte_length")
    private long byteLength;

    @NonNull
    @ColumnInfo(name = "encoding", defaultValue = "UTF-8")
    private String encoding;

    @ColumnInfo(name = "created_on")
    private Date createdOn;

    public BookSource(int project_id, @NonNull String filePath, long byteLength, @NonNull String encoding, Date createdOn) {
        this.project_id = project_id;
        this.filePath = filePath;
        this.byteLength = byteLength;
        this.encoding = encoding;
        this.createdOn = createdOn;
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

    @NonNull
    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(@NonNull String filePath) {
        this.filePath = filePath;
    }

    public long getByteLength() {
        return byteLength;
    }

    public void setByteLength(long byteLength) {
        this.byteLength = byteLength;
    }

    @NonNull
    public String getEncoding() {
        return encoding;
    }

    public void setEncoding(@NonNull String encoding) {
        this.encoding = encoding;
    }

    public Date getCreatedOn() {
        return createdOn;
    }

    public void setCreatedOn(Date createdOn) {
        this.createdOn = createdOn;
    }
}
