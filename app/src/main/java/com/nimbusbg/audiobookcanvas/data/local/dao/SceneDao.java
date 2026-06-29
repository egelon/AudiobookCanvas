package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneCharacterCrossRef;

import java.util.List;

@Dao
public interface SceneDao extends BaseDao<Scene> {

    // Link scenes to their participating characters. REPLACE keeps re-persist idempotent
    // (a re-run that re-inserts the same (scene_id, character_id) pair is a no-op).
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertSceneCharacterCrossRefs(List<SceneCharacterCrossRef> crossRefs);

    // Observable list of a project's scenes, ordered by their position in the source.
    @Query("SELECT * FROM scene WHERE project_id = :projectId ORDER BY start_offset ASC")
    LiveData<List<Scene>> getScenesByProjectId(int projectId);

    // Synchronous variant for off-main-thread work (e.g. idempotent re-analysis).
    @Query("SELECT * FROM scene WHERE project_id = :projectId ORDER BY start_offset ASC")
    List<Scene> getScenesByProjectIdSync(int projectId);

    // Delete every scene of a project that OVERLAPS the byte range [start, end).
    // Overlap: scene.start_offset < end AND scene.end_offset > start.
    @Query("DELETE FROM scene WHERE project_id = :projectId "
            + "AND start_offset < :end AND end_offset > :start")
    void deleteScenesInRange(int projectId, long start, long end);

    // Scenes of a project that OVERLAP the byte range [start, end), in source order.
    @Query("SELECT * FROM scene WHERE project_id = :projectId "
            + "AND start_offset < :end AND end_offset > :start ORDER BY start_offset ASC")
    List<Scene> getScenesOverlapping(int projectId, long start, long end);
}
