package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The sound-timing pass (pass 7): WHERE in the text each scene's sounds are heard. Port of the lab's
 * {@code lab/timing.py} with the options of {@code variants/timing/v11} (cloud) and {@code v11i} (on-device)
 * fixed in code; scored in the lab against hand-labelled gold in English and Bulgarian (LEDGER rows 53-66).
 *
 * <p>The chunk is shown as sentence units ({@link ChainUnits}) grouped under the assembled scenes. Per scene the
 * model gets one slot per LAYERED bed (every non-mood bed but the overall one, which plays the whole scene) for the
 * first unit that describes it, one optional new bed that begins partway, and a list of up to 8 one-moment sounds
 * with the unit each is heard at. {@link #toCues} then rewrites each scene's {@code sound_cues}: a layered bed gets
 * {@code from}/{@code until} (the UTF-8 byte span, in the chunk text, of the unit it starts/stops at) when that is
 * inside the scene, a one-shot gets {@code at} (the spans of its units), at most {@link #ONESHOT_CAP} one-shot keys,
 * characters' body and voice sounds removed. Every rule works on keys and positions only: language-generic.</p>
 *
 * <p>Decode options: {@code onDevice} adds the lab's {@code drop_undescribed} (a layered bed the model says no unit
 * describes is dropped: on Gemma it removed only invented beds, on Nemotron it removed described ones too) and
 * {@code indoor_weather} (weather under a roof plays only from the sentence that brings it in). Pure Java.</p>
 */
final class ChainTiming
{
    private ChainTiming() { }

    static final int ONESHOT_CAP = 6;
    static final int FIND = 8;
    static final int MAX_TOKENS = 3000;
    static final String NOT_DESCRIBED = "not_described";
    static final String END_SENTINEL = "scene_end";

    static final Set<String> PLACE_KEYS = SemanticVocabulary.PLACE_KEYS;
    /** Event-type continuous sounds (the layered beds; the only keys a bed may start mid-scene with). */
    static final Set<String> LAYER_KEYS = SemanticVocabulary.LAYER_KEYS;
    /**
     * A character's own body or voice sound: never a sound effect (owner decision). Plus "none", as in the lab's
     * set (its label for gold events with no key), so a lax provider's "none" is dropped exactly as there.
     */
    static final Set<String> BODY_KEYS = withNone(SemanticVocabulary.BODY_KEYS);
    static final Set<String> WEATHER_KEYS = set("blizzard", "hail", "rain", "sandstorm", "snowfall", "storm", "wind");
    static final Set<String> INDOOR_KEYS = set("dungeon_cell", "interior_room", "library", "temple", "throne_room");
    /** One-moment keys that have a continuous form (the lab's CONTINUOUS_OF keys): such a bed may start late too. */
    static final Set<String> CONTINUOUS_KEYS = set("applause", "battle_cry", "cheer", "thunder", "vehicle_pass",
            "wind_gust");
    private static final Pattern UID = Pattern.compile("U[0-9]+");

    private static Set<String> withNone(Set<String> keys)
    {
        Set<String> out = new TreeSet<>(keys);
        out.add("none");
        return Collections.unmodifiableSet(out);
    }

    private static Set<String> set(String... keys)
    {
        return Collections.unmodifiableSet(new TreeSet<>(Arrays.asList(keys)));
    }

    /** The decode of one scene: one-shot hits (key, unit) in unit order and the beds, each with start/end unit or null. */
    static final class SceneTiming
    {
        final List<String> hitKeys = new ArrayList<>();
        final List<Integer> hitUnits = new ArrayList<>();
        final Map<String, Integer[]> beds = new LinkedHashMap<>();
    }

    // ---------------------------------------------------------------- scenes, units, cues

    /** [start, end] input lines per scene, made disjoint: a scene runs until the next one starts. */
    static List<int[]> sceneSpans(List<JsonObject> scenes)
    {
        List<int[]> out = new ArrayList<>();
        for (int k = 0; k < scenes.size(); k++)
        {
            int start = scenes.get(k).get("start_line").getAsInt();
            int end = k + 1 < scenes.size() ? scenes.get(k + 1).get("start_line").getAsInt() - 1
                    : scenes.get(k).get("end_line").getAsInt();
            out.add(new int[]{start, Math.max(start, end)});
        }
        return out;
    }

    /** Unit indices per scene; a unit belongs to the first scene whose line range holds its input line. */
    static List<List<Integer>> sceneUnits(List<ChainUnits.Unit> units, List<JsonObject> scenes)
    {
        List<int[]> spans = sceneSpans(scenes);
        List<List<Integer>> out = new ArrayList<>();
        for (int k = 0; k < spans.size(); k++) { out.add(new ArrayList<>()); }
        for (int u = 0; u < units.size(); u++)
        {
            int line = units.get(u).inputLine;
            for (int k = 0; k < spans.size(); k++)
            {
                if (spans.get(k)[0] <= line && line <= spans.get(k)[1])
                {
                    out.get(k).add(u);
                    break;
                }
            }
        }
        return out;
    }

    /** {one-shot keys, bed keys} of a scene: non-mood keys, one slot per key, in cue order. */
    static List<List<String>> sceneCues(JsonObject scene)
    {
        List<String> shots = new ArrayList<>(), beds = new ArrayList<>();
        JsonElement cues = scene.get("sound_cues");
        if (cues != null && cues.isJsonArray())
        {
            for (JsonElement e : cues.getAsJsonArray())
            {
                if (!e.isJsonObject()) { continue; }
                JsonObject c = e.getAsJsonObject();
                String key = ChainText.string(c, "key", "");
                if (key.isEmpty() || ChainPasses.MOOD_KEYS.contains(key)) { continue; }
                String role = ChainText.string(c, "role", "");
                if (role.equals("oneshot") && !shots.contains(key)) { shots.add(key); }
                else if (role.equals("bed") && !beds.contains(key)) { beds.add(key); }
            }
        }
        return Arrays.asList(shots, beds);
    }

    /** The overall bed: the first setting-type bed (a place key that is not an event-type one), else none. */
    static String overallBed(List<String> beds)
    {
        for (String b : beds)
        {
            if (PLACE_KEYS.contains(b) && !LAYER_KEYS.contains(b)) { return b; }
        }
        return null;
    }

    // ---------------------------------------------------------------- request

    static ChainPasses.Req build(List<ChainUnits.Unit> units, List<JsonObject> scenes, List<String> vocab)
    {
        List<List<Integer>> sus = sceneUnits(units, scenes);
        List<String> nonMood = new ArrayList<>(), oneshotKeys = new ArrayList<>();
        for (String key : vocab)
        {
            if (ChainPasses.MOOD_KEYS.contains(key)) { continue; }
            nonMood.add(key);
            if (!PLACE_KEYS.contains(key)) { oneshotKeys.add(key); }
        }
        List<String> parts = new ArrayList<>();
        JsonObject schemaProps = new JsonObject();
        for (int k = 0; k < sus.size(); k++)
        {
            List<Integer> us = sus.get(k);
            if (us.isEmpty()) { continue; }
            List<List<String>> sb = sceneCues(scenes.get(k));
            List<String> shots = sb.get(0), beds = sb.get(1);
            List<String> ids = new ArrayList<>();
            for (int u : us) { if (!units.get(u).speech) { ids.add(units.get(u).uid); } }
            if (ids.isEmpty()) { for (int u : us) { ids.add(units.get(u).uid); } }   // narration_only
            String overall = overallBed(beds);
            JsonObject slots = new JsonObject();
            List<String> names = new ArrayList<>();
            for (String key : beds)
            {
                if (key.equals(overall)) { continue; }
                List<String> first = new ArrayList<>(ids);
                first.add(NOT_DESCRIBED);
                List<String> end = new ArrayList<>();
                end.add(END_SENTINEL);
                end.addAll(ids);
                JsonObject bp = new JsonObject();
                bp.add("first", ChainText.enumOf(first));
                bp.add("end", ChainText.enumOf(end));
                slots.add("bed_" + key, ChainText.obj(bp));
                names.add("bed_" + key);
            }
            List<String> pool = new ArrayList<>();
            for (String key : vocab) { if (PLACE_KEYS.contains(key) && !beds.contains(key)) { pool.add(key); } }
            JsonObject nb = new JsonObject();
            nb.add("key", ChainText.enumOf(pool));
            nb.add("start", ChainText.enumOf(ids));
            JsonObject newBed = ChainText.type("array");
            newBed.add("items", ChainText.obj(nb));
            newBed.addProperty("maxItems", 1);
            slots.add("new_bed", newBed);
            JsonObject ev = new JsonObject();
            ev.add("at", ChainText.enumOf(ids));
            ev.add("key", ChainText.enumOf(oneshotKeys));
            JsonObject sounds = ChainText.type("array");
            sounds.add("items", ChainText.obj(ev));
            sounds.addProperty("maxItems", FIND);
            slots.add("sounds", sounds);
            StringBuilder rows = new StringBuilder();
            for (int u : us)
            {
                ChainUnits.Unit x = units.get(u);
                if (rows.length() > 0) { rows.append('\n'); }
                rows.append(x.uid).append(x.speech ? " (speech): " : " (narration): ").append(x.text);
            }
            parts.add("[scene_" + (k + 1) + "] " + ChainText.string(scenes.get(k), "description", "")
                    + "\noverall bed: " + (overall == null ? "(none)" : overall)
                    + "\nother beds: " + (names.isEmpty() ? "(none chosen)" : String.join(", ", names))
                    + "\npreferred one-shots: " + (shots.isEmpty() ? "(none)" : String.join(", ", shots))
                    + "\n" + rows);
            schemaProps.add("scene_" + (k + 1), ChainText.obj(slots));
        }
        String user = ChainText.fill(ChainPrompts.TIMING_USER, "scenes", String.join("\n\n", parts));
        String system = ChainText.fill(ChainPrompts.TIMING_SYSTEM, "vocab", String.join(", ", oneshotKeys));
        return new ChainPasses.Req("timing", system, user, ChainText.obj(schemaProps), MAX_TOKENS);
    }

    // ---------------------------------------------------------------- decode

    /** "U017" -> 17; a sentinel or anything malformed -> null. */
    static Integer idx(JsonElement e)
    {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) { return null; }
        String s = e.getAsString();
        if (!UID.matcher(s).matches()) { return null; }
        try
        {
            return Integer.parseInt(s.substring(1));
        }
        catch (NumberFormatException ex)
        {
            return null;
        }
    }

    private static JsonObject o(JsonElement e)
    {
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }

    private static List<JsonObject> objects(JsonElement e)
    {
        List<JsonObject> out = new ArrayList<>();
        if (e != null && e.isJsonArray())
        {
            for (JsonElement x : e.getAsJsonArray()) { if (x.isJsonObject()) { out.add(x.getAsJsonObject()); } }
        }
        return out;
    }

    private static String stringOrNull(JsonElement e)
    {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    /** One {@link SceneTiming} per scene, null for a scene with no units (the request did not ask about it). */
    static List<SceneTiming> decode(JsonObject data, List<ChainUnits.Unit> units, List<JsonObject> scenes,
                                    boolean onDevice)
    {
        List<List<Integer>> sus = sceneUnits(units, scenes);
        List<SceneTiming> out = new ArrayList<>();
        for (int k = 0; k < sus.size(); k++)
        {
            List<Integer> us = sus.get(k);
            if (us.isEmpty())
            {
                out.add(null);
                continue;
            }
            Set<Integer> ids = new HashSet<>(us);
            int first = Collections.min(us);
            JsonObject sk = scenes.get(k);
            // a scene continuing one open at the chunk start: its first unit here is not the scene's opening
            boolean cont = ChainPasses.truthy(sk.get("continues_open"));
            List<List<String>> sb = sceneCues(sk);
            List<String> shots = sb.get(0), beds = sb.get(1);
            String overall = overallBed(beds);
            JsonObject x = o(data.get("scene_" + (k + 1)));
            SceneTiming r = new SceneTiming();
            List<Object[]> hits = new ArrayList<>();
            for (String key : shots)
            {
                JsonElement at = o(x.get("shot_" + key)).get("at");
                List<JsonElement> ats = new ArrayList<>();
                if (at != null && at.isJsonArray()) { for (JsonElement a : at.getAsJsonArray()) { ats.add(a); } }
                else { ats.add(at); }
                for (JsonElement a : ats) { addHit(hits, key, idx(a), ids); }
            }
            for (String key : beds)
            {
                JsonObject b = o(x.get("bed_" + key));
                if (key.equals(overall))
                {
                    r.beds.put(key, new Integer[]{null, null});
                    continue;
                }
                if (onDevice && NOT_DESCRIBED.equals(stringOrNull(b.get("first")))) { continue; }
                Integer j = idx(b.get("first")), e = idx(b.get("end"));
                Integer s = j != null && ids.contains(j) && (cont || j - first > 2) ? j : null;
                e = e != null && ids.contains(e) && (s == null || e > s) ? e : null;
                if (onDevice && s == null && WEATHER_KEYS.contains(key) && overall != null && INDOOR_KEYS.contains(overall))
                {
                    continue;   // weather under a roof plays only from the sentence that brings it in
                }
                if (BODY_KEYS.contains(key)) { continue; }   // a character's own sound is never a bed
                if (!LAYER_KEYS.contains(key) && !CONTINUOUS_KEYS.contains(key))
                {
                    s = null;   // only event-type beds start late
                    e = null;
                }
                r.beds.put(key, new Integer[]{s, e});
            }
            List<JsonObject> nbs = objects(x.get("new_bed"));
            for (JsonObject nb : nbs.subList(0, Math.min(1, nbs.size())))
            {
                Integer j = idx(nb.get("start")), en = idx(nb.get("end"));
                String key = stringOrNull(nb.get("key"));
                if (key != null && !key.isEmpty() && j != null && ids.contains(j) && !r.beds.containsKey(key))
                {
                    en = en != null && ids.contains(en) && en > j ? en : null;
                    r.beds.put(key, new Integer[]{cont || j != first ? j : null, en});
                }
            }
            for (JsonObject ev : objects(x.get("sounds")))
            {
                String key = stringOrNull(ev.get("key"));
                if (key == null) { continue; }
                addHit(hits, key, idx(ev.get("at")), ids);
            }
            hits.removeIf(h -> BODY_KEYS.contains((String) h[0]));
            hits.sort((p, q) -> Integer.compare((Integer) p[1], (Integer) q[1]));   // stable, like Python's sorted
            for (Object[] h : hits)
            {
                r.hitKeys.add((String) h[0]);
                r.hitUnits.add((Integer) h[1]);
            }
            out.add(r);
        }
        return out;
    }

    private static void addHit(List<Object[]> hits, String key, Integer j, Set<Integer> ids)
    {
        if (j == null || !ids.contains(j) || key.isEmpty()) { return; }
        for (Object[] h : hits) { if (h[0].equals(key) && h[1].equals(j)) { return; } }
        hits.add(new Object[]{key, j});
    }

    // ---------------------------------------------------------------- production cues

    private static JsonArray span(ChainUnits.Unit u)
    {
        JsonArray a = new JsonArray();
        a.add(u.byteStart);
        a.add(u.byteEnd);
        return a;
    }

    private static JsonObject newCue(String key, String role)
    {
        JsonObject c = new JsonObject();
        c.addProperty("key", key);
        c.addProperty("role", role);
        c.addProperty("intensity", 5);
        c.addProperty("prominence", 5);
        c.addProperty("density_per_min", 0);
        c.addProperty("distance", "mid");
        return c;
    }

    /**
     * Rewrites each scene's {@code sound_cues} from the decode (the lab's {@code timing_to_cues}): beds keep pass 5's
     * order, a dropped layered bed is removed, a kept one gets {@code from}/{@code until} when it starts/stops inside
     * the scene, a new bed is added; one-shots = the timed keys first (pass 5's own cue values when it chose that key,
     * each with {@code at}), then pass 5's untimed ones, at most {@link #ONESHOT_CAP} keys, body sounds removed. A
     * scene the pass did not answer keeps its cues.
     */
    static void toCues(List<JsonObject> scenes, List<SceneTiming> timing, List<ChainUnits.Unit> units)
    {
        for (int k = 0; k < scenes.size(); k++)
        {
            SceneTiming r = timing.get(k);
            if (r == null) { continue; }
            JsonObject sc = scenes.get(k);
            List<JsonObject> cues = objects(sc.get("sound_cues"));
            List<String> slotBeds = sceneCues(sc).get(1);
            JsonArray out = new JsonArray();
            Set<String> have = new HashSet<>();
            for (JsonObject c0 : cues)
            {
                if (!"bed".equals(ChainText.string(c0, "role", ""))) { continue; }
                String key = ChainText.string(c0, "key", "");
                if (slotBeds.contains(key) && !r.beds.containsKey(key)) { continue; }   // the decoder dropped it
                JsonObject c = c0.deepCopy();
                Integer[] se = r.beds.get(key);
                if (se != null && se[0] != null) { c.add("from", span(units.get(se[0]))); }
                if (se != null && se[1] != null) { c.add("until", span(units.get(se[1]))); }
                out.add(c);
                have.add(key);
            }
            for (Map.Entry<String, Integer[]> b : r.beds.entrySet())
            {
                if (have.contains(b.getKey())) { continue; }
                JsonObject c = newCue(b.getKey(), "bed");
                if (b.getValue()[0] != null) { c.add("from", span(units.get(b.getValue()[0]))); }
                if (b.getValue()[1] != null) { c.add("until", span(units.get(b.getValue()[1]))); }
                out.add(c);
            }
            Map<String, JsonObject> chosen = new LinkedHashMap<>();
            for (JsonObject c : cues)
            {
                if ("oneshot".equals(ChainText.string(c, "role", ""))) { chosen.put(ChainText.string(c, "key", ""), c); }
            }
            Map<String, JsonArray> timed = new LinkedHashMap<>();
            for (int h = 0; h < r.hitKeys.size(); h++)
            {
                String key = r.hitKeys.get(h);
                if (BODY_KEYS.contains(key)) { continue; }
                timed.computeIfAbsent(key, x -> new JsonArray()).add(span(units.get(r.hitUnits.get(h))));
            }
            List<JsonObject> shots = new ArrayList<>();
            for (Map.Entry<String, JsonArray> t : timed.entrySet())
            {
                JsonObject c = chosen.containsKey(t.getKey()) ? chosen.get(t.getKey()).deepCopy() : newCue(t.getKey(), "oneshot");
                c.add("at", t.getValue());
                shots.add(c);
            }
            for (Map.Entry<String, JsonObject> c : chosen.entrySet())
            {
                if (!timed.containsKey(c.getKey()) && !BODY_KEYS.contains(c.getKey()))
                {
                    JsonObject x = c.getValue().deepCopy();
                    x.add("at", new JsonArray());   // looked at, no moment found: played sparsely
                    shots.add(x);
                }
            }
            for (int s = 0; s < Math.min(ONESHOT_CAP, shots.size()); s++) { out.add(shots.get(s)); }
            sc.add("sound_cues", out);
        }
    }
}
