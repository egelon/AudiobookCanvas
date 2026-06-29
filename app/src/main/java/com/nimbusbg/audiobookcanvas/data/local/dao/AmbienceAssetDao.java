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
}
