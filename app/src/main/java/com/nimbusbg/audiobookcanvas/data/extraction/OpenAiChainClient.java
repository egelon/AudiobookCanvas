package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * The OpenAI provider (gpt-6.2-sol, the default) as a chain client, for the ONE chain step it runs: the
 * sound-timing pass after its single extraction call ({@link ExtractionChain#addTiming}). Synchronous, on
 * {@code CloudLlmRepository}'s thread.
 *
 * <p>The request is the chain's (same system, user and schema) with OpenAI's reasoning settings: the model
 * {@code GptApiRepository.TEXT_MODEL}, {@code reasoning_effort} low, {@code max_completion_tokens}; never the
 * sampling parameters it rejects. The schema goes strict but with EVERY enum relaxed to a plain string
 * ({@link GeminiClient#relax}): strict mode allows at most 1,000 enum values in a schema and the timing schema
 * lists every sentence id per slot. The reply is snapped back inside the original schema
 * ({@link GeminiClient#snap}), and the timing decoder drops any id or key still outside it.</p>
 *
 * <p>The key is the user's, read from the vault by the caller at call time, trimmed, sent only in the
 * {@code Authorization} header on the plain client ({@link OpenRouterClient#http()}), never logged.</p>
 */
public final class OpenAiChainClient implements LlmClient
{
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final String key;
    private final String model;
    private final String endpoint;

    public OpenAiChainClient(String key, String model, String endpoint)
    {
        this.key = key == null ? "" : key.trim();
        this.model = model;
        this.endpoint = endpoint;
    }

    @Override
    public JsonObject call(String name, String system, String user, JsonObject schema, int seed, int maxTokens)
            throws IOException
    {
        if (key.isEmpty()) { throw new IOException("OpenAI: no API key"); }
        String text = post(body(name, system, user, GeminiClient.relax(schema, 0), maxTokens));
        if (text == null || text.trim().isEmpty()) { return null; }
        JsonElement data;
        try
        {
            data = JsonParser.parseString(text);
        }
        catch (RuntimeException e)
        {
            return null;
        }
        return data.isJsonObject() ? GeminiClient.snap(data, schema).getAsJsonObject() : null;
    }

    JsonObject body(String name, String system, String user, JsonObject schema, int maxTokens)
    {
        JsonArray msgs = new JsonArray();
        JsonObject sys = new JsonObject();
        sys.addProperty("role", "system");
        sys.addProperty("content", system);
        JsonObject usr = new JsonObject();
        usr.addProperty("role", "user");
        usr.addProperty("content", user);
        msgs.add(sys);
        msgs.add(usr);
        JsonObject b = new JsonObject();
        b.addProperty("model", model);
        b.add("messages", msgs);
        b.addProperty("reasoning_effort", "low");
        // room for the reasoning tokens on top of the reply the pass asks for
        b.addProperty("max_completion_tokens", Math.max(maxTokens, 0) + 8000);
        JsonObject js = new JsonObject();
        js.addProperty("name", name);
        js.addProperty("strict", true);
        js.add("schema", schema);
        JsonObject rf = new JsonObject();
        rf.addProperty("type", "json_schema");
        rf.add("json_schema", js);
        b.add("response_format", rf);
        return b;
    }

    /** One request; a 429 or a server error is retried twice. Returns the assistant content. */
    private String post(JsonObject body) throws IOException
    {
        Request req = new Request.Builder().url(endpoint)
                .header("Authorization", "Bearer " + key)
                .post(RequestBody.create(body.toString(), JSON))
                .build();
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++)
        {
            try (Response r = OpenRouterClient.http().newCall(req).execute())
            {
                String text = r.body() != null ? r.body().string() : "";
                if (r.isSuccessful())
                {
                    JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                    JsonArray choices = o.getAsJsonArray("choices");
                    if (choices == null || choices.size() == 0) { return null; }
                    JsonObject msg = choices.get(0).getAsJsonObject().getAsJsonObject("message");
                    JsonElement content = msg == null ? null : msg.get("content");
                    return content == null || content.isJsonNull() ? null : content.getAsString();
                }
                if (r.code() != 429 && r.code() < 500) { throw new IOException("OpenAI HTTP " + r.code()); }
                last = new IOException("OpenAI HTTP " + r.code());
            }
            catch (RuntimeException e)
            {
                throw new IOException("OpenAI: unreadable reply", e);
            }
            try
            {
                Thread.sleep(2000L << attempt);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new IOException("OpenAI: interrupted", e);
            }
        }
        throw last;
    }
}
