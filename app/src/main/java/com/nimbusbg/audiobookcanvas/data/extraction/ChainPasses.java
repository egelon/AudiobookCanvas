package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Request builders and reply decoders of the chain passes, with the options of the lab's
 * {@code chains/best9.json} fixed in code (port of {@code lab/passes.py} + {@code lab/passes2.py}):
 * <ul>
 * <li>profile v1 &mdash; book profile from the chunk + the carried genre.</li>
 * <li>cast v3 &mdash; the people of THIS chunk, snapped to roster names.</li>
 * <li>speakers v25 &mdash; short labels shown in the cast, a choice list that also accepts a person's other
 *     forms, name tags override the model, comma-tag continuations, scare quotes (the tag rules are
 *     {@link ChainTags}).</li>
 * <li>scenes v6 &mdash; start lines only; POV / carried-open fields only when they can apply; a one-line
 *     scene followed by another is merged.</li>
 * <li>sound v11 &mdash; place bed (a setting key) + up to 2 layered event-type beds the text describes + mood +
 *     up to 3 preferred oneshots per scene.</li>
 * <li>delivery v1 &mdash; emotion + mood per dialogue line.</li>
 * <li>timing v11 / v11i &mdash; where each sound is heard: {@link ChainTiming}.</li>
 * </ul>
 * A request is {@link Req}; replies are the model's JSON object. Pure Java, no Android types.
 */
final class ChainPasses
{
    private ChainPasses() { }

    static final List<String> MOODS = Arrays.asList("angry", "contemplative", "excited", "joyful", "mundane",
            "nervous", "sad", "stern", "surprised", "tender");
    static final Set<String> MOOD_KEYS = new TreeSet<>(Arrays.asList("dread", "tension", "eerie", "wonder", "serene",
            "melancholy", "triumphant", "romance", "mystery", "hope"));

    /** One model request. */
    static final class Req
    {
        final String name;
        final String system;
        final String user;
        final JsonObject schema;
        final int maxTokens;

        Req(String name, String system, String user, JsonObject schema, int maxTokens)
        {
            this.name = name;
            this.system = system;
            this.user = user;
            this.schema = schema;
            this.maxTokens = maxTokens;
        }
    }

    // ---------------------------------------------------------------- profile (v1)

    static Req profile(List<ChainSegment> segs, JsonObject carry, JsonObject prod)
    {
        JsonObject props = new JsonObject();
        props.add("book_profile", prop(prod, "book_profile"));
        String user = ChainText.fill(ChainPrompts.PROFILE_USER,
                "carry", carry != null ? ChainText.dumps(carry) : "(none - first chunk)",
                "lines", ChainText.renderLines(segs, null));
        return new Req("profile", ChainPrompts.PROFILE_SYSTEM, user, ChainText.obj(props), 3000);
    }

    static JsonObject profileDecode(JsonObject data)
    {
        JsonElement bp = data.get("book_profile");
        JsonObject p = bp != null && bp.isJsonObject() ? bp.getAsJsonObject().deepCopy() : new JsonObject();
        Object[][] defaults = {{"language", ""}, {"title", ""}, {"author", ""}, {"genre", ""},
                {"genre_confidence", 0.0}, {"genre_reasoning", ""}, {"narration_pov", "unknown"}};
        for (Object[] d : defaults)
        {
            if (!p.has((String) d[0]))
            {
                if (d[1] instanceof Double) { p.addProperty((String) d[0], (Double) d[1]); }
                else { p.addProperty((String) d[0], (String) d[1]); }
            }
        }
        return p;
    }

    // ---------------------------------------------------------------- cast (v3; v6 = v3 on paragraphs)

    static Req cast(List<ChainSegment> segs, String rosterText, JsonObject prod)
    {
        JsonObject props = new JsonObject();
        props.add("cast", prop(prod, "cast"));
        String roster = rosterText == null || rosterText.isEmpty() ? "(empty - this is the first chunk)" : rosterText;
        String user = ChainText.fill(ChainPrompts.CAST_USER, "roster", roster,
                "prev", "(none - this is the first chunk)", "lines", ChainText.renderLines(segs, null));
        return new Req("cast", ChainPrompts.CAST_SYSTEM, user, ChainText.obj(props), 6000);
    }

