package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import androidx.lifecycle.LiveData;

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
 * <p>Ownership WRITES from Play Billing live in {@code BillingRepository} (entitlement
 * syncs + purchase grants); {@link #setBundleOwned(String, boolean)} remains the generic
 * ownership hook for non-billing callers.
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
     * Every {@link SoundBundle} row as observable {@link LiveData} — the store screen's
     * catalog plus live ownership state (rows re-emit whenever billing flips {@code owned}).
     * Room LiveData queries are main-thread-safe: Room runs them on its own query executor
     * and posts results, so this is async by construction.
     */
    public LiveData<List<SoundBundle>> getAllBundlesLive() {
        return soundBundleDao.getAllLive();
    }

    /**
     * Flip a bundle's ownership flag on the DB write executor via the targeted
     * single-column UPDATE (never a whole-row write — see {@link SoundBundleDao#setOwned},
     * which documents the multi-thread-pool clobber this avoids); a missing bundle id is a
     * no-op. Billing's own entitlement syncs live in {@code BillingRepository}; this
     * remains the generic ownership hook.
     */
    public void setBundleOwned(String bundleId, boolean owned) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(
                () -> soundBundleDao.setOwned(bundleId, owned));
    }
}
