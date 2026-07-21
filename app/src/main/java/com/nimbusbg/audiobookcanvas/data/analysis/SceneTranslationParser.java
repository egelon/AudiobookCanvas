package com.nimbusbg.audiobookcanvas.data.analysis;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PURE parser for the per-scene translation response
 * (see {@code GptApiRepository.translateScene} + {@code SceneTranslationResponseSchema}).
 *
 * <p>The model returns {@code {"translations":[{id,text}...], "glossary_additions":
 * [{source,rendering}...]}}. This class turns that into an id-keyed map of trimmed
 * translations plus the new glossary pairs, validating the response against the
 * caller's expected line ids.
 *
 * <h3>ALL-OR-NOTHING caller contract</h3>
 * A scene's translation is only usable as a whole: {@link Result#complete} is
 * {@code true} iff EVERY expected id has a NON-BLANK translation and NO unexpected
 * ids appear. An incomplete result must be REJECTED upstream (retry / mark ERROR) —
 * callers must never partially persist {@link Result#translationsById} from an
 * incomplete result. Unexpected ids are dropped (with a problem note) rather than
 * kept, so the map only ever contains expected ids.
 *
 * <p>Tolerance follows {@code ChunkExtractionParser}: the outer object is parsed
 * leniently in a try/catch (malformed JSON yields {@code complete == false} plus a
 * problem, never a throw), and each array item is validated in isolation — one bad
 * item never loses the others. Null-safe on every input.
 *
 * <p>No Android, no Room, no IO — fully unit-testable on the JVM.
 */
public final class SceneTranslationParser {

    private static final String TRANSLATIONS = "translations";
    private static final String GLOSSARY_ADDITIONS = "glossary_additions";

    private SceneTranslationParser() {
    }

    /**
     * Parse the assistant's JSON content for one scene-translation call.
     *
     * @param responseContent the raw assistant JSON content string (may be null/blank)
     * @param expectedIds     the ids of the lines that were sent for translation
     *                        (null is treated as empty)
     * @return never null; see the class javadoc for the all-or-nothing contract
     */
    public static Result parse(String responseContent, Set<Integer> expectedIds) {
        Result out = new Result();
        Set<Integer> expected = (expectedIds == null)
                ? Collections.<Integer>emptySet() : expectedIds;

        if (responseContent == null || responseContent.trim().isEmpty()) {
            out.problems.add("response content is null or blank");
            return out;
        }

        JsonObject root;
        try {
            root = JsonParser.parseString(responseContent).getAsJsonObject();
        } catch (Exception ex) {
            // Outer object is not valid JSON / not an object: nothing is recoverable.
            out.problems.add("response is not a JSON object");
            return out;
        }

        boolean unexpectedSeen = parseTranslations(root, expected, out);
        parseGlossaryAdditions(root, out);

        out.complete = !unexpectedSeen && out.translationsById.keySet().containsAll(expected);
        return out;
    }

    /**
     * Fill {@code out.translationsById} from the {@code translations} array.
     * Returns true when at least one UNEXPECTED id appeared (dropped + noted).
     */
    private static boolean parseTranslations(JsonObject root, Set<Integer> expected, Result out) {
        boolean unexpectedSeen = false;

        JsonElement el = root.get(TRANSLATIONS);
        if (el == null || el.isJsonNull() || !el.isJsonArray()) {
            out.problems.add("'translations' is missing or not an array");
            return false;
        }

        for (JsonElement item : el.getAsJsonArray()) {
            // Per-item isolation: one malformed entry never loses the others.
            int id;
            String text;
            try {
                JsonObject obj = item.getAsJsonObject();
                id = obj.get("id").getAsInt();
                JsonElement textEl = obj.get("text");
                text = (textEl == null || textEl.isJsonNull()) ? null : textEl.getAsString();
            } catch (Exception ex) {
                out.problems.add("malformed translations item skipped: " + item);
                continue;
            }

            if (!expected.contains(id)) {
                unexpectedSeen = true;
                out.problems.add("unexpected id " + id + " dropped");
                continue;
            }
            if (text == null || text.trim().isEmpty()) {
                out.problems.add("blank translation for id " + id);
                continue; // id stays missing -> complete == false
            }
            if (out.translationsById.containsKey(id)) {
                out.problems.add("duplicate id " + id + " ignored (kept first)");
                continue;
            }
            out.translationsById.put(id, text.trim());
        }
        return unexpectedSeen;
    }

    /**
     * Fill {@code out.glossaryAdditions} from the {@code glossary_additions} array.
     * An absent/empty array is legitimate (the model introduced no new renderings)
     * and never affects {@link Result#complete}.
     */
    private static void parseGlossaryAdditions(JsonObject root, Result out) {
        JsonElement el = root.get(GLOSSARY_ADDITIONS);
        if (el == null || el.isJsonNull()) {
            return; // absent is fine
        }
        if (!el.isJsonArray()) {
            out.problems.add("'glossary_additions' is not an array");
            return;
        }
        for (JsonElement item : el.getAsJsonArray()) {
            try {
                JsonObject obj = item.getAsJsonObject();
                JsonElement sourceEl = obj.get("source");
                JsonElement renderingEl = obj.get("rendering");
                String source = (sourceEl == null || sourceEl.isJsonNull())
                        ? null : sourceEl.getAsString();
                String rendering = (renderingEl == null || renderingEl.isJsonNull())
                        ? null : renderingEl.getAsString();
                if (source == null || source.trim().isEmpty()
                        || rendering == null || rendering.trim().isEmpty()) {
                    out.problems.add("blank glossary addition skipped: " + item);
                    continue;
                }
                out.glossaryAdditions.put(source.trim(), rendering.trim());
            } catch (Exception ex) {
                out.problems.add("malformed glossary_additions item skipped: " + item);
            }
        }
    }

    // ------------------------------------------------------------------
    // Result
    // ------------------------------------------------------------------

    /**
     * The parsed scene translation. {@link #complete} implements the all-or-nothing
     * per-scene contract (class javadoc): when false, callers must reject the whole
     * result — never persist a subset of {@link #translationsById}. All collections
     * are never null; iteration order follows the response.
     */
    public static final class Result {
        /** Trimmed translation per expected line id; only expected ids ever appear. */
        public final Map<Integer, String> translationsById = new LinkedHashMap<>();
        /** New source→rendering glossary pairs introduced in this scene (may be empty). */
        public final Map<String, String> glossaryAdditions = new LinkedHashMap<>();
        /** True iff every expected id has a non-blank translation and no unexpected ids appeared. */
        public boolean complete;
        /** Human-readable notes for everything skipped, dropped or malformed. Never null. */
        public final List<String> problems = new ArrayList<>();
    }
}
