package com.nimbusbg.audiobookcanvas.data.extraction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * The timing pass on another provider's production JSON ({@link ExtractionChain#addTiming}: the OpenAI
 * provider's second request) and the OpenAI client that sends it ({@link OpenAiChainClient}).
 */
public class AddTimingTest
{
    private static final String TEXT = "The rain had not stopped since morning, drumming on the old roof.\n"
            + "Somebody knocked twice on the heavy door of the inn, and waited.\n"
            + "Inside, the fire in the hearth crackled and spat as the logs settled.";

    private static String production()
    {
        return "{\"ner_block\":[],\"scene_breakdown\":[{\"start_line\":0,\"end_line\":2,\"continues_open\":false,"
                + "\"sound_cues\":[{\"key\":\"interior_room\",\"role\":\"bed\",\"intensity\":3,\"prominence\":5},"
                + "{\"key\":\"knock\",\"role\":\"oneshot\",\"intensity\":5,\"prominence\":6,\"density_per_min\":1}]}]}";
    }

    @Test
    public void anotherProvidersScenesGetTheirAnchors()
    {
        LlmClient fake = (name, system, user, schema, seed, maxTokens) -> {
            assertEquals("timing", name);
            return JsonParser.parseString("{\"scene_1\":{\"new_bed\":[],"
                    + "\"sounds\":[{\"at\":\"U001\",\"key\":\"knock\"}]}}").getAsJsonObject();
        };
        JsonObject out = JsonParser.parseString(production()).getAsJsonObject();
        new ExtractionChain(fake, SemanticVocabulary.KEYS).addTiming(TEXT, "en_US", out, null);
        JsonArray cues = out.getAsJsonArray("scene_breakdown").get(0).getAsJsonObject().getAsJsonArray("sound_cues");
        JsonObject knock = cues.get(1).getAsJsonObject();
        assertEquals("knock", knock.get("key").getAsString());
        JsonArray at = knock.getAsJsonArray("at").get(0).getAsJsonArray();
        byte[] b = TEXT.getBytes(StandardCharsets.UTF_8);
        assertEquals("Somebody knocked twice on the heavy door of the inn, and waited.",
                new String(b, at.get(0).getAsInt(), at.get(1).getAsInt() - at.get(0).getAsInt(), StandardCharsets.UTF_8));
    }

    @Test
    public void aFailedTimingCallLeavesTheCuesAsTheyWere()
    {
        LlmClient failing = (name, system, user, schema, seed, maxTokens) -> { throw new IOException("HTTP 500"); };
        JsonObject out = JsonParser.parseString(production()).getAsJsonObject();
        new ExtractionChain(failing, SemanticVocabulary.KEYS).addTiming(TEXT, "en_US", out, null);
        assertEquals(JsonParser.parseString(production()), out);
    }

    @Test
    public void openAiGetsTheReasoningSettingsAndARelaxedStrictSchema() throws Exception
    {
        MockWebServer server = new MockWebServer();
        server.start();
        try
        {
            String reply = "{\"scene_1\":{\"sounds\":[{\"at\":\"U001\",\"key\":\"knok\"}]}}";
            JsonObject body = new JsonObject();
            JsonArray choices = new JsonArray();
            JsonObject choice = new JsonObject(), msg = new JsonObject();
            msg.addProperty("content", reply);
            choice.add("message", msg);
            choices.add(choice);
            body.add("choices", choices);
            server.enqueue(new MockResponse().setBody(body.toString()));

            JsonObject schema = JsonParser.parseString("{\"type\":\"object\",\"properties\":{\"scene_1\":{"
                    + "\"type\":\"object\",\"properties\":{\"sounds\":{\"type\":\"array\",\"maxItems\":8,\"items\":{"
                    + "\"type\":\"object\",\"properties\":{\"at\":{\"enum\":[\"U001\",\"U002\"]},"
                    + "\"key\":{\"enum\":[\"knock\",\"door\"]}},\"required\":[\"at\",\"key\"],"
                    + "\"additionalProperties\":false}}},\"required\":[\"sounds\"],\"additionalProperties\":false}},"
                    + "\"required\":[\"scene_1\"],\"additionalProperties\":false}").getAsJsonObject();
            JsonObject data = new OpenAiChainClient(" sk-test ", "gpt-6.2-sol", server.url("/v1/chat/completions").toString())
                    .call("timing", "sys", "usr", schema, 1, 3000);

            RecordedRequest r = server.takeRequest();
            assertEquals("Bearer sk-test", r.getHeader("Authorization"));
            JsonObject sent = JsonParser.parseString(r.getBody().readUtf8()).getAsJsonObject();
            assertEquals("gpt-6.2-sol", sent.get("model").getAsString());
            assertEquals("low", sent.get("reasoning_effort").getAsString());
            assertNotNull(sent.get("max_completion_tokens"));
            assertFalse("a reasoning model rejects sampling parameters", sent.has("temperature") || sent.has("max_tokens"));
            JsonObject js = sent.getAsJsonObject("response_format").getAsJsonObject("json_schema");
            assertTrue(js.get("strict").getAsBoolean());
            assertFalse("no enum reaches OpenAI's 1,000-value limit", js.get("schema").toString().contains("enum"));
            assertEquals("snapped back inside the schema", "knock", data.getAsJsonObject("scene_1")
                    .getAsJsonArray("sounds").get(0).getAsJsonObject().get("key").getAsString());
        }
        finally
        {
            server.shutdown();
        }
    }
}
