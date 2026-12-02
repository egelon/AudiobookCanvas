package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.annotation.Nullable;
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

    /** Group-by row for {@link #countScenesPerCharacter}: one character's scene count. */
    class CharacterSceneCount {
        public int characterId;
        public int count;
    }

    // How many of the project's scenes each character participates in (via the
    // scene<->character cross-refs) — the Characters screen's "Scenes" stat.
    @Query("SELECT character_id AS characterId, COUNT(*) AS count "
            + "FROM sceneCharacterCrossRef "
            + "INNER JOIN scene ON scene.id = sceneCharacterCrossRef.scene_id "
            + "WHERE scene.project_id = :projectId GROUP BY character_id")
    LiveData<List<CharacterSceneCount>> countScenesPerCharacter(int projectId);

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

    // Persist the user's review decision for one scene (e.g. DETECTED -> REVIEWED).
    // Pipeline readiness is DERIVED (util/SceneReadiness), never stored here.
    @Query("UPDATE scene SET state = :state WHERE id = :sceneId")
    void setSceneStateById(int sceneId, String state);

    // Number of first-person scenes (non-empty pov_character_name). Non-zero means the
    // Narrator's voice FOLLOWS each scene's POV character (the dynamic redirect in
    // SceneAudioOrchestrator), so the narrator voice picker locks in character settings.
    @Query("SELECT COUNT(*) FROM scene WHERE project_id = :projectId "
            + "AND pov_character_name IS NOT NULL AND pov_character_name != ''")
    LiveData<Integer> countPovScenes(int projectId);

    // Observable single scene, for review UIs bound to one scene.
    @Query("SELECT * FROM scene WHERE id = :sceneId")
    LiveData<Scene> getSceneById(int sceneId);

    // Synchronous variant for off-main-thread work (executor tasks).
    @Query("SELECT * FROM scene WHERE id = :sceneId")
    Scene getSceneByIdSync(int sceneId);

    /** How many scenes the project holds (the delete dialog names a project by it). */
    @Query("SELECT COUNT(*) FROM scene WHERE project_id = :projectId")
    int countScenesByProjectIdSync(int projectId);

    // A scene's 1-based position among its project's scenes in book order: the number its row
    // shows in the scene list (which is ordered by start_offset).
    @Query("SELECT COUNT(*) FROM scene WHERE project_id = :projectId AND start_offset <= :startOffset")
    int countScenesUpTo(int projectId, long startOffset);

    // The scene's stored premium failure in words, or null to clear it (a published page). A
    // column write, by the scene jobs. (SceneRepository.tileScenesSync still writes whole rows
    // back, so a tiling pass at the same moment can restore or wipe the value: future-edits.md.)
    @Query("UPDATE scene SET last_error = :error WHERE id = :sceneId")
    void setLastError(int sceneId, @Nullable String error);

    // Projects with at least one scene whose last premium job failed: the books the automatic
    // path resumes when a provider's pause ends.
    @Query("SELECT DISTINCT project_id FROM scene WHERE last_error IS NOT NULL")
    List<Integer> getProjectIdsWithErrors();
}
