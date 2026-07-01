package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.BuildConfig;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SoundBundleDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Seeds the bundled ambience library into the {@code ambienceAsset} /
 * {@code soundBundle} tables on first run (soundscape Phase 4) — CC0/PD entries only,
 * except for the debug-only test bypass below.
 *
 * <p>Each shippable bundle lives under {@code assets/ambience/<bundle_id>/bundle.json}
 * and is parsed by the pure {@link AmbienceManifestParser#parseBundle(InputStream)}. Only
 * CC0 / public-domain entries are seeded as global bundled rows ({@code project_id == null},
 * {@code source = "BUNDLED"}); any non-CC0 entry is rejected by the parser and logged, never
 * inserted — only CC0/PD audio may ship as a raw file.
 *
 * <p><b>Debug-only test bypass:</b> {@link #SEED_NON_CC0_FOR_TESTING} (true only when
 * {@code BuildConfig.DEBUG}) also seeds the parser-REJECTED entries — carrying their TRUE
 * license string, never relabeled — so the pipeline is audible locally while the catalog is
 * still ElevenLabs-generated. Release seeding stays CC0/PD-only and self-heals: it treats
 * any present non-CC0 row as stale and force-purges it via a re-seed.
 *
 * <p>Async/IO follows the repository convention: work runs on
 * {@link AudiobookProjectDatabase#databaseWriteExecutor} and the inserted row ids come
 * back via an {@link InsertedMultipleItemsListener}.
 */
public class AmbienceLibraryRepository {

    private static final String TAG = "AmbienceLibrary";
    /** Root folder of the per-bundle asset tree under {@code app/src/main/assets/}. */
    private static final String AMBIENCE_ROOT = "ambience";
    /** Process-wide monitor serializing bundle seeding across all repository instances. */
    private static final Object SEED_LOCK = new Object();
    /**
     * TEST-ONLY bypass of the CC0 seeding gate — true in DEBUG builds ONLY. When set,
     * {@link #seedOneBundle} ALSO seeds the parser-rejected (non-CC0) entries, keeping
     * their TRUE license (e.g. {@code "ElevenLabs-Generated"} — never relabeled), so the
     * soundscape is audible for local testing. Release builds ({@code false}) seed CC0/PD
     * only and force a purging re-seed whenever non-CC0 rows are present (self-heal after
     * a debug install). MUST stay {@code = BuildConfig.DEBUG} — never widen it: non-CC0
     * audio may not ship as raw files (ElevenLabs §9c; see tools/soundscape).
     */
    static final boolean SEED_NON_CC0_FOR_TESTING = BuildConfig.DEBUG;

    private final Context appContext;
    private final AmbienceAssetDao ambienceAssetDao;
    private final SoundBundleDao soundBundleDao;

    public AmbienceLibraryRepository(Application application) {
        this.appContext = application.getApplicationContext();
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        this.ambienceAssetDao = database.ambienceAssetDao();
        this.soundBundleDao = database.soundBundleDao();
    }

    /**
     * If no bundled assets exist yet, walk the per-bundle tree and insert one
     * {@link AmbienceAsset} per CC0/PD entry. Idempotent by bundle version. Reports the
     * currently-present bundled asset ids via {@code listener}.
     */
    public void seedBundledAssetsIfEmpty(InsertedMultipleItemsListener listener) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            ensureBundlesSeeded();
            List<Long> ids = new ArrayList<>();
            List<AmbienceAsset> bundled = ambienceAssetDao.getBundled();
            if (bundled != null) {
                for (AmbienceAsset a : bundled) {
                    ids.add((long) a.getId());
                }
            }
            if (listener != null) {
                listener.onInsert(ids);
            }
        });
    }

    /**
     * Synchronous, idempotent seed — safe to call from a background / DB-executor thread
     * (e.g. the soundscape bake, which already runs on {@code databaseWriteExecutor} and
     * must see a populated catalog before it selects layers). Delegates to
     * {@link #ensureBundlesSeeded()}.
     */
    public void ensureSeeded() {
        ensureBundlesSeeded();
    }

    /**
     * The sync seeding core: enumerate {@code assets/ambience/*}, and for every directory
     * that contains a {@code bundle.json}, parse it and seed that bundle. Idempotent by
     * version (see {@link #seedOneBundle}). Safe to call from a background / DB-executor
     * thread. A malformed {@code bundle.json} is logged and skipped without aborting the
     * others; a directory without a {@code bundle.json} is skipped quietly.
     */
    public void ensureBundlesSeeded() {
        // Each ViewModel constructs its OWN AmbienceLibraryRepository, and seeding runs on the
        // shared multi-thread databaseWriteExecutor — a per-instance monitor would not exclude
        // concurrent seed passes, so serialize on a process-wide lock.
        synchronized (SEED_LOCK) {
            ensureBundlesSeededLocked();
        }
    }

    private void ensureBundlesSeededLocked() {
        AssetManager assets = appContext.getAssets();
        String[] dirs;
        try {
            dirs = assets.list(AMBIENCE_ROOT);
        } catch (IOException ex) {
            Log.e(TAG, "Could not list ambience asset root " + AMBIENCE_ROOT, ex);
            return;
        }
        if (dirs == null) {
            return;
        }
        for (String dir : dirs) {
            String path = AMBIENCE_ROOT + "/" + dir + "/bundle.json";
            try (InputStream in = assets.open(path)) {
                AmbienceManifestParser.BundleManifest manifest =
                        AmbienceManifestParser.parseBundle(in);
                seedOneBundle(manifest);
            } catch (IOException ex) {
                // Not a bundle directory (no bundle.json) — skip quietly.
            } catch (RuntimeException ex) {
                // Malformed bundle.json — log and continue with the remaining bundles.
                Log.w(TAG, "Skipping malformed ambience bundle at " + path, ex);
            }
        }
    }

    /**
     * Seed one parsed bundle: upsert its {@link SoundBundle} row and (re)insert its
     * shippable {@link AmbienceAsset} rows.
     *
     * <p>Idempotent by version: if the stored bundle is already at/above this version and
     * its assets are present, asset re-seeding is skipped (never a downgrade). Otherwise —
     * a new bundle, a version bump, or missing assets — the bundle row is upserted and its
     * asset rows are cleared and re-seeded. Ownership is preserved across a re-seed.
     */
    private void seedOneBundle(AmbienceManifestParser.BundleManifest manifest) {
        SoundBundle existing = soundBundleDao.getByBundleId(manifest.getBundleId());

        List<AmbienceAsset> presentRows =
                ambienceAssetDao.getBundledForBundle(manifest.getBundleId());
        if (isSeedCurrent(existing, manifest.getVersion(), presentRows,
                !manifest.getRejected().isEmpty(), SEED_NON_CC0_FOR_TESTING)) {
            // Already at/above this version with the rows this MODE would seed — do NOT
            // downgrade or wipe.
            return;
        }

        // Upsert the bundle row (REPLACE-upsert). Preserve prior ownership; FREE_BUILTIN
        // bundles are owned by default.
        SoundBundle b = new SoundBundle(manifest.getBundleId());
        b.setDisplayName(manifest.getDisplayName());
        b.setGenre(manifest.getGenre());
        b.setTier(manifest.getTier());
        b.setSku(manifest.getSku());
        b.setVersion(manifest.getVersion());
        boolean owned = (existing != null && existing.isOwned())
                || "FREE_BUILTIN".equals(manifest.getTier());
        b.setOwned(owned);
        b.setInstalled(true); // files ship in the APK
        soundBundleDao.insert(b);

        // Clear old asset rows for a clean, idempotent re-seed.
        ambienceAssetDao.deleteBundled(manifest.getBundleId());

        int seeded = 0;
        int seededNonCc0 = 0;
        for (AmbienceManifestEntry entry : entriesToSeed(manifest, SEED_NON_CC0_FOR_TESTING)) {
            String key = entry.getSemanticKey();
            if (key == null || key.trim().isEmpty()) {
                // Can't seed without a selection key — defensive skip.
                continue;
            }
            String filePath =
                    AMBIENCE_ROOT + "/" + manifest.getBundleId() + "/" + entry.getFile();
            AmbienceAsset a = new AmbienceAsset(
                    null,                 // project_id null => global bundled asset
                    key,                  // effect_key (@NonNull) — semantic key as fallback
                    entry.getCategory(),
                    entry.getIntensityLevel(),
                    filePath,
                    entry.getValence(),
                    entry.getArousal(),
                    "BUNDLED",
                    entry.getLicense(),
                    entry.getProvenance());
            a.setBundleId(manifest.getBundleId());
            a.setSemanticKey(entry.getSemanticKey());
            ambienceAssetDao.insert(a);
            seeded++;
            if (!AmbienceManifestParser.isCc0OrPublicDomain(entry.getLicense())) {
                seededNonCc0++;
            }
        }

        Log.i(TAG, "Seeded " + seeded + " ambience asset(s) for bundle '"
                + manifest.getBundleId() + "' (v" + manifest.getVersion() + ")");
        if (!manifest.getRejected().isEmpty()) {
            if (SEED_NON_CC0_FOR_TESTING) {
                Log.w(TAG, "DEBUG-ONLY TEST SEEDING: bundle '" + manifest.getBundleId()
                        + "': " + seededNonCc0 + " non-CC0 asset(s) seeded with their true"
                        + " license — NEVER shippable; a release build purges them");
            } else {
                // Licensing guardrail: never bundle non-CC0 raw files.
                Log.w(TAG, "Bundle '" + manifest.getBundleId() + "': skipped "
                        + manifest.getRejected().size()
                        + " non-CC0 entrie(s) — not shippable as raw files");
            }
        }
    }

    /**
     * The entries {@link #seedOneBundle} inserts: always the CC0/PD shippable set, plus —
     * ONLY when {@code seedNonCc0ForTesting} (DEBUG builds) — the parser-rejected entries,
     * licenses untouched. Pure; package-visible for JVM tests.
     */
    static List<AmbienceManifestEntry> entriesToSeed(
            AmbienceManifestParser.BundleManifest manifest, boolean seedNonCc0ForTesting) {
        List<AmbienceManifestEntry> entries = new ArrayList<>(manifest.getShippable());
        if (seedNonCc0ForTesting) {
            entries.addAll(manifest.getRejected());
        }
        return entries;
    }

    /**
     * Whether a bundle's seeded rows already match what the CURRENT mode would seed, so
     * {@link #seedOneBundle} may skip. Beyond the version/any-rows-present check this
     * enforces mode agreement so build flips self-heal: strict (release) treats any
     * present non-CC0 row — left by a DEBUG test seed — as stale, forcing a purging
     * re-seed; test mode treats MISSING non-CC0 rows as stale while the manifest has
     * rejected entries to seed. Pure; package-visible for JVM tests.
     */
    static boolean isSeedCurrent(SoundBundle existing, int manifestVersion,
                                 List<AmbienceAsset> presentRows, boolean manifestHasRejected,
                                 boolean seedNonCc0ForTesting) {
        if (existing == null || existing.getVersion() < manifestVersion
                || presentRows == null || presentRows.isEmpty()) {
            return false;
        }
        boolean nonCc0Present = false;
        for (AmbienceAsset row : presentRows) {
            if (!AmbienceManifestParser.isCc0OrPublicDomain(row.getLicense())) {
                nonCc0Present = true;
                break;
            }
        }
        if (seedNonCc0ForTesting) {
            return nonCc0Present || !manifestHasRejected;
        }
        return !nonCc0Present;
    }

    /**
     * Resolve an ambience asset to a real, readable file on disk for the mixer (which needs
     * a {@link File}, not an {@code assets/}-relative path).
     *
     * <p>GENERATED (per-project) assets already store an absolute filesystem path and are
     * returned as-is. BUNDLED assets store an {@code assets/}-relative path
     * (e.g. {@code "ambience/core/bed/rain_light.mp3"}); on first use these are extracted
     * once into the app cache (idempotent — re-extracted only if missing) so they can be
     * decoded by {@code MediaExtractor}. Returns {@code null} when the asset cannot be
     * resolved or extracted (the caller then skips that layer).</p>
     */
    public File resolveBundledFile(AmbienceAsset asset) {
        if (asset == null || asset.getFilePath() == null) {
            return null;
        }
        String path = asset.getFilePath();
        if (!"BUNDLED".equals(asset.getSource())) {
            File generated = new File(path);
            return generated.exists() ? generated : null;
        }

        File outDir = new File(appContext.getCacheDir(), "ambience");
        File out = new File(outDir, path.replace('/', '_').replace('\\', '_'));
        if (out.exists() && out.length() > 0) {
            return out;
        }
        if (!outDir.exists() && !outDir.mkdirs() && !outDir.exists()) {
            Log.e(TAG, "Could not create ambience cache dir " + outDir);
            return null;
        }
        try (InputStream in = appContext.getAssets().open(path);
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
            return out;
        } catch (IOException ex) {
            Log.e(TAG, "Failed extracting bundled ambience asset " + path, ex);
            if (out.exists()) {
                // Don't leave a truncated file that would later be treated as valid.
                out.delete();
            }
            return null;
        }
    }
}