    static List<JsonObject> castDecode(JsonObject data, List<String> rosterNames)
    {
        List<JsonObject> cast = new ArrayList<>();
        JsonElement arr = data.get("cast");
        if (arr != null && arr.isJsonArray())
        {
            for (JsonElement e : arr.getAsJsonArray())
            {
                if (e == null || !e.isJsonObject()) { continue; }
                JsonObject m = e.getAsJsonObject();
                if (ChainText.string(m, "canonical_name", "").isEmpty()) { continue; }
                JsonObject d = new JsonObject();   // dict(_CAST_DEFAULTS, **m)
                d.add("aliases", new JsonArray());
                d.addProperty("gender", "unknown");
                d.addProperty("age", "unknown");
                d.addProperty("role", "other");
                d.addProperty("prominence", "minor");
                for (Map.Entry<String, JsonElement> x : m.entrySet()) { d.add(x.getKey(), x.getValue()); }
                cast.add(d);
            }
        }
        return ChainRoster.snapToRoster(cast, rosterNames);
    }

    // ---------------------------------------------------------------- speakers (v25; v26 on paragraphs)

    static String joined(List<ChainSegment> segs)
    {
        StringBuilder sb = new StringBuilder();
        for (ChainSegment s : segs)
        {
            if (sb.length() > 0) { sb.append(' '); }
            sb.append(s.text);
        }
        return sb.toString();
    }

    /** @param paragraphs {@code segs} are {@link ChainSegment#inParagraphs}' (v26: the prompt says what an empty line means) */
    static Req speakers(List<ChainSegment> segs, List<JsonObject> cast, boolean paragraphs)
    {
        String text = joined(segs);
        Map<String, String> labels = ChainLabels.make(cast, text);
        // Every way this chunk writes a person is a valid answer (label, canonical name, the aliases the
        // chunk uses): a list of labels only would force "Mrs. Walker" into the one label that starts "Mrs".
        List<String> names = new ArrayList<>();
        for (JsonObject m : cast)
        {
            String cn = ChainText.string(m, "canonical_name", "");
            List<String> forms = new ArrayList<>();
            forms.add(labels.get(cn));
            forms.add(cn);
            for (String a : ChainText.strings(m, "aliases"))
            {
                if (ChainLabels.wordCount(text, a) > 0) { forms.add(a); }
            }
            for (String f : forms)
            {
                if (f != null && !f.isEmpty() && !names.contains(f) && !f.equals(ChainText.NARRATOR)
                        && !f.equals(ChainText.UNKNOWN))
                {
                    names.add(f);
                }
            }
        }
        names.add(ChainText.NARRATOR);
        names.add(ChainText.UNKNOWN);
        JsonObject props = new JsonObject();
        for (int k = 0; k < segs.size(); k++)
        {
            if (segs.get(k).speech) { props.add("L" + k, ChainText.enumOf(names)); }
        }
        String user = ChainText.fill(ChainPrompts.SPEAKERS_USER, "cast", ChainText.castBlock(cast, true, labels),
                "prev", "(none - this is the first chunk)", "lines", ChainText.renderLines(segs, null));
        return new Req("speakers", paragraphs ? ChainPrompts.SPEAKERS_PARAGRAPHS_SYSTEM : ChainPrompts.SPEAKERS_SYSTEM,
                user, ChainText.obj(props), 9000);
    }

