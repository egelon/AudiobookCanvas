package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;

import java.util.List;

/**
 * Span-anchored access to {@code characterLine}: lines are addressed by their UTF-8 byte
 * span over the project's BookSource, so "the lines of a scene" is the same half-open
 * overlap query {@link SceneDao} already uses — never a parent-FK walk.
 */
@Dao
public interface CharacterLineDao extends BaseDao<CharacterLine> {

    // Lines of a project that OVERLAP the byte range [start, end), in source order.
    // Overlap: line.start_offset < end AND line.end_offset > start.
    // Synchronous variant for off-main-thread work (e.g. per-scene synthesis/bake).
    @Query("SELECT * FROM characterLine WHERE project_id = :projectId "
            + "AND start_offset < :end AND end_offset > :start ORDER BY start_offset ASC")
    List<CharacterLine> getLinesInRangeSync(int projectId, long start, long end);

    // Observable variant of the same overlap query (e.g. the per-scene review list).
    @Query("SELECT * FROM characterLine WHERE project_id = :projectId "
            + "AND start_offset < :end AND end_offset > :start ORDER BY start_offset ASC")
    LiveData<List<CharacterLine>> getLinesInRange(int projectId, long start, long end);

    // Delete every line of a project that OVERLAPS the byte range [start, end) —
    // idempotent re-persist of a chunk's lines, mirrors SceneDao.deleteScenesInRange.
    @Query("DELETE FROM characterLine WHERE project_id = :projectId "
            + "AND start_offset < :end AND end_offset > :start")
    void deleteLinesInRange(int projectId, long start, long end);

    /** Reassign one line's speaker by row id (the scene review screen's edit path). */
    @Query("UPDATE characterLine SET character_name = :name WHERE id = :lineId")
    void updateCharacterNameForLine(int lineId, String name);

    /** Group-by row for {@link #countLinesPerCharacter}: one speaker's line count. */
    class CharacterLineCount {
        public String characterName;
        public int count;
    }

    // How many lines each speaker owns — the Characters screen's "Lines" stat.
    @Query("SELECT character_name AS characterName, COUNT(*) AS count "
            + "FROM characterLine WHERE project_id = :projectId GROUP BY character_name")
    LiveData<List<CharacterLineCount>> countLinesPerCharacter(int projectId);
}
