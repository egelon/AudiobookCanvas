package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.ResolveResult;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SceneLayerSpec;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SoundCue;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectProcessingStateDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneLayerDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The deferred, deterministic soundscape <b>resolution pass</b>.
 *
 * <p>Perception already happened at extraction time: each {@link Scene} was persisted with the
 * genre-neutral {@code sound_cues} JSON the model emitted for it. This pass is the second,
 * separate step — it BINDS those stored cues to concrete, <i>owned-bundle</i>
 * {@link AmbienceAsset}s (via the pure {@link SoundscapeSelector#resolveLayers resolver}) and
 * persists the chosen {@link SceneLayer} rows. Because the cues are genre-neutral and the
 * resolver is pure/total/deterministic, this pass is <b>re-runnable for free</b>: when the
 * project genre firms up or the user's bundle ownership changes, just re-run it and every
 * scene's layers converge to the new binding (each scene's old layers are cleared first, so
 * re-resolution is idempotent).
 *
 * <p>Follows the repository convention (cf. {@link ProcessingStateRepository} /
 * {@code SceneRepository}): DAOs come from
 * {@link AudiobookProjectDatabase#getInstance(android.content.Context)}; the sync core is meant
 * to run on a background thread (typically {@link AudiobookProjectDatabase#databaseWriteExecutor}
 * via {@link #resolveProjectSoundscapeAsync(int)}).
 *
 * <p><b>Empty catalog is not an error.</b> If no owned bundles have been seeded yet the owned
 * catalog is empty; the resolver then produces no layers and reports every cue key as unowned.
 * The pass simply writes no {@link SceneLayer} rows and returns the full unowned-key set (a
 * bundle-upsell signal) — a normal, expected outcome, not a failure.
 */
public class SoundscapeResolutionRepository {

    private static final String TAG = "SoundscapeResolution";

    private final SceneDao sceneDao;
    private final SceneLayerDao sceneLayerDao;
    private final ProjectProcessingStateDao projectProcessingStateDao;
    private final BundleRepository bundleRepository;
    private final AmbienceLibraryRepository ambienceLibraryRepository;

    public SoundscapeResolutionRepository(Application application) {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        sceneDao = database.sceneDao();
        sceneLayerDao = database.sceneLayerDao();
        projectProcessingStateDao = database.projectProcessingStateDao();
        bundleRepository = new BundleRepository(application);
        ambienceLibraryRepository = new AmbienceLibraryRepository(application);
    }

    /**
     * Resolve every scene of {@code projectId} into {@link SceneLayer} rows, synchronously.
     *
     * <p><b>Must be called on a background thread</b> (it does blocking Room reads/writes) —
     * see {@link #resolveProjectSoundscapeAsync(int)} for the fire-and-forget wrapper.
     *
     * <p>Per scene: parse its stored {@code sound_cues} JSON, resolve the cues against the owned
     * catalog under the project genre, clear the scene's existing layers (idempotent
     * re-resolution) and insert the freshly resolved layers in one batch. Each layer carries a
     * deterministic {@code seed} derived from {@code (sceneId, assetId, layerIndex)} — no RNG — so
     * one-shot scheduling is reproducible across runs.
     *
     * @return the union of cue keys that have no owned realization across all scenes (a
     *         deterministic, sorted bundle-upsell signal); empty when everything resolved (or
     *         when there were no cues at all).
     */
    public Set<String> resolveProjectSoundscapeSync(int projectId) {
        ProjectProcessingState state = projectProcessingStateDao.getByProjectId(projectId);
        String genre = state == null ? null : state.getGenreLabel();

        // Seed owned bundles first (idempotent + serialized) so a first-ever run still has a
        // catalog to resolve against, then read the owned catalog through the ownership repo.
        ambienceLibraryRepository.ensureBundlesSeeded();
        List<AmbienceAsset> catalog = bundleRepository.getOwnedCatalogSync();
        List<Scene> scenes = sceneDao.getScenesByProjectIdSync(projectId);

        Set<String> unowned = new TreeSet<>();
        int scenesProcessed = 0;
        int layersInserted = 0;

        for (Scene scene : scenes) {
            List<SoundCue> cues = SoundscapeSelector.parseCues(scene.getSoundCuesJson());
            ResolveResult r = SoundscapeSelector.resolveLayers(cues, genre, catalog);

            List<SceneLayer> layers = layerRows(scene.getId(), r.getLayers());
            // Atomic delete+insert per scene: idempotent re-resolution, and concurrent
            // passes (end-of-extraction vs a bake's self-heal) serialize per scene instead
            // of interleaving into doubled or transiently-empty layer sets.
            sceneLayerDao.replaceLayersForScene(scene.getId(), layers);
            layersInserted += layers.size();

            unowned.addAll(r.getUnownedKeys());
            scenesProcessed++;
        }

        Log.i(TAG, "Resolved soundscape for project " + projectId + ": "
                + scenesProcessed + " scenes processed, "
                + layersInserted + " layers inserted, "
                + unowned.size() + " unowned cue keys.");
        return unowned;
    }

    /**
     * The {@link SceneLayer} rows for a scene's resolved layers, in order. Each carries a deterministic
     * {@code seed} from {@code (sceneId, assetId, layerIndex)} — reproducible, no RNG; the index keeps
     * two layers of one scene that bind the SAME asset decorrelated. Shared by every writer of a
     * scene's layers (this pass and the scene job's own resolution), so they all seed alike.
     */
    static List<SceneLayer> layerRows(int sceneId, List<SceneLayerSpec> specs) {
        List<SceneLayer> layers = new ArrayList<>();
        int layerIndex = 0;
        for (SceneLayerSpec spec : specs) {
            long seed = (31L * sceneId + spec.getAssetId()) * 31L + layerIndex;
            SceneLayer row = new SceneLayer(
                    sceneId,
                    spec.getAssetId(),
                    spec.getRole(),
                    spec.getVolume(),
                    spec.getOneshotFrequencyPerMin(),
                    seed);
            row.setTimingJson(spec.getTiming() == null ? null : spec.getTiming().toJson());
            layers.add(row);
            layerIndex++;
        }
        return layers;
    }

    /**
     * Fire-and-forget resolution on {@link AudiobookProjectDatabase#databaseWriteExecutor}.
     *
     * <p>This is what the processing orchestrator calls once the project genre is confident /
     * processing completes. The runnable wraps {@link #resolveProjectSoundscapeSync(int)} in a
     * try/catch so a resolution failure is logged but never crashes the shared write executor
     * (the returned unowned set is discarded — callers that need it use the sync core directly).
     */
    public void resolveProjectSoundscapeAsync(int projectId) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try {
                resolveProjectSoundscapeSync(projectId);
            } catch (RuntimeException e) {
                Log.e(TAG, "Soundscape resolution failed for project " + projectId, e);
            }
        });
    }
}
