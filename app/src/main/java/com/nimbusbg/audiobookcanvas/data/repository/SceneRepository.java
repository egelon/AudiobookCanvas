package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithTextBlocksDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneCharacterCrossRef;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;
import com.nimbusbg.audiobookcanvas.util.MoodVocabulary;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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

    public SceneRepository(Application application) {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        sceneDao = database.sceneDao();
        projectWithTextBlocksDao = database.projectWithTextBlocksDao();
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
