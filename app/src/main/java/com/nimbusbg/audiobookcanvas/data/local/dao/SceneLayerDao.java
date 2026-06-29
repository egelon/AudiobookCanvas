package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;

import java.util.List;

@Dao
public interface SceneLayerDao extends BaseDao<SceneLayer> {

    // All mix layers of a scene.
    @Query("SELECT * FROM sceneLayer WHERE scene_id = :sceneId")
    List<SceneLayer> getLayersForScene(int sceneId);

    // Clear a scene's layers (idempotent re-selection of its soundscape).
    @Query("DELETE FROM sceneLayer WHERE scene_id = :sceneId")
    void deleteLayersForScene(int sceneId);
}
