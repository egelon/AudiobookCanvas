package com.nimbusbg.audiobookcanvas.data.extraction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The sound-timing pass's rules on synthetic text (byte parity with the lab is checked separately against the
 * lab's chain golden). Eight one-sentence lines, line 2 a speech line: unit k is line k.
 */
public class ChainTimingTest
{
    private static final String[] LINES = {
            "The old library was silent, and dust hung in the still air.",
            "Somewhere outside, rain began to drum against the tall windows.",
            "„We should not stay here much longer,“ she said quietly.",
            "He turned a page, and the brittle paper crackled under his thumb.",
            "Far below the windows a heavy door slammed shut with a crash.",
            "The candles guttered while the wind outside grew ever stronger.",
            "Then the rain stopped, and only the dripping eaves were left.",
            "They waited in the silence until the last of the light was gone.",
    };

    private static List<ChainUnits.Unit> units()
    {
        String text = String.join("\n", LINES);
        List<ChainSegment> segs = new ArrayList<>();
        int at = 0;
        for (int i = 0; i < LINES.length; i++)
        {
            segs.add(new ChainSegment(i == 2, LINES[i], i, at));
            at += LINES[i].length() + 1;
        }
        return ChainUnits.of(text, segs);
    }

    private static JsonObject cue(String key, String role, int prominence)
    {
        JsonObject c = new JsonObject();
        c.addProperty("key", key);
        c.addProperty("role", role);
        c.addProperty("intensity", 4);
        c.addProperty("prominence", prominence);
        c.addProperty("density_per_min", "bed".equals(role) ? 0 : 1);
        c.addProperty("distance", "mid");
        return c;
    }

    /** One scene over every line: place library, layers rain and wind, mood, one-shots door and sigh. */
    private static List<JsonObject> scene(boolean continuesOpen)
    {
        JsonObject s = new JsonObject();
        s.addProperty("start_line", 0);
        s.addProperty("end_line", LINES.length - 1);
        s.addProperty("description", "a quiet library");
        s.addProperty("continues_open", continuesOpen);
        JsonArray cues = new JsonArray();
        cues.add(cue("library", "bed", 5));
        cues.add(cue("rain", "bed", 4));
        cues.add(cue("wind", "bed", 3));
        cues.add(cue("dread", "bed", 2));
        cues.add(cue("door", "oneshot", 6));
        cues.add(cue("page_turn", "oneshot", 3));
        cues.add(cue("sigh", "oneshot", 3));
        s.add("sound_cues", cues);
        return new ArrayList<>(Arrays.asList(s));
    }

