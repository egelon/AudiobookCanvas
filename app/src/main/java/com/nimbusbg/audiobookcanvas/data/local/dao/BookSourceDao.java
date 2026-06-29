package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;

@Dao
public interface BookSourceDao extends BaseDao<BookSource> {

    // Synchronous read (not LiveData): called off the DB write executor, where a
    // blocking read of the single per-project source row is what callers need.
    @Query("SELECT * FROM bookSource WHERE project_id = :projectId LIMIT 1")
    BookSource getByProjectId(int projectId);
}
