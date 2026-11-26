package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.network.ChunkExtractionResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.util.PerformanceTags;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The NER item of the unified schema carries per-line {@code mood} + {@code performance}. */
public class ChunkExtractionSchemaPerformanceTest {

    private static JsonObject nerItem() {
        JsonObject root = JsonParser.parseString(new ChunkExtractionResponseSchema().getSchema())
                .getAsJsonObject();
        return root.getAsJsonObject("schema").getAsJsonObject("properties")
                .getAsJsonObject("ner_block").getAsJsonObject("items");
    }

    @Test
    public void nerItemDeclaresMoodEnumAndPerformanceBothRequired() {
        JsonObject item = nerItem();
        JsonObject props = item.getAsJsonObject("properties");

        JsonObject mood = props.getAsJsonObject("mood");
        assertNotNull(mood);
        assertEquals("string", mood.get("type").getAsString());
        List<String> enumVals = new ArrayList<>();
        for (com.google.gson.JsonElement e : mood.getAsJsonArray("enum")) enumVals.add(e.getAsString());
        List<String> expected = new ArrayList<>(PerformanceTags.MOODS);
        expected.add("");
        assertEquals(expected, enumVals);
        assertEquals(11, enumVals.size());

        JsonObject perf = props.getAsJsonObject("performance");
        assertNotNull(perf);
        assertEquals("string", perf.get("type").getAsString());

        JsonArray req = item.getAsJsonArray("required");
        List<String> required = new ArrayList<>();
        for (com.google.gson.JsonElement e : req) required.add(e.getAsString());
        assertTrue(required.containsAll(Arrays.asList("mood", "performance")));
        assertEquals("every property must be required (strict)", props.size(), required.size());
    }

    @Test
    public void parsedCharacterLineExposesMoodAndPerformance() {
        String json = "{\"characterLines\":[{\"line\":\"No!\",\"character\":\"Ivan\","
                + "\"surface_form\":\"Ivan\",\"canonical_name\":\"Ivan\",\"is_new_entity\":false,"
                + "\"confidence\":0.9,\"emotion\":\"furious\",\"mood\":\"angry\","
                + "\"performance\":\"((( No ))) <gasp>!\"}]}";
        GptCompletion c = new Gson().fromJson(json, GptCompletion.class);
        assertEquals("angry", c.getCharacterLines().get(0).getMood());
        assertEquals("((( No ))) <gasp>!", c.getCharacterLines().get(0).getPerformance());
    }
}