    private static JsonObject reply(String json)
    {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    public void requestAsksOnlyTheLayersAndOnlyNarration()
    {
        ChainPasses.Req r = ChainTiming.build(units(), scene(false), SemanticVocabulary.KEYS);
        assertEquals("timing", r.name);
        assertTrue(r.user.contains("overall bed: library\nother beds: bed_rain, bed_wind\n"
                + "preferred one-shots: door, page_turn, sigh\n"));
        assertTrue(r.user.contains("U002 (speech): "));
        JsonObject slots = r.schema.getAsJsonObject("properties").getAsJsonObject("scene_1")
                .getAsJsonObject("properties");
        assertFalse("the overall bed plays throughout: no slot", slots.has("bed_library"));
        assertFalse("a mood is never placed", slots.has("bed_dread"));
        JsonArray first = slots.getAsJsonObject("bed_rain").getAsJsonObject("properties")
                .getAsJsonObject("first").getAsJsonArray("enum");
        assertFalse("speech units are never answers", first.toString().contains("U002"));
        assertEquals("not_described", first.get(first.size() - 1).getAsString());
        assertEquals(8, slots.getAsJsonObject("sounds").get("maxItems").getAsInt());
        assertFalse("one-shot keys only (no place keys) in the system prompt", r.system.contains(" library,"));
    }

    @Test
    public void bedDescribedInTheOpeningPlaysTheWholeSceneLaterOnesStartThere()
    {
        List<ChainTiming.SceneTiming> t = ChainTiming.decode(reply("{\"scene_1\": {"
                + "\"bed_rain\": {\"first\": \"U001\", \"end\": \"U006\"},"
                + "\"bed_wind\": {\"first\": \"U005\", \"end\": \"scene_end\"},"
                + "\"new_bed\": [], \"sounds\": []}}"), units(), scene(false), false);
        ChainTiming.SceneTiming s = t.get(0);
        assertEquals(Arrays.asList("library", "rain", "wind"), new ArrayList<>(s.beds.keySet()));
        assertArrayEquals2(null, null, s.beds.get("library"));
        assertArrayEquals2(null, 6, s.beds.get("rain"));   // U001 is in the opening units: whole scene
        assertArrayEquals2(5, null, s.beds.get("wind"));
    }

    @Test
    public void aContinuedSceneAnchorsEvenInItsFirstUnits()
    {
        List<ChainTiming.SceneTiming> t = ChainTiming.decode(reply("{\"scene_1\": {"
                + "\"bed_rain\": {\"first\": \"U001\", \"end\": \"scene_end\"}}}"), units(), scene(true), false);
        assertArrayEquals2(1, null, t.get(0).beds.get("rain"));
    }

    @Test
    public void notDescribedDropsTheBedOnlyOnDevice()
    {
        String json = "{\"scene_1\": {\"bed_rain\": {\"first\": \"not_described\", \"end\": \"scene_end\"},"
                + "\"bed_wind\": {\"first\": \"U005\", \"end\": \"scene_end\"}}}";
        assertTrue(ChainTiming.decode(reply(json), units(), scene(false), false).get(0).beds.containsKey("rain"));
        assertFalse(ChainTiming.decode(reply(json), units(), scene(false), true).get(0).beds.containsKey("rain"));
    }

    @Test
    public void weatherUnderARoofPlaysOnlyFromItsSentenceOnDevice()
    {
        // wind described in the opening (whole scene) under the library: dropped on device, kept in the cloud
        String json = "{\"scene_1\": {\"bed_wind\": {\"first\": \"U000\", \"end\": \"scene_end\"},"
                + "\"bed_rain\": {\"first\": \"U004\", \"end\": \"scene_end\"}}}";
        ChainTiming.SceneTiming local = ChainTiming.decode(reply(json), units(), scene(false), true).get(0);
        assertFalse(local.beds.containsKey("wind"));
        assertArrayEquals2(4, null, local.beds.get("rain"));
        assertTrue(ChainTiming.decode(reply(json), units(), scene(false), false).get(0).beds.containsKey("wind"));
    }

    @Test
    public void hitsAreSortedDedupedAndNeverBodySoundsOrBadIds()
    {
        ChainTiming.SceneTiming s = ChainTiming.decode(reply("{\"scene_1\": {\"sounds\": ["
                + "{\"at\": \"U004\", \"key\": \"door\"}, {\"at\": \"U003\", \"key\": \"page_turn\"},"
                + "{\"at\": \"U004\", \"key\": \"door\"}, {\"at\": \"U005\", \"key\": \"sigh\"},"
                + "{\"at\": \"U9x\", \"key\": \"knock\"}, {\"at\": \"U099\", \"key\": \"knock\"}, \"junk\"]}}"),
                units(), scene(false), false).get(0);
        assertEquals(Arrays.asList("page_turn", "door"), s.hitKeys);
        assertEquals(Arrays.asList(3, 4), s.hitUnits);
    }

    @Test
    public void malformedReplyLeavesEveryBedWholeAndNoHits()
    {
        ChainTiming.SceneTiming s = ChainTiming.decode(reply("{\"scene_1\": \"oops\"}"), units(), scene(false), false)
                .get(0);
        assertEquals(3, s.beds.size());
        for (Integer[] se : s.beds.values()) { assertArrayEquals2(null, null, se); }
        assertTrue(s.hitKeys.isEmpty());
    }

    @Test
    public void cuesCarryByteSpansOfTheirSentencesAndTheCapAndNoBodySounds()
    {
        List<ChainUnits.Unit> us = units();
        List<JsonObject> scenes = scene(false);
        List<ChainTiming.SceneTiming> t = ChainTiming.decode(reply("{\"scene_1\": {"
                + "\"bed_rain\": {\"first\": \"U003\", \"end\": \"U006\"},"
                + "\"bed_wind\": {\"first\": \"not_described\", \"end\": \"scene_end\"},"
                + "\"new_bed\": [{\"key\": \"river\", \"start\": \"U007\"}],"
                + "\"sounds\": [{\"at\": \"U004\", \"key\": \"door\"}, {\"at\": \"U006\", \"key\": \"dripping\"},"
                + "{\"at\": \"U007\", \"key\": \"door\"}]}}"), us, scenes, true);
        ChainTiming.toCues(scenes, t, us);
        JsonArray cues = scenes.get(0).getAsJsonArray("sound_cues");
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < cues.size(); i++)
        {
            keys.add(cues.get(i).getAsJsonObject().get("key").getAsString()
                    + "/" + cues.get(i).getAsJsonObject().get("role").getAsString());
        }
        // wind dropped (not described, on device); river added; timed one-shots first, then page_turn; no sigh
        assertEquals(Arrays.asList("library/bed", "rain/bed", "dread/bed", "river/bed", "door/oneshot",
                "dripping/oneshot", "page_turn/oneshot"), keys);
        JsonObject rain = cues.get(1).getAsJsonObject();
        assertEquals(span(us.get(3)), rain.get("from"));
        assertEquals(span(us.get(6)), rain.get("until"));
        assertEquals(span(us.get(7)), cues.get(3).getAsJsonObject().get("from"));
        JsonObject door = cues.get(4).getAsJsonObject();
        assertEquals(6, door.get("prominence").getAsInt());   // pass 5's own values kept
        JsonArray at = new JsonArray();
        at.add(span(us.get(4)));
        at.add(span(us.get(7)));
        assertEquals(at, door.get("at"));
        assertEquals(5, cues.get(5).getAsJsonObject().get("prominence").getAsInt());   // a new one-shot
        assertEquals("looked at, no moment: an empty 'at'", new JsonArray(), cues.get(6).getAsJsonObject().get("at"));
        // the span is the sentence's bytes in the chunk text
        byte[] text = String.join("\n", LINES).getBytes(StandardCharsets.UTF_8);
        JsonArray s4 = span(us.get(4));
        assertEquals(LINES[4], new String(text, s4.get(0).getAsInt(), s4.get(1).getAsInt() - s4.get(0).getAsInt(),
                StandardCharsets.UTF_8));
    }

