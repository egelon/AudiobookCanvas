package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import java.util.List;

@Dao
public interface AmbienceAssetDao extends BaseDao<AmbienceAsset> {

    // Global bundled (CC0) assets: project_id IS NULL.
    @Query("SELECT * FROM ambienceAsset WHERE project_id IS NULL")
    List<AmbienceAsset> getBundled();

    // Candidate assets for an effect at a given intensity level, visible to a project:
    // global bundled (project_id IS NULL) OR that project's generated assets. Pass a
    // null projectId to restrict to globals only.
    @Query("SELECT * FROM ambienceAsset WHERE effect_key = :effect AND intensity_level = :level "
            + "AND (project_id IS NULL OR project_id = :projectId)")
    List<AmbienceAsset> findByEffectAndLevel(String effect, int level, Integer projectId);

    // Assets generated for a specific project.
    @Query("SELECT * FROM ambienceAsset WHERE project_id = :projectId")
    List<AmbienceAsset> getForProject(int projectId);

    // Remove one row (a stale generated asset); sceneLayer rows pointing at it CASCADE.
    @Query("DELETE FROM ambienceAsset WHERE id = :id")
    void deleteById(int id);

    // Global bundled assets belonging to an OWNED bundle — the candidate catalog the Phase 4
    // cue resolver scopes to (project_id IS NULL = global bundled rows; ownership via soundBundle).
    @Query("SELECT * FROM ambienceAsset WHERE project_id IS NULL "
            + "AND bundle_id IN (SELECT bundle_id FROM soundBundle WHERE owned = 1)")
    List<AmbienceAsset> getOwnedBundledAssets();

    // All global bundled rows of one bundle — used to clear before an idempotent re-seed.
    @Query("SELECT * FROM ambienceAsset WHERE project_id IS NULL AND bundle_id = :bundleId")
    List<AmbienceAsset> getBundledForBundle(String bundleId);

    // Remove a bundle's global seeded rows (idempotent re-seed on a version bump).
    @Query("DELETE FROM ambienceAsset WHERE project_id IS NULL AND bundle_id = :bundleId")
    void deleteBundled(String bundleId);
}
