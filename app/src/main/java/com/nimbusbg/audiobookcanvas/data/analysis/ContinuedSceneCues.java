package com.nimbusbg.audiobookcanvas.data.analysis;

import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sound cues of a scene that a new chunk CONTINUES (it was open at the previous chunk's end): the
 * stored scene's cues (the earlier part, anchored in earlier chunks) merged with the new chunk's cues for
 * its part, which begins at byte {@code continuationFrom}.
 *
 * <p>Only TIMED cue lists are merged (either side has a {@link CueTiming}): without timing the new chunk's
 * cues replace the stored ones, as before (a failed timing pass). Rules, by key:</p>
 * <ul>
 *   <li>Beds: the stored beds first, in order. A bed in both keeps the stored cue and its {@code from};
 *       its {@code until} becomes the new part's (absent = it plays on). A bed only in the new part is
 *       added and, when it has no {@code from}, starts at {@code continuationFrom}, except a setting bed
 *       (the place) when the stored part has one: a scene has one place.</li>
 *   <li>One-shots: the stored ones first; one in both keeps the stored cue with the moments of both
 *       (duplicates dropped); one only in the new part is added.</li>
 * </ul>
 * Idempotent: merging the same new part again changes nothing (a retried chunk). Caps are the selection's
 * ({@link SoundscapeSelector}). Pure; never throws (malformed input gives the new cues unchanged).
 */
public final class ContinuedSceneCues {

    private ContinuedSceneCues() {
    }

    @Nullable
    public static String merge(@Nullable String storedJson, @Nullable String newJson, long continuationFrom) {
        JsonArray stored = array(storedJson), fresh = array(newJson);
        if (stored == null || fresh == null || (!timed(stored) && !timed(fresh))) {
            return newJson;
        }
        Map<String, JsonObject> beds = new LinkedHashMap<>(), shots = new LinkedHashMap<>();
        boolean hasPlace = false;
        for (JsonElement e : stored) {
            JsonObject c = e.getAsJsonObject().deepCopy();
            String key = string(c, "key"), role = string(c, "role");
            if ("bed".equals(role) && !beds.containsKey(key)) {
                beds.put(key, c);
                hasPlace |= SemanticVocabulary.isSettingKey(key);
            } else if ("oneshot".equals(role) && !shots.containsKey(key)) {
                shots.put(key, c);
            }
        }
        for (JsonElement e : fresh) {
            JsonObject c = e.getAsJsonObject();
            String key = string(c, "key"), role = string(c, "role");
            if ("bed".equals(role)) {
                JsonObject old = beds.get(key);
                if (old != null) {
                    old.remove("until");
                    if (c.has("until")) {
                        old.add("until", c.get("until").deepCopy());
                    }
                } else if (!(hasPlace && SemanticVocabulary.isSettingKey(key))) {
                    JsonObject add = c.deepCopy();
                    if (!add.has("from")) {
                        JsonArray at = new JsonArray();
                        at.add(continuationFrom);
                        at.add(continuationFrom);
                        add.add("from", at);
                    }
                    beds.put(key, add);
                }
            } else if ("oneshot".equals(role)) {
                JsonObject old = shots.get(key);
                if (old == null) {
                    shots.put(key, c.deepCopy());
                } else if (c.has("at") && c.get("at").isJsonArray()) {
                    JsonArray at = old.has("at") && old.get("at").isJsonArray()
                            ? old.getAsJsonArray("at") : new JsonArray();
                    for (JsonElement s : c.getAsJsonArray("at")) {
                        if (!at.contains(s)) {
                            at.add(s.deepCopy());
                        }
                    }
                    old.add("at", at);
                }
            }
        }
        JsonArray out = new JsonArray();
        List<JsonObject> all = new ArrayList<>(beds.values());
        all.addAll(shots.values());
        for (JsonObject c : all) {
            out.add(c);
        }
        return out.toString();
    }

    private static boolean timed(JsonArray cues) {
        for (JsonElement e : cues) {
            if (CueTiming.fromCue(e.getAsJsonObject()) != null) {
                return true;
            }
        }
        return false;
    }

    /** The cue objects of {@code json}; null when it is not an array of objects. */
    @Nullable
    private static JsonArray array(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement e = JsonParser.parseString(json);
            if (!e.isJsonArray()) {
                return null;
            }
            for (JsonElement c : e.getAsJsonArray()) {
                if (!c.isJsonObject()) {
                    return null;
                }
            }
            return e.getAsJsonArray();
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static String string(JsonObject c, String field) {
        JsonElement e = c.get(field);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }
}