    /** Speaker (canonical name, "Narrator" or "Unknown") per segment. */
    static List<String> speakersDecode(List<ChainSegment> segs, JsonObject data, List<JsonObject> cast)
    {
        Map<String, String> back = new HashMap<>();
        for (Map.Entry<String, String> e : ChainLabels.make(cast, joined(segs)).entrySet())
        {
            back.put(e.getValue(), e.getKey());
        }
        for (JsonObject m : cast)
        {
            String cn = ChainText.string(m, "canonical_name", "");
            List<String> forms = new ArrayList<>();
            forms.add(cn);
            forms.addAll(ChainText.strings(m, "aliases"));
            for (String f : forms) { back.putIfAbsent(f, cn); }
        }
        Map<Integer, String> fixed = ChainTags.resolve(segs, cast);
        List<String> out = new ArrayList<>();
        for (int k = 0; k < segs.size(); k++)
        {
            if (!segs.get(k).speech) { out.add(ChainText.NARRATOR); continue; }
            String f = fixed.get(k);
            if (f != null && !f.isEmpty()) { out.add(f); continue; }   // override_tags
            JsonElement x = data.get("L" + k);
            String v = ChainText.UNKNOWN;   // missing = the provider did not enforce 'required'
            if (x != null && x.isJsonObject()) { v = ChainText.string(x.getAsJsonObject(), "speaker", ChainText.UNKNOWN); }
            else if (x != null && !x.isJsonNull()) { v = ChainText.str(x); }
            String b = back.get(v);
            out.add(b != null ? b : v);
        }
        for (int[] kj : ChainTags.continuations(segs))
        {
            if (!out.get(kj[1]).equals(ChainText.NARRATOR) && !fixed.containsKey(kj[0])) { out.set(kj[0], out.get(kj[1])); }
        }
        for (int k : ChainTags.scareQuotes(segs)) { out.set(k, ChainText.NARRATOR); }
        return out;
    }

    // ---------------------------------------------------------------- scenes (v6)

    private static final Pattern POV_SENTENCE = Pattern.compile(",? 'pov_character' \\(.*?per scene or chapter\\)");
    private static final Pattern OPEN_SENTENCE = Pattern.compile(" 'continues_open' \\(true ONLY on the FIRST scene.*?false otherwise\\),");

    static Req scenes(List<ChainSegment> segs, List<String> speakers, List<JsonObject> cast, JsonObject openScene,
                      String pov)
    {
        List<String> names = new ArrayList<>();
        for (JsonObject m : cast) { names.add(ChainText.string(m, "canonical_name", "")); }
        List<Integer> starts = new ArrayList<>();
        for (int k = 0; k < segs.size(); k++) { starts.add(k); }
        JsonObject props = new JsonObject();
        props.add("start_line", ChainText.enumOf(starts));
        props.add("description", ChainText.type("string"));
        props.add("valence", ChainText.type("number"));
        props.add("arousal", ChainText.type("number"));
        JsonObject parts = ChainText.type("array");
        if (names.isEmpty())
        {
            // No cast yet (a book that opens with a foreword or a title page): nobody can be named. An empty
            // enum is not a valid schema, and the on-device engine refuses the whole request.
            parts.add("items", ChainText.type("string"));
            parts.addProperty("maxItems", 0);
        }
        else
        {
            parts.add("items", ChainText.enumOf(names));
        }
        props.add("participants", parts);
        props.add("continues_open", ChainText.type("boolean"));
        props.add("open_at_end", ChainText.type("boolean"));
        List<String> povNames = new ArrayList<>(names);
        povNames.add("");
        props.add("pov_character", ChainText.enumOf(povNames));
        if (openScene == null) { props.remove("continues_open"); }   // nothing was carried over
        String system;
        if ("third_person".equals(pov))
        {
            props.remove("pov_character");   // third-person book: no POV character; "" on decode
            system = POV_SENTENCE.matcher(ChainPrompts.SCENES_SYSTEM).replaceAll("");
            system = system.replace("'open_at_end' (true ONLY on the LAST scene",
                    "and 'open_at_end' (true ONLY on the LAST scene");
        }
        else
        {
            system = ChainPrompts.SCENES_SYSTEM;
        }
        if (openScene == null) { system = OPEN_SENTENCE.matcher(system).replaceAll(""); }
        JsonObject arr = ChainText.type("array");
        arr.add("items", ChainText.obj(props));
        JsonObject top = new JsonObject();
        top.add("scenes", arr);
        JsonObject carry = new JsonObject();
        carry.add("open_scene", openScene == null ? JsonNull.INSTANCE : openScene);
        carry.addProperty("narration_pov", pov);
        String user = ChainText.fill(ChainPrompts.SCENES_USER, "cast", ChainText.castBlock(cast, true, null),
                "carry", ChainText.dumps(carry), "lines", ChainText.renderLines(segs, speakers));
        return new Req("scenes", system, user, ChainText.obj(top), 6000);
    }

