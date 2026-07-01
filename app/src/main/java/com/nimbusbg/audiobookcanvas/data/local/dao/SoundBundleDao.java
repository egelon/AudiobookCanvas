package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import java.util.List;

@Dao
public interface SoundBundleDao extends BaseDao<SoundBundle> {

    @Query("SELECT * FROM soundBundle")
    List<SoundBundle> getAll();

    @Query("SELECT * FROM soundBundle WHERE owned = 1")
    List<SoundBundle> getOwned();

    @Query("SELECT * FROM soundBundle WHERE bundle_id = :bundleId")
    SoundBundle getByBundleId(String bundleId);
}
