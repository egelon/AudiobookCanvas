package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SoundBundleDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import java.util.List;

/**
 * Thin repository over sound-bundle ownership — the single source of truth for which
 * {@link SoundBundle}s the user owns and, by extension, which global bundled
 * {@link AmbienceAsset}s are available to the soundscape resolver.
 *
 * <p>Follows the repository convention (cf. {@link ProcessingStateRepository} /
 * {@code SceneRepository}): DAOs are obtained from
 * {@link AudiobookProjectDatabase#getInstance(android.content.Context)} and the write runs
 * on {@link AudiobookProjectDatabase#databaseWriteExecutor}. The reads here are synchronous
 * because the only callers (e.g. {@link SoundscapeResolutionRepository}) are already on a
 * background thread.
 *
 * <p>{@link #setBundleOwned(String, boolean)} is the ownership hook Play Billing will call
 * in a later phase to flip a bundle owned/unowned on purchase or entitlement refresh.
 */
public class BundleRepository {

    private final SoundBundleDao soundBundleDao;
    private final AmbienceAssetDao ambienceAssetDao;

    public BundleRepository(Application application) {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        soundBundleDao = database.soundBundleDao();
        ambienceAssetDao = database.ambienceAssetDao();
    }

    /**
     * All currently-owned {@link SoundBundle} rows ({@code owned = 1}). Synchronous — must be
     * called off the main thread.
     */
    public List<SoundBundle> getOwnedBundlesSync() {
        return soundBundleDao.getOwned();
    }

    /**
     * The owned soundscape catalog: every global bundled ({@code project_id IS NULL})
     * {@link AmbienceAsset} that belongs to an owned bundle. This is the candidate catalog the
     * Phase 4 cue resolver scopes to. Synchronous — must be called off the main thread.
     */
    public List<AmbienceAsset> getOwnedCatalogSync() {
        return ambienceAssetDao.getOwnedBundledAssets();
    }

    /**
     * Flip a bundle's ownership flag on the DB write executor. Reads the {@link SoundBundle}
     * keyed on {@code bundleId} and, if it exists, sets {@code owned = owned} and updates the
     * row; a missing bundle id is a no-op. This is the hook Play Billing will call in a later
     * phase (on purchase or entitlement refresh).
     */
    public void setBundleOwned(String bundleId, boolean owned) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            SoundBundle row = soundBundleDao.getByBundleId(bundleId);
            if (row != null) {
                row.setOwned(owned);
                soundBundleDao.update(row);
            }
        });
    }
}
