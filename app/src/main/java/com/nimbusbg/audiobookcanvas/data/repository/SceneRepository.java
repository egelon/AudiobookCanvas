package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.analysis.ContinuedSceneCues;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.BookSourceDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithTextBlocksDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneCharacterCrossRef;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;
import com.nimbusbg.audiobookcanvas.util.MoodVocabulary;
import com.nimbusbg.audiobookcanvas.util.SceneTiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Persists analyzer-produced {@link SceneDraft}s as {@link Scene} rows.
 *
 * <p><b>Idempotency.</b> Re-running analysis over an offset range must not duplicate
 * scenes. {@link #persistScenes} first DELETEs every existing scene overlapping the
 * window the drafts cover ({@code [min(start), max(end))}) and then inserts the fresh
 * set, so any number of re-runs over the same window converge to the same rows.
 *
 * <p><b>Derivation.</b> The {@code primary}/{@code secondary} atmosphere families and
 * the discrete {@code intensity_level} are derived HERE from the draft's
 * valence/arousal via the pure {@link MoodVocabulary} helper — analyzers emit only
 * V-A (+ optional description/participants). This keeps the free on-device analyzer
 * (task 09) and the LLM analyzer (task 10) consistent.
 *
 * <p>Async/IO follows the repository convention: work runs on
 * {@link AudiobookProjectDatabase#databaseWriteExecutor} and results return via a
 * listener. {@link #buildSceneUid(int, String, String)} is a pure static helper so it
 * can be unit-tested without Room.
 */
public class SceneRepository {

    private final SceneDao sceneDao;
    private final ProjectWithTextBlocksDao projectWithTextBlocksDao;
    private final BookSourceDao bookSourceDao;

    public SceneRepository(Application application) {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        sceneDao = database.sceneDao();
        projectWithTextBlocksDao = database.projectWithTextBlocksDao();
        bookSourceDao = database.bookSourceDao();
    }

    // ------------------------------------------------------------------
    // Pure static helper (unit-testable — no Context, no Room)
    // ------------------------------------------------------------------

    /**
     * Build the stable, deterministic {@code scene_uid} from a persisted scene's row
     * id and its derived atmosphere families.
     *
     * <p>Format: {@code "scene_" + id + "_" + primary + "_" + secondary}, then
     * sanitized so the result is a safe identifier: the whole assembled string is
     * lowercased and every run of non-alphanumeric characters is collapsed to a
     * single {@code "_"}. Already-clean input (lowercase families, no spaces) is
     * unchanged. {@code null} families are treated as the empty string.
     *
     * <p>Examples:
     * <ul>
     *   <li>{@code buildSceneUid(7, "Epic Combat", "High Tension")} →
     *       {@code "scene_7_epic_combat_high_tension"}</li>
     *   <li>{@code buildSceneUid(1, "a--b", "c!@d")} → {@code "scene_1_a_b_c_d"}</li>
     *   <li>{@code buildSceneUid(3, "calm", "tender")} → {@code "scene_3_calm_tender"}</li>
     * </ul>
     */
    public static String buildSceneUid(int id, String primary, String secondary) {
        String raw = "scene_" + id + "_"
                + (primary == null ? "" : primary) + "_"
                + (secondary == null ? "" : secondary);
        return raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
    }

    // ------------------------------------------------------------------
    // Async/DB surface
    // ------------------------------------------------------------------

    /**
     * The project's scenes ordered by {@code start_offset}, as observable Room
     * {@link androidx.lifecycle.LiveData} — the backing stream of the Phase-3 scene
     * review list.
     */
    public androidx.lifecycle.LiveData<List<Scene>> getScenesLive(int projectId) {
        return sceneDao.getScenesByProjectId(projectId);
    }

    /**
     * Idempotently persist {@code drafts} as {@link Scene} rows for {@code projectId}.
     *
     * <p>Steps (all on the DB write executor, as one runnable):
     * <ol>
     *   <li>Compute the covered window {@code [min(start), max(end))} and
     *       {@link SceneDao#deleteScenesInRange delete} every overlapping existing
     *       scene FIRST (idempotency).</li>
     *   <li>For each draft, derive {@code primary}/{@code secondary} atmosphere via
     *       {@link MoodVocabulary#atmospherePair} and {@code intensity_level} via
     *       {@link MoodVocabulary#intensityLevel}, then insert the {@link Scene}.</li>
     *   <li>After insert, set {@code scene_uid = buildSceneUid(id, primary, secondary)}
     *       and update the row.</li>
     *   <li>Insert {@link SceneCharacterCrossRef} rows for any supplied participants
     *       (ids used directly; names resolved against the project roster).</li>
     * </ol>
     *
     * <p>Reports the inserted scene row ids via {@code listener}.
     *
     * @param bookSourceId stamped on each scene (FK → {@code bookSource})
     * @param analysisSource provenance tag stored on each scene (e.g. {@code "ondevice"} / {@code "llm"})
     */
    /**
     * Each CONTINUED draft ({@code continuationFrom >= 0}) takes the stored earlier part's sound cues merged
     * with its own ({@link ContinuedSceneCues#merge}). The earlier part is the stored scene that starts where
     * the draft starts, else the one whose span holds that byte: tiling may have moved its start (a leading
     * gap extends the first scene back to 0). Pure over its arguments; mutates the drafts' cue JSON only.
     */
    static void mergeContinuedCues(List<SceneDraft> drafts, List<Scene> stored) {
        if (drafts == null || stored == null) { return; }
        for (SceneDraft d : drafts) {
            if (d.getContinuationFrom() < 0) { continue; }
            Scene part = null;
            for (Scene old : stored) {
                if (old.getStartOffset() == d.getStartOffset()) { part = old; break; }
                if (part == null && old.getStartOffset() <= d.getStartOffset()
                        && d.getStartOffset() < old.getEndOffset()) {
                    part = old;
                }
            }
            if (part != null) {
                d.setSoundCuesJson(ContinuedSceneCues.merge(
                        part.getSoundCuesJson(), d.getSoundCuesJson(), d.getContinuationFrom()));
            }
        }
    }

    public void persistScenes(int projectId, int bookSourceId, List<SceneDraft> drafts,
                              String analysisSource, InsertedMultipleItemsListener listener) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            List<Long> insertedIds = new ArrayList<>();

            if (drafts != null && !drafts.isEmpty()) {
                // 1) Idempotency: clear the exact window the drafts cover, then re-insert.
                long minStart = Long.MAX_VALUE;
                long maxEnd = Long.MIN_VALUE;
                for (SceneDraft d : drafts) {
                    if (d.getStartOffset() < minStart) { minStart = d.getStartOffset(); }
                    if (d.getEndOffset() > maxEnd) { maxEnd = d.getEndOffset(); }
                }
                // A continued scene: merge the stored earlier part's timed sound cues into the
                // draft before that row is replaced (ContinuedSceneCues; untimed lists unchanged).
                for (SceneDraft d : drafts) {
                    if (d.getContinuationFrom() >= 0) {
                        mergeContinuedCues(drafts, sceneDao.getScenesByProjectIdSync(projectId));
                        break;
                    }
                }
                sceneDao.deleteScenesInRange(projectId, minStart, maxEnd);

                for (SceneDraft draft : drafts) {
                    // 2) Derive atmosphere families + intensity from V-A (pure helper).
                    String[] pair = MoodVocabulary.atmospherePair(
                            draft.getValence(), draft.getArousal());
                    String primary = pair[0];
                    String secondary = pair[1];
                    int intensity = MoodVocabulary.intensityLevel(draft.getArousal());

                    Scene scene = new Scene(projectId, bookSourceId,
                            draft.getStartOffset(), draft.getEndOffset());
                    scene.setValence(draft.getValence());
                    scene.setArousal(draft.getArousal());
                    scene.setPrimaryAtmosphere(primary);
                    scene.setSecondaryAtmosphere(secondary);
                    scene.setIntensityLevel(intensity);
                    scene.setDescription(draft.getDescription());
                    scene.setSoundCuesJson(draft.getSoundCuesJson());
                    scene.setPovCharacterName(draft.getPovCharacter());
                    scene.setAnalysisSource(analysisSource);

                    // 3) Insert with empty uid, then stamp the id-derived uid and update.
                    int sceneId = (int) sceneDao.insert(scene);
                    scene.setId(sceneId);
                    scene.setSceneUid(buildSceneUid(sceneId, primary, secondary));
                    sceneDao.update(scene);
                    insertedIds.add((long) sceneId);

                    // 4) Participants → crossref rows.
                    List<SceneCharacterCrossRef> crossRefs =
                            resolveCrossRefs(projectId, sceneId, draft);
                    if (!crossRefs.isEmpty()) {
                        sceneDao.insertSceneCharacterCrossRefs(crossRefs);
                    }
                }
            }

            if (listener != null) {
                listener.onInsert(insertedIds);
            }
        });
    }

    /**
     * SYNCHRONOUS scene-tiling repair for one project — a sanctioned
     * must-run-on-executor helper (data/CLAUDE.md): callers already on
     * {@link AudiobookProjectDatabase#databaseWriteExecutor} invoke it directly;
     * NEVER call it from the main thread.
     *
     * <p>Loads the project's scenes ({@link SceneDao#getScenesByProjectIdSync}),
     * snapshots each row's {@code (start, end)} by id, runs
     * {@link SceneTiler#repair(List, long)} over {@code [0, frontierEnd)}, then
     * reconciles the rows with the repaired tiling:
     * <ul>
     *   <li>scenes absent from the repaired result are DELETEd,</li>
     *   <li>scenes whose offsets changed are UPDATEd,</li>
     *   <li>untouched rows are left alone (idempotent for an already-valid tiling).</li>
     * </ul>
     *
     * <p><b>Precondition:</b> {@code frontierEnd} must be {@code >=} the maximum
     * persisted scene end for the project — callers pass the processed frontier
     * mid-extraction, or {@code BookSource.byte_length} at completion. The tiler
     * CLAMPS spans to {@code [0, frontierEnd]}, so a stale (too-small) frontier
     * would truncate or drop legitimate scenes beyond it. Defensively, a
     * non-positive {@code frontierEnd} is treated as a caller error and writes
     * nothing (returning 0) rather than letting the tiler's degenerate-input rule
     * delete every scene.
     *
     * @param projectId   the project whose scenes are tiled
     * @param frontierEnd the tiling target's exclusive end in UTF-8 bytes (the
     *                    processed frontier, or the book's byte length)
     * @return the number of rows written (updates + deletes); 0 when there are no
     *         scenes, nothing changed, or {@code frontierEnd <= 0}
     */
    public int tileScenesSync(int projectId, long frontierEnd) {
        List<Scene> scenes = sceneDao.getScenesByProjectIdSync(projectId);
        if (scenes == null || scenes.isEmpty() || frontierEnd <= 0) {
            return 0;
        }

        // Snapshot (id -> start,end) BEFORE repair: SceneTiler mutates offsets in place.
        Map<Integer, long[]> before = new HashMap<>();
        for (Scene s : scenes) {
            before.put(s.getId(), new long[]{s.getStartOffset(), s.getEndOffset()});
        }

        List<Scene> repaired = SceneTiler.repair(scenes, frontierEnd);

        Set<Integer> survivorIds = new HashSet<>();
        List<Scene> toUpdate = new ArrayList<>();
        for (Scene s : repaired) {
            survivorIds.add(s.getId());
            long[] old = before.get(s.getId());
            if (old == null || old[0] != s.getStartOffset() || old[1] != s.getEndOffset()) {
                toUpdate.add(s);
            }
        }

        // Rows dropped by the tiler. @Delete matches by primary key, so the in-place
        // offset mutation of dropped scenes is irrelevant here.
        List<Scene> toDelete = new ArrayList<>();
        for (Scene s : scenes) {
            if (!survivorIds.contains(s.getId())) {
                toDelete.add(s);
            }
        }

        int written = 0;
        if (!toUpdate.isEmpty()) {
            written += sceneDao.update(toUpdate);
        }
        if (!toDelete.isEmpty()) {
            written += sceneDao.delete(toDelete);
        }
        return written;
    }

    /**
     * Async end-of-extraction tiling pass: fetch the project's {@link BookSource} on the
     * write executor and run {@link #tileScenesSync} over the FULL book,
     * {@code [0, byte_length)} — the pass that guarantees complete tiling once every chunk
     * has been extracted (mid-run passes only tile up to the processed frontier). No-op
     * when the project has no source. Best-effort: a tiling failure is logged, never
     * thrown, and {@code then} (nullable) ALWAYS runs afterwards on the executor so
     * downstream work (e.g. soundscape resolution) is strictly ordered after the tiling.
     */
    public void tileProjectToSourceLength(int projectId, Runnable then) {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try {
                BookSource source = bookSourceDao.getByProjectId(projectId);
                if (source != null) {
                    tileScenesSync(projectId, source.getByteLength());
                }
            } catch (Exception e) {
                android.util.Log.e("SceneRepository",
                        "final scene tiling failed for project " + projectId, e);
            }
            if (then != null) {
                then.run();
            }
        });
    }

    /**
     * Resolve a draft's participants into {@link SceneCharacterCrossRef} rows for a
     * persisted scene. Explicit ids are used directly; names are resolved against the
     * project's roster ({@link ProjectWithTextBlocksDao#getCharacterByNameAndProject}).
     * Unknown names are skipped. Duplicate character ids are de-duplicated so the
     * composite PK never collides within one scene.
     */
    private List<SceneCharacterCrossRef> resolveCrossRefs(int projectId, int sceneId,
                                                          SceneDraft draft) {
        List<SceneCharacterCrossRef> crossRefs = new ArrayList<>();
        List<Integer> seen = new ArrayList<>();

        if (draft.getParticipantIds() != null) {
            for (Integer cid : draft.getParticipantIds()) {
                if (cid != null && !seen.contains(cid)) {
                    seen.add(cid);
                    crossRefs.add(new SceneCharacterCrossRef(sceneId, cid));
                }
            }
        }

        if (draft.getParticipantNames() != null) {
            for (String name : draft.getParticipantNames()) {
                if (name == null || name.trim().isEmpty()) { continue; }
                StoryCharacter c =
                        projectWithTextBlocksDao.getCharacterByNameAndProject(projectId, name.trim());
                if (c != null && !seen.contains(c.getId())) {
                    seen.add(c.getId());
                    crossRefs.add(new SceneCharacterCrossRef(sceneId, c.getId()));
                }
            }
        }

        return crossRefs;
    }
}