    /** A decoded scene: start/end on segments and on input lines, plus the model's fields. */
    static List<JsonObject> scenesDecode(List<ChainSegment> segs, JsonObject data)
    {
        List<JsonObject> raw = new ArrayList<>();
        JsonElement arr = data.get("scenes");
        if (arr != null && arr.isJsonArray())
        {
            for (JsonElement e : arr.getAsJsonArray())
            {
                if (e == null || !e.isJsonObject() || !e.getAsJsonObject().has("start_line")) { continue; }
                JsonObject d = new JsonObject();   // dict(_SCENE_DEFAULTS, **s)
                d.addProperty("description", "");
                d.addProperty("valence", 0.0);
                d.addProperty("arousal", 0.3);
                d.add("participants", new JsonArray());
                d.addProperty("open_at_end", false);
                for (Map.Entry<String, JsonElement> x : e.getAsJsonObject().entrySet()) { d.add(x.getKey(), x.getValue()); }
                raw.add(d);
            }
        }
        if (raw.isEmpty())
        {
            JsonObject d = new JsonObject();
            d.addProperty("description", "");
            d.addProperty("valence", 0.0);
            d.addProperty("arousal", 0.3);
            d.add("participants", new JsonArray());
            d.addProperty("open_at_end", false);
            d.addProperty("start_line", 0);
            raw.add(d);
        }
        raw.sort((a, b) -> Integer.compare(startOf(a), startOf(b)));
        List<JsonObject> out = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (JsonObject s : raw)
        {
            if (!seen.add(startOf(s))) { continue; }
            out.add(s.deepCopy());
        }
        for (JsonObject s : out)
        {
            if (!s.has("pov_character")) { s.addProperty("pov_character", ""); }
            if (!s.has("continues_open")) { s.addProperty("continues_open", false); }
        }
        out.get(0).addProperty("start_line", 0);
        // merge_single: the model marks a transition twice (the narration tail of the previous paragraph AND
        // the next line); a one-line scene followed by another scene is dropped, the later start kept.
        int k = 0;
        while (k + 1 < out.size())
        {
            if (startOf(out.get(k + 1)) - startOf(out.get(k)) == 1)
            {
                if (k == 0)
                {
                    out.get(1).addProperty("start_line", 0);
                    out.get(1).addProperty("continues_open", truthy(out.get(0).get("continues_open"))
                            || truthy(out.get(1).get("continues_open")));
                }
                out.remove(k);
            }
            else
            {
                k++;
            }
        }
        for (k = 0; k < out.size(); k++)
        {
            JsonObject s = out.get(k);
            int end = k + 1 < out.size() ? startOf(out.get(k + 1)) - 1 : segs.size() - 1;
            s.addProperty("end_line", end);
            s.addProperty("start_input_line", segs.get(clamp(startOf(s), segs.size())).inputLine);
            s.addProperty("end_input_line", segs.get(clamp(end, segs.size())).inputLine);
        }
        return out;
    }

    private static int clamp(int k, int n)
    {
        return Math.max(0, Math.min(n - 1, k));
    }

    static int startOf(JsonObject s)
    {
        JsonElement e = s.get("start_line");
        try
        {
            return e == null || e.isJsonNull() ? 0 : (int) e.getAsDouble();
        }
        catch (RuntimeException ex)
        {
            return 0;
        }
    }

