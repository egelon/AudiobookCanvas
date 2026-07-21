package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;

import java.util.List;

/**
 * Access to the {@code lineTranslation} overlay. Range queries join through
 * {@code characterLine} so callers address translations the same way they address lines:
 * project + half-open byte span + target language. Batch insert is the inherited
 * {@link BaseDao#insert(List)} — REPLACE on the unique {@code (line_id, lang)} index keeps
 * a scene re-translation idempotent.
 */
@Dao
public interface LineTranslationDao extends BaseDao<LineTranslation> {

    // Translations (target lang) of every line of a project that OVERLAPS the byte range
    // [start, end), in source order. Synchronous — off-main-thread work only.
    @Query("SELECT lineTranslation.* FROM lineTranslation "
            + "JOIN characterLine ON lineTranslation.line_id = characterLine.id "
            + "WHERE characterLine.project_id = :projectId "
            + "AND characterLine.start_offset < :end AND characterLine.end_offset > :start "
            + "AND lineTranslation.lang = :lang "
            + "ORDER BY characterLine.start_offset ASC")
    List<LineTranslation> getForRangeSync(int projectId, long start, long end, String lang);

    // Observable variant of getForRangeSync for the review screen's display-only
    // translated text (same join/order semantics; re-emits as scene translations land).
    @Query("SELECT lineTranslation.* FROM lineTranslation "
            + "JOIN characterLine ON lineTranslation.line_id = characterLine.id "
            + "WHERE characterLine.project_id = :projectId "
            + "AND characterLine.start_offset < :end AND characterLine.end_offset > :start "
            + "AND lineTranslation.lang = :lang "
            + "ORDER BY characterLine.start_offset ASC")
    LiveData<List<LineTranslation>> getForRange(int projectId, long start, long end, String lang);

    // Delete one language's translations for every line overlapping [start, end) —
    // idempotent scene re-translation, same join semantics as getForRangeSync.
    @Query("DELETE FROM lineTranslation WHERE lang = :lang AND line_id IN "
            + "(SELECT id FROM characterLine WHERE project_id = :projectId "
            + "AND start_offset < :end AND end_offset > :start)")
    void deleteForRange(int projectId, long start, long end, String lang);

    // Count of translated lines in the range for the target lang — a scene is "translated"
    // when this equals its line count (derived status, never stored).
    @Query("SELECT COUNT(*) FROM lineTranslation "
            + "JOIN characterLine ON lineTranslation.line_id = characterLine.id "
            + "WHERE characterLine.project_id = :projectId "
            + "AND characterLine.start_offset < :end AND characterLine.end_offset > :start "
            + "AND lineTranslation.lang = :lang")
    int countForRangeSync(int projectId, long start, long end, String lang);
}
