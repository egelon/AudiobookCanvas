package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterLineDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.LineTranslationDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectProcessingStateDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin persistence façade over the Phase-6 translation overlay (2026-07-04 scene-anchored
 * plan, amendment D): per-line {@link LineTranslation} rows addressed by project + half-open
 * byte span + target language, and the per-language translation glossary carried forward
 * scene-to-scene on {@link ProjectProcessingState#getTranslationGlossaryJson()}.
 *
 * <p>NO LLM calls live here — {@code GptApiRepository.translateScene} owns the network side;
 * this class only reads/writes what that call consumes and produces.</p>
 *
 * <p><b>Every method is SYNCHRONOUS</b> (the sanctioned must-run-on-a-background-executor
 * sub-pattern, cf. {@code ProcessingStateRepository#getByProjectIdSync}): callers are already
 * on a background/DB executor (e.g. inside a {@code SceneAudioOrchestrator} job) and invoke
 * these directly. Never call from the main thread.</p>
 *
 * <p><b>Glossary JSON layout</b> ({@code translation_glossary_json}): one JSON object keyed
 * BY LANGUAGE, each language holding its own flat term→rendering map —
 * {@code {"bg_BG": {"Elena": "Елена", ...}, "fr_FR": {...}}}. Merges are first-rendering-wins:
 * once a term has a rendering for a language, later conflicting additions are ignored, so a
 * character's name never flips spelling mid-book.</p>
 */
public class TranslationRepository {

    private static final Gson GSON = new Gson();

    private final AudiobookProjectDatabase database;
    private final CharacterLineDao characterLineDao;
    private final LineTranslationDao lineTranslationDao;
    private final ProjectProcessingStateDao projectProcessingStateDao;

    public TranslationRepository(Application application) {
        this(AudiobookProjectDatabase.getInstance(application));
    }

    /** Over a given database (tests: an in-memory one). */
    TranslationRepository(AudiobookProjectDatabase database) {
        this.database = database;
        characterLineDao = database.characterLineDao();
        lineTranslationDao = database.lineTranslationDao();
        projectProcessingStateDao = database.projectProcessingStateDao();
    }

    /**
     * True iff EVERY line of {@code projectId} overlapping the byte range
     * {@code [start, end)} has a {@link LineTranslation} row for {@code lang} — the derived
     * "scene is translated" status (never stored). The unique {@code (line_id, lang)} index
     * guarantees at most one translation row per line, so a straight count comparison is
     * exact. A range with no lines at all counts as fully translated (nothing to translate).
     *
     * <p>Synchronous — must run on a background executor, never the main thread.</p>
     */
    public boolean isRangeFullyTranslatedSync(int projectId, long start, long end, String lang) {
        List<CharacterLine> lines = characterLineDao.getLinesInRangeSync(projectId, start, end);
        int translated = lineTranslationDao.countForRangeSync(projectId, start, end, lang);
        return translated == lines.size();
    }

    /**
     * The {@code lang} translations of every line of {@code projectId} overlapping
     * {@code [start, end)}, as line-id → translated text, in source order.
     *
     * <p>Synchronous — must run on a background executor, never the main thread.</p>
     */
    public Map<Integer, String> getTranslationsForRangeSync(int projectId, long start, long end,
                                                            String lang) {
        Map<Integer, String> byLineId = new LinkedHashMap<>();
        for (LineTranslation row : lineTranslationDao.getForRangeSync(projectId, start, end, lang)) {
            byLineId.put(row.getLineId(), row.getText());
        }
        return byLineId;
    }

    /**
     * Persist one scene's translation rows. {@code BaseDao.insert} is
     * {@code OnConflictStrategy.REPLACE} against the unique {@code (line_id, lang)} index,
     * so re-persisting a scene's translations is idempotent.
     *
     * <p>Synchronous — must run on a background executor, never the main thread.</p>
     */
    public void persistSceneTranslationsSync(List<LineTranslation> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        lineTranslationDao.insert(rows);
    }

    /**
     * The carried-forward glossary for {@code lang} as a JSON object string (the per-language
     * sub-object of {@code translation_glossary_json}), e.g. {@code {"Elena":"Елена"}} —
     * {@code "{}"} when the project has no state row, no glossary, or a malformed one.
     * Feed this verbatim into the scene translation prompt.
     *
     * <p>Synchronous — must run on a background executor, never the main thread.</p>
     */
    public String getGlossaryJsonSync(int projectId, String lang) {
        return extractLangGlossary(projectProcessingStateDao.getGlossaryJson(projectId), lang);
    }

    /**
     * Merge a scene's {@code glossary_additions} into the persisted glossary for
     * {@code lang}. First rendering WINS: additions whose term already has a rendering are
     * ignored (consistency over recency); other languages' maps are untouched. Creates the
     * project's {@link ProjectProcessingState} row when none exists yet (fresh rows are
     * keyed on {@code project_id}, cf. {@code ProcessingStateRepository}).
     *
     * <p>Writes ONLY the glossary column (and {@code updated_at}). The rest of the row is the
     * chunk driver's carry-forward state, written on another thread while scene jobs run: a
     * whole-row write here would put back the genre and chunk cursor this method read a moment
     * earlier. The read, the merge and the write are one transaction, because two scene jobs
     * run at a time and each may merge its scene's additions.</p>
     *
     * <p>Synchronous — must run on a background executor, never the main thread.</p>
     */
    public void mergeGlossarySync(int projectId, String lang, Map<String, String> additions) {
        database.runInTransaction(() -> {
            String merged = mergeGlossaryJson(
                    projectProcessingStateDao.getGlossaryJson(projectId), lang, additions);
            projectProcessingStateDao.saveGlossary(projectId, merged, System.currentTimeMillis());
        });
    }

    // ---------------------------------------------------------------------------------------
    // Pure JSON-merge logic — package-visible statics so they're JVM-testable without Room
    // (see TranslationRepositoryGlossaryTest).
    // ---------------------------------------------------------------------------------------

    /**
     * The {@code lang} sub-object of the stored glossary JSON as a compact JSON string,
     * {@code "{}"} when absent/malformed. Pure.
     */
    static String extractLangGlossary(String storedJson, String lang) {
        JsonObject root = parseObjectOrEmpty(storedJson);
        JsonElement langEl = root.get(lang);
        if (langEl != null && langEl.isJsonObject()) {
            return GSON.toJson(langEl);
        }
        return "{}";
    }

    /**
     * Merge {@code additions} into {@code storedJson}'s map for {@code lang} and return the
     * new FULL glossary JSON (all languages). Existing renderings win — a term already
     * present in the stored language map keeps its stored rendering, conflicting additions
     * are dropped. Null/blank/malformed {@code storedJson} is treated as an empty glossary,
     * never a throw. Pure.
     */
    static String mergeGlossaryJson(String storedJson, String lang, Map<String, String> additions) {
        JsonObject root = parseObjectOrEmpty(storedJson);
        JsonElement langEl = root.get(lang);
        JsonObject langMap = (langEl != null && langEl.isJsonObject())
                ? langEl.getAsJsonObject() : new JsonObject();
        if (additions != null) {
            for (Map.Entry<String, String> addition : additions.entrySet()) {
                String term = addition.getKey();
                String rendering = addition.getValue();
                if (term == null || term.isEmpty() || rendering == null) {
                    continue;
                }
                if (!langMap.has(term)) { // first rendering sticks
                    langMap.addProperty(term, rendering);
                }
            }
        }
        root.add(lang, langMap);
        return GSON.toJson(root);
    }

    /** Lenient parse: null/blank/malformed/non-object input → empty object, never a throw. */
    private static JsonObject parseObjectOrEmpty(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new JsonObject();
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (parsed.isJsonObject()) {
                return parsed.getAsJsonObject();
            }
        } catch (RuntimeException ignored) {
            // JsonSyntaxException and friends — a corrupt glossary must never kill a job.
        }
        return new JsonObject();
    }
}