    @Test
    public void atMostSixOneShotKeys()
    {
        List<ChainUnits.Unit> us = units();
        List<JsonObject> scenes = scene(false);
        StringBuilder sounds = new StringBuilder();
        String[] keys = {"knock", "bells", "chains", "lock", "whistle", "coins", "creaking"};
        for (int i = 0; i < keys.length; i++)
        {
            if (i > 0) { sounds.append(','); }
            sounds.append("{\"at\": \"U00").append(i % 8 == 2 ? 3 : i % 8).append("\", \"key\": \"")
                    .append(keys[i]).append("\"}");
        }
        ChainTiming.toCues(scenes, ChainTiming.decode(reply("{\"scene_1\": {\"sounds\": [" + sounds + "]}}"), us,
                scenes, false), us);
        int shots = 0;
        for (int i = 0; i < scenes.get(0).getAsJsonArray("sound_cues").size(); i++)
        {
            shots += "oneshot".equals(scenes.get(0).getAsJsonArray("sound_cues").get(i).getAsJsonObject()
                    .get("role").getAsString()) ? 1 : 0;
        }
        assertEquals(ChainTiming.ONESHOT_CAP, shots);
    }

    @Test
    public void aSceneWithoutUnitsIsNotAsked()
    {
        List<JsonObject> scenes = scene(false);
        JsonObject empty = new JsonObject();
        empty.addProperty("start_line", 9);
        empty.addProperty("end_line", 9);
        empty.add("sound_cues", new JsonArray());
        scenes.add(empty);
        assertNull(ChainTiming.decode(new JsonObject(), units(), scenes, false).get(1));
    }

    private static JsonArray span(ChainUnits.Unit u)
    {
        JsonArray a = new JsonArray();
        a.add(u.byteStart);
        a.add(u.byteEnd);
        return a;
    }

    private static void assertArrayEquals2(Integer start, Integer end, Integer[] got)
    {
        assertEquals(start, got[0]);
        assertEquals(end, got[1]);
    }
}