    static boolean truthy(JsonElement e)
    {
        if (e == null || e.isJsonNull()) { return false; }
        if (e.isJsonPrimitive())
        {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isBoolean()) { return p.getAsBoolean(); }
            if (p.isNumber()) { return p.getAsDouble() != 0; }
            return !p.getAsString().isEmpty();
        }
        return e.isJsonArray() ? e.getAsJsonArray().size() > 0 : e.getAsJsonObject().size() > 0;
    }

    // ---------------------------------------------------------------- sound (v11)

    static Req sound(List<String> inputLines, List<JsonObject> scenes, String genre, List<String> vocab, JsonObject prod)
    {
        List<String> parts = new ArrayList<>();
        for (int k = 0; k < scenes.size(); k++)
        {
            JsonObject s = scenes.get(k);
            int a = s.get("start_input_line").getAsInt(), b = s.get("end_input_line").getAsInt();
            StringBuilder text = new StringBuilder();
            for (int L = Math.max(0, a); L <= b && L < inputLines.size(); L++)
            {
                if (L > a) { text.append('\n'); }
                text.append(inputLines.get(L));
            }
            parts.add("[scene_" + (k + 1) + "] " + ChainText.string(s, "description", "") + " (valence "
                    + ChainText.str(s.get("valence")) + ", arousal " + ChainText.str(s.get("arousal")) + ")\n" + text);
        }
        JsonObject cue = prop(prop(prop(prop(prod, "scene_breakdown"), "items"), "properties"), "sound_cues").deepCopy();
        JsonObject p = cue.getAsJsonObject("items").getAsJsonObject("properties");
        p.add("key", ChainText.enumOf(vocab));
        JsonObject shotProps = new JsonObject();
        shotProps.add("key", p.get("key"));
        shotProps.add("intensity", p.get("intensity"));
        shotProps.add("prominence", p.get("prominence"));
        shotProps.add("density_per_min", ChainText.enumOf(Arrays.asList(1, 2, 3, 4, 5, 6)));
        shotProps.add("distance", p.get("distance"));
        JsonObject shot = ChainText.obj(shotProps);
        // layer_beds: the place itself (a setting key) + up to 2 event-type beds layered on it
        List<String> settings = new ArrayList<>(), layers = new ArrayList<>();
        for (String key : vocab)
        {
            if (ChainTiming.LAYER_KEYS.contains(key)) { layers.add(key); }
            else if (ChainTiming.PLACE_KEYS.contains(key)) { settings.add(key); }
        }
        JsonObject pbed = bed(settings, p), lbed = bed(layers, p);
        JsonObject layerBeds = ChainText.type("array");
        layerBeds.add("items", lbed);
        layerBeds.addProperty("maxItems", 2);
        List<String> moods = new ArrayList<>(MOOD_KEYS);
        moods.add("none");
        JsonObject shots = ChainText.type("array");
        shots.add("items", shot);
        shots.addProperty("maxItems", 3);
        JsonObject sceneProps = new JsonObject();
        sceneProps.add("place_bed", pbed);
        sceneProps.add("layer_beds", layerBeds);
        sceneProps.add("mood", ChainText.enumOf(moods));
        sceneProps.add("oneshots", shots);
        JsonObject sceneCue = ChainText.obj(sceneProps);
        JsonObject top = new JsonObject();
        for (int k = 0; k < scenes.size(); k++) { top.add("scene_" + (k + 1), sceneCue); }
        String vocabCsv = String.join(", ", vocab);
        String user = ChainText.fill(ChainPrompts.SOUND_USER, "scenes", String.join("\n\n", parts), "genre", genre,
                "vocab", vocabCsv);
        return new Req("sound", ChainText.fill(ChainPrompts.SOUND_SYSTEM, "vocab", vocabCsv), user,
                ChainText.obj(top), 6000);
    }

    private static JsonObject bed(List<String> keys, JsonObject p)
    {
        JsonObject bedProps = new JsonObject();
        bedProps.add("key", ChainText.enumOf(keys));
        bedProps.add("intensity", p.get("intensity"));
        bedProps.add("prominence", p.get("prominence"));
        bedProps.add("distance", p.get("distance"));
        return ChainText.obj(bedProps);
    }

    /** The production sound_cues list per scene. */
    static List<JsonArray> soundDecode(JsonObject data, int n)
    {
        List<JsonArray> out = new ArrayList<>();
        for (int k = 0; k < n; k++)
        {
            JsonElement x = data.get("scene_" + (k + 1));
            JsonArray cues = new JsonArray();
            if (x != null && x.isJsonObject())
            {
                JsonObject o = x.getAsJsonObject();
                List<JsonObject> beds = new ArrayList<>();
                List<JsonObject> shots = new ArrayList<>();
                if (o.has("place_bed"))
                {
                    addObj(beds, o.get("place_bed"));
                    for (String list : new String[]{"extra_bed", "layer_beds"})
                    {
                        if (o.has(list) && o.get(list).isJsonArray())
                        {
                            for (JsonElement b : o.getAsJsonArray(list)) { addObj(beds, b); }
                        }
                    }
                    beds.removeIf(b -> !b.has("key"));
                    String mood = ChainText.string(o, "mood", "");
                    if (!mood.isEmpty() && !mood.equals("none"))
                    {
                        int top = 4;
                        if (!beds.isEmpty())
                        {
                            top = Integer.MIN_VALUE;
                            for (JsonObject b : beds) { top = Math.max(top, intOf(b.get("prominence"), 3)); }
                        }
                        JsonObject mb = new JsonObject();
                        mb.addProperty("key", mood);
                        mb.addProperty("intensity", 3);
                        mb.addProperty("prominence", Math.max(1, Math.min(4, Math.floorDiv(top, 2))));
                        mb.addProperty("distance", "far");
                        beds.add(mb);
                    }
                }
                else if (o.has("beds") && o.get("beds").isJsonArray())
                {
                    for (JsonElement b : o.getAsJsonArray("beds")) { addObj(beds, b); }
                }
                if (o.has("oneshots") && o.get("oneshots").isJsonArray())
                {
                    for (JsonElement s : o.getAsJsonArray("oneshots")) { addObj(shots, s); }
                }
                List<JsonObject> all = new ArrayList<>();
                for (JsonObject b : beds)
                {
                    if (!b.has("key")) { continue; }
                    JsonObject c = b.deepCopy();
                    c.addProperty("role", "bed");
                    c.addProperty("density_per_min", 0);
                    all.add(c);
                }
                for (JsonObject s : shots)
                {
                    if (!s.has("key")) { continue; }
                    JsonObject c = s.deepCopy();
                    c.addProperty("role", "oneshot");
                    all.add(c);
                }
                // clean_oneshots: a mood is never a oneshot; one oneshot per key; one bed per key
                Set<String> seen = new HashSet<>(), bedsSeen = new HashSet<>();
                for (JsonObject c : all)
                {
                    JsonObject f = new JsonObject();
                    f.add("key", c.get("key"));
                    f.add("role", c.get("role"));
                    f.add("intensity", orDefault(c.get("intensity"), 3));
                    f.add("prominence", orDefault(c.get("prominence"), 3));
                    f.add("density_per_min", orDefault(c.get("density_per_min"), 1));
                    f.add("distance", c.has("distance") ? c.get("distance") : new JsonPrimitive("near"));
                    String key = ChainText.str(f.get("key"));
                    boolean bed = "bed".equals(ChainText.str(f.get("role")));
                    if (bed)
                    {
                        if (!bedsSeen.add(key)) { continue; }
                    }
                    else
                    {
                        if (MOOD_KEYS.contains(key) || seen.contains(key)) { continue; }
                        seen.add(key);
                    }
                    cues.add(f);
                }
            }
            out.add(cues);
        }
        return out;
    }

    private static void addObj(List<JsonObject> into, JsonElement e)
    {
        if (e != null && e.isJsonObject()) { into.add(e.getAsJsonObject()); }
    }

    private static JsonElement orDefault(JsonElement e, int d)
    {
        return e == null || e.isJsonNull() ? new JsonPrimitive(d) : e;
    }

    private static int intOf(JsonElement e, int d)
    {
        try
        {
            return e == null || e.isJsonNull() ? d : (int) Math.floor(e.getAsDouble());
        }
        catch (RuntimeException ex)
        {
            return d;
        }
    }

    // ---------------------------------------------------------------- delivery (v1)

    static Req delivery(List<ChainSegment> segs, List<String> speakers)
    {
        List<String> moods = new ArrayList<>(MOODS);
        moods.add("");
        JsonObject item = new JsonObject();
        item.add("emotion", ChainText.type("string"));
        item.add("mood", ChainText.enumOf(moods));
        JsonObject itemSchema = ChainText.obj(item);
        JsonObject props = new JsonObject();
        for (int k = 0; k < segs.size(); k++)
        {
            if (segs.get(k).speech && !ChainText.NARRATOR.equals(speakers.get(k))) { props.add("L" + k, itemSchema); }
        }
        String user = ChainText.fill(ChainPrompts.DELIVERY_USER, "lines", ChainText.renderLines(segs, speakers));
        return new Req("delivery", ChainPrompts.DELIVERY_SYSTEM, user, ChainText.obj(props), 9000);
    }

    /** "L<k>" -> {emotion, mood, performance}; performance is the line itself (no markup asked). */
    static Map<String, JsonObject> deliveryDecode(List<ChainSegment> segs, JsonObject data)
    {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : data.entrySet())
        {
            if (!e.getValue().isJsonObject() || !e.getKey().matches("L\\d+")) { continue; }
            int k = Integer.parseInt(e.getKey().substring(1));
            if (k >= segs.size()) { continue; }
            JsonObject d = e.getValue().getAsJsonObject().deepCopy();
            if (!d.has("emotion")) { d.addProperty("emotion", ""); }
            if (!d.has("mood")) { d.addProperty("mood", ""); }
            if (!d.has("performance")) { d.addProperty("performance", segs.get(k).text); }
            out.put(e.getKey(), d);
        }
        return out;
    }

    // ---------------------------------------------------------------- assembly (chain.py assemble)

    /**
     * The scenes {@link #assemble} keeps, as indices into {@code scenes}: the app maps scenes by input line,
     * so a scene that starts in a line an earlier kept scene already reaches is folded into that scene, and
     * its own fields (its sound cues too) are dropped.
     */
    static List<Integer> keptScenes(List<JsonObject> scenes)
    {
        List<Integer> kept = new ArrayList<>();
        int lastLine = -1;
        for (int k = 0; k < scenes.size(); k++)
        {
            JsonObject sc = scenes.get(k);
            if (sc.get("start_input_line").getAsInt() <= lastLine) { continue; }
            kept.add(k);
            lastLine = sc.get("end_input_line").getAsInt();
        }
        return kept;
    }

    /** The production JSON object ({@code book_profile, cast, scene_breakdown, ner_block}) the app parses. */
    static JsonObject assemble(List<ChainSegment> segs, int inputLineCount, JsonObject profile, List<JsonObject> cast,
                               List<String> speakers, List<JsonObject> scenes, Map<String, JsonObject> delivery)
    {
        JsonArray ner = new JsonArray();
        for (int k = 0; k < segs.size(); k++)
        {
            String who = speakers.get(k);
            JsonObject d = ChainText.NARRATOR.equals(who) ? null : delivery.get("L" + k);
            JsonObject e = new JsonObject();
            e.addProperty("line", segs.get(k).text);
            e.addProperty("character", who);
            e.addProperty("surface_form", who);
            e.addProperty("canonical_name", who);
            e.addProperty("is_new_entity", false);
            e.addProperty("confidence", 1.0);
            e.add("emotion", d != null ? orEmpty(d.get("emotion")) : new JsonPrimitive(""));
            e.add("mood", d != null ? orEmpty(d.get("mood")) : new JsonPrimitive(""));
            e.add("performance", d != null ? orEmpty(d.get("performance")) : new JsonPrimitive(""));
            ner.add(e);
        }
        List<JsonObject> sb = new ArrayList<>();
        Set<Integer> kept = new HashSet<>(keptScenes(scenes));
        for (int k = 0; k < scenes.size(); k++)
        {
            JsonObject sc = scenes.get(k);
            int a = sc.get("start_input_line").getAsInt(), b = sc.get("end_input_line").getAsInt();
            if (!kept.contains(k))
            {
                // two scenes starting inside one input line: the app maps scenes by input line
                if (!sb.isEmpty())
                {
                    JsonObject prev = sb.get(sb.size() - 1);
                    prev.addProperty("end_line", Math.max(prev.get("end_line").getAsInt(), b));
                }
                continue;
            }
            JsonObject s = new JsonObject();
            s.addProperty("start_line", a);
            s.addProperty("end_line", b);
            s.add("valence", sc.get("valence"));
            s.add("arousal", sc.get("arousal"));
            s.add("description", sc.get("description"));
            s.add("participants", sc.has("participants") ? sc.get("participants") : new JsonArray());
            s.addProperty("continues_open", truthy(sc.get("continues_open")) && k == 0);
            s.addProperty("open_at_end", truthy(sc.get("open_at_end")));
            s.add("pov_character", sc.has("pov_character") ? sc.get("pov_character") : new JsonPrimitive(""));
            s.add("sound_cues", sc.has("sound_cues") ? sc.get("sound_cues") : new JsonArray());
            sb.add(s);
        }
        JsonArray sbArr = new JsonArray();
        for (int k = 0; k < sb.size(); k++)
        {
            // contiguous cover of the input lines
            sb.get(k).addProperty("end_line", k + 1 < sb.size()
                    ? sb.get(k + 1).get("start_line").getAsInt() - 1 : inputLineCount - 1);
            sbArr.add(sb.get(k));
        }
        JsonArray castArr = new JsonArray();
        for (JsonObject m : cast) { castArr.add(m); }
        JsonObject out = new JsonObject();
        out.add("book_profile", profile);
        out.add("cast", castArr);
        out.add("scene_breakdown", sbArr);
        out.add("ner_block", ner);
        return out;
    }

    private static JsonElement orEmpty(JsonElement e)
    {
        return e == null || e.isJsonNull() ? new JsonPrimitive("") : e;
    }

    private static JsonObject prop(JsonObject o, String key)
    {
        if (o.has("properties") && o.get("properties").isJsonObject() && o.getAsJsonObject("properties").has(key))
        {
            return o.getAsJsonObject("properties").getAsJsonObject(key).deepCopy();
        }
        return o.getAsJsonObject(key);
    }

    /** {@code [Carry state]} of the profile pass from the app's carry JSON (null on the first chunk). */
    static JsonObject profileCarry(JsonObject appCarry)
    {
        if (appCarry == null) { return null; }
        JsonObject c = new JsonObject();
        boolean any = false;
        for (String k : new String[]{"genre", "genre_confidence", "genre_reasoning", "narration_pov"})
        {
            JsonElement e = appCarry.get(k);
            c.add(k, e == null ? JsonNull.INSTANCE : e);
            any |= e != null && !e.isJsonNull() && !(k.equals("genre_confidence") && e.getAsDouble() == 0);
        }
        return any ? c : null;
    }

    /** The scenes pass's open scene from the app's carry JSON (description, valence, arousal, participants). */
    static JsonObject openScene(JsonObject appCarry)
    {
        JsonElement os = appCarry == null ? null : appCarry.get("open_scene");
        if (os == null || !os.isJsonObject()) { return null; }
        JsonObject src = os.getAsJsonObject();
        JsonObject o = new JsonObject();
        o.add("description", src.has("description") ? src.get("description") : new JsonPrimitive(""));
        o.add("valence", src.has("valence") ? src.get("valence") : new JsonPrimitive(0.0));
        o.add("arousal", src.has("arousal") ? src.get("arousal") : new JsonPrimitive(0.3));
        o.add("participants", src.has("participants") ? src.get("participants") : new JsonArray());
        return o;
    }

}
