package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Query;
import androidx.room.Transaction;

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

    // Atomically swap a scene's layers: delete + insert in ONE transaction. The write
    // executor has 8 threads, so two resolution passes (end-of-extraction + a bake's
    // self-heal) can run concurrently — the transaction serializes them per scene and
    // readers never observe a half-rewritten (empty or doubled) layer set.
    @Transaction
    default void replaceLayersForScene(int sceneId, List<SceneLayer> layers) {
        deleteLayersForScene(sceneId);
        if (layers != null && !layers.isEmpty()) {
            insert(layers);
        }
    }
}
