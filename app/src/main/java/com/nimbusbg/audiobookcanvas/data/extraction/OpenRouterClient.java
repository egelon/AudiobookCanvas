package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * OpenRouter chat completions with a strict JSON-schema response format, the way the lab ran the free
 * Nemotron model ({@code OR_PROVIDER=} unpinned, {@code OR_REASONING=off}: temperature / top_p / seed only,
 * reasoning off). The key is the USER's own (OAuth PKCE or pasted), never the app's, and never the OpenAI
 * client's: this class has its own plain OkHttp client.
 *
 * <p>Free endpoints do not always enforce {@code required}: a reply cut short is salvaged and the missing
 * top-level keys are asked again (same prompt, a schema of only those keys), up to 3 times. Rate limits
 * (HTTP 429 per minute) are waited out; the daily free-model limit fails the call at once.</p>
 */
public final class OpenRouterClient implements LlmClient
{
    public static final String DEFAULT_MODEL = "nvidia/nemotron-3.5-super-vl:free";
    static final String URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static OkHttpClient http;

    private final String key;
    private final String model;

    public OpenRouterClient(String key, String model)
    {
        this.key = key == null ? "" : key.trim();
        this.model = model == null || model.isEmpty() ? DEFAULT_MODEL : model;
    }

    /** The plain client shared by the cloud providers (never the OpenAI client: it attaches the OpenAI key). */
    public static synchronized OkHttpClient http()
    {
        if (http == null)
        {
            http = new OkHttpClient.Builder()
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(300, TimeUnit.SECONDS)
                    .callTimeout(330, TimeUnit.SECONDS)
                    .writeTimeout(60, TimeUnit.SECONDS)
                    .build();
        }
        return http;
    }

    @Override
    public JsonObject call(String name, String system, String user, JsonObject schema, int seed, int maxTokens)
            throws IOException
    {
        JsonObject data = null;
        JsonObject want = schema;
        for (int round = 0; round < 4; round++)
        {
            JsonObject part = JsonSalvage.parseObject(post(body(name, system, user, want, seed, maxTokens)));
            if (part == null) { break; }
            if (data == null) { data = part; }
            else { for (String k : part.keySet()) { data.add(k, part.get(k)); } }
            List<String> missing = missing(schema, data);
            if (missing.isEmpty() || round == 3) { break; }
            want = subSchema(schema, missing);
        }
        return data;
    }

    static List<String> missing(JsonObject schema, JsonObject data)
    {
        List<String> out = new ArrayList<>();
        JsonElement req = schema.get("required");
        if (req != null && req.isJsonArray())
        {
            for (JsonElement k : req.getAsJsonArray())
            {
                if (!data.has(k.getAsString())) { out.add(k.getAsString()); }
            }
        }
        return out;
    }

    static JsonObject subSchema(JsonObject schema, List<String> keys)
    {
        JsonObject s = schema.deepCopy();
        JsonObject props = new JsonObject();
        JsonArray req = new JsonArray();
        for (String k : keys)
        {
            props.add(k, schema.getAsJsonObject("properties").get(k));
            req.add(k);
        }
        s.add("properties", props);
        s.add("required", req);
        return s;
    }

    private JsonObject body(String name, String system, String user, JsonObject schema, int seed, int maxTokens)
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
        b.addProperty("max_tokens", maxTokens);
        b.addProperty("seed", seed);
        b.addProperty("temperature", 0.2);
        b.addProperty("top_p", 0.95);
        JsonObject reasoning = new JsonObject();
        reasoning.addProperty("enabled", false);
        b.add("reasoning", reasoning);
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

    /** One request with rate-limit / server-error retries; returns the assistant content. */
    private String post(JsonObject body) throws IOException
    {
        if (key.isEmpty()) { throw new IOException("OpenRouter is not connected"); }
        Request req = new Request.Builder().url(URL)
                .header("Authorization", "Bearer " + key)
                .header("X-Title", "Audiobook Canvas")
                .post(RequestBody.create(body.toString(), JSON))
                .build();
        IOException last = null;
        for (int attempt = 0; attempt < 6; attempt++)
        {
            try (Response r = http().newCall(req).execute())
            {
                String text = r.body() != null ? r.body().string() : "";
                if (r.isSuccessful())
                {
                    JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                    if (o.has("error")) { throw new IOException("OpenRouter: " + o.get("error")); }
                    JsonArray choices = o.getAsJsonArray("choices");
                    if (choices == null || choices.size() == 0) { return null; }
                    JsonElement content = choices.get(0).getAsJsonObject().getAsJsonObject("message").get("content");
                    return content == null || content.isJsonNull() ? null : content.getAsString();
                }
                if (r.code() == 401 || r.code() == 403)
                {
                    throw new IOException("OpenRouter key rejected (HTTP " + r.code() + ")");
                }
                if (r.code() == 402) { throw new IOException("OpenRouter: payment required (HTTP 402)"); }
                if (r.code() == 429 && isDaily(text))
                {
                    throw new IOException("OpenRouter daily free-model limit reached; it resets at midnight UTC");
                }
                if (r.code() != 429 && r.code() < 500) { throw new IOException("OpenRouter HTTP " + r.code()); }
                last = new IOException("OpenRouter HTTP " + r.code());
                sleep(retryAfter(r, attempt));
            }
            catch (IOException e)
            {
                if (Thread.currentThread().isInterrupted()
                        || (e.getMessage() != null && e.getMessage().startsWith("OpenRouter"))) { throw e; }
                last = e;   // network: retry
                sleep(5000L * (attempt + 1));
            }
            catch (RuntimeException e)
            {
                throw new IOException("OpenRouter: unreadable reply", e);
            }
        }
        throw last != null ? last : new IOException("OpenRouter failed");
    }

    static boolean isDaily(String body)
    {
        String b = body == null ? "" : body.toLowerCase(java.util.Locale.ROOT);
        return b.contains("per-day") || b.contains("per day") || b.contains("free-models-per-day");
    }

    private static long retryAfter(Response r, int attempt)
    {
        String h = r.header("Retry-After");
        try
        {
            if (h != null) { return Math.min(120_000L, (long) (Double.parseDouble(h.trim()) * 1000)); }
        }
        catch (NumberFormatException ignored)
        {
            // use back-off
        }
        return 5000L * (attempt + 1);
    }

    private static void sleep(long ms) throws IOException
    {
        try
        {
            Thread.sleep(ms);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }
}
