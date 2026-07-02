package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import java.util.List;

@Dao
public interface SoundBundleDao extends BaseDao<SoundBundle> {

    @Query("SELECT * FROM soundBundle")
    List<SoundBundle> getAll();

    @Query("SELECT * FROM soundBundle")
    LiveData<List<SoundBundle>> getAllLive();

    @Query("SELECT * FROM soundBundle WHERE owned = 1")
    List<SoundBundle> getOwned();

    @Query("SELECT * FROM soundBundle WHERE bundle_id = :bundleId")
    SoundBundle getByBundleId(String bundleId);

    // Targeted ownership flip. Ownership writers must use this instead of a whole-row
    // update(row): the write executor is a multi-thread pool, and writing back a full row
    // read earlier clobbers columns concurrent writers changed since that read.
    @Query("UPDATE soundBundle SET owned = :owned WHERE bundle_id = :bundleId")
    void setOwned(String bundleId, boolean owned);
}
