package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Seeds the bundled CC0 ambience library into the {@code ambienceAsset} table on first
 * run (soundscape Phase C, task 12).
 *
 * <p>The manifest of bundled assets lives at {@link #MANIFEST_ASSET_PATH} and is parsed
 * by the pure {@link AmbienceManifestParser}. Only CC0 / public-domain entries are
 * seeded as global bundled rows ({@code project_id == null}, {@code source = "BUNDLED"});
 * any non-CC0 entry is rejected by the parser and logged, never inserted — only
 * CC0/PD audio may ship as a raw file.
 *
 * <p>Async/IO follows the repository convention: work runs on
 * {@link AudiobookProjectDatabase#databaseWriteExecutor} and the inserted row ids come
 * back via an {@link InsertedMultipleItemsListener}.
 */
public class AmbienceLibraryRepository {

    private static final String TAG = "AmbienceLibrary";
    /** Manifest location under {@code app/src/main/assets/}. */
    public static final String MANIFEST_ASSET_PATH = "ambience/manifest.json";

    private final Context appContext;
    private final AmbienceAssetDao ambienceAssetDao;

    public AmbienceLibraryRepository(Application application) {
        this.appContext = application.getApplicationContext();
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        this.ambienceAssetDao = database.ambienceAssetDao();
    }

    /**
     * If no bundled assets exist yet, parse the manifest and insert one
     * {@link AmbienceAsset} per CC0/PD entry. Idempotent: a second call is a no-op once
     * rows exist. Reports the inserted (or already-present) row ids via {@code listener}.
     */
    public void seedBundledAssetsIfEmpty(InsertedMultipleItemsListener listener) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            List<Long> insertedIds = new ArrayList<>();

            List<AmbienceAsset> existing = ambienceAssetDao.getBundled();
            if (existing != null && !existing.isEmpty()) {
                // Already seeded — surface the existing ids and stop.
                for (AmbienceAsset a : existing) {
                    insertedIds.add((long) a.getId());
                }
                if (listener != null) {
                    listener.onInsert(insertedIds);
                }
                return;
            }

            AmbienceManifestParser.Result result;
            try {
                result = AmbienceManifestParser.parseAndValidate(openManifest());
            } catch (RuntimeException ex) {
                Log.e(TAG, "Could not load bundled ambience manifest", ex);
                if (listener != null) {
                    listener.onInsert(insertedIds);
                }
                return;
            }

            if (!result.getRejected().isEmpty()) {
                // Licensing guardrail: never bundle non-CC0 raw files.
                Log.w(TAG, "Skipping " + result.getRejected().size()
                        + " non-CC0 manifest entrie(s) — not shippable as raw files");
            }

            for (AmbienceManifestEntry e : result.getShippable()) {
                AmbienceAsset asset = new AmbienceAsset(
                        null,                 // project_id null => global bundled asset
                        e.getEffectKey(),
                        e.getCategory(),
                        e.getIntensityLevel(),
                        e.getFile(),
                        e.getValence(),
                        e.getArousal(),
                        "BUNDLED",
                        e.getLicense(),
                        e.getProvenance());
                long id = ambienceAssetDao.insert(asset);
                insertedIds.add(id);
            }

            Log.i(TAG, "Seeded " + insertedIds.size() + " bundled CC0 ambience asset(s)");
            if (listener != null) {
                listener.onInsert(insertedIds);
            }
        });
    }

    private String openManifest() {
        AssetManager assets = appContext.getAssets();
        try (InputStream in = assets.open(MANIFEST_ASSET_PATH)) {
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                sb.append(new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8));
            }
            return sb.toString();
        } catch (IOException ex) {
            throw new AmbienceManifestParser.AmbienceManifestException(
                    "Could not open bundled manifest at " + MANIFEST_ASSET_PATH, ex);
        }
    }
}
