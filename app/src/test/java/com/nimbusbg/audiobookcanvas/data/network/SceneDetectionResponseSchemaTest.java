package com.nimbusbg.audiobookcanvas.data.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

/**
 * The schema is a hand-written JSON string sent as an OpenAI strict
 * {@code json_schema} response format; a typo there fails the API call at runtime,
 * not at compile time. These pure-JVM checks guard the shape.
 */
public class SceneDetectionResponseSchemaTest {

    private JsonObject parse() {
        return JsonParser.parseString(new SceneDetectionResponseSchema().getSchema()).getAsJsonObject();
    }

    @Test
    public void schemaIsWellFormedJson() {
        JsonObject root = parse();
        assertEquals("scene_detection_response", root.get("name").getAsString());
        assertTrue(root.get("strict").getAsBoolean());
    }

    @Test
    public void rootRequiresOnlyScenesArray() {
        JsonObject schema = parse().getAsJsonObject("schema");
        JsonArray required = schema.getAsJsonArray("required");
        assertEquals(1, required.size());
        assertEquals("scenes", required.get(0).getAsString());
        assertTrue(schema.getAsJsonObject("properties").has("scenes"));
        // No NER fields leaked into the dedicated scene schema.
        assertTrue(!schema.getAsJsonObject("properties").has("characterLines"));
    }

    @Test
    public void sceneItemHasAllFieldsTheParserReads() {
        JsonObject sceneItem = parse().getAsJsonObject("schema")
                .getAsJsonObject("properties")
                .getAsJsonObject("scenes")
                .getAsJsonObject("items");
        JsonObject props = sceneItem.getAsJsonObject("properties");
        for (String field : new String[]{
                "start_line", "end_line", "valence", "arousal", "primary", "secondary",
                "description", "participants", "continues_open", "open_at_end"}) {
            assertTrue("missing scene field: " + field, props.has(field));
        }
        assertTrue(!sceneItem.get("additionalProperties").getAsBoolean());
    }
}
