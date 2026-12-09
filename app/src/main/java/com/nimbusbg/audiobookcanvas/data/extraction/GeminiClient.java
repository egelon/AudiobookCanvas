package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Gemini API {@code generateContent} (REST, no SDK) with the JSON schema enforced by the server, the way
 * the lab ran Flash-Lite ({@code lab/gemini.py}: thinking MINIMAL, temperature 0.2, seeded). The key is the
 * USER's own AI Studio key, sent as {@code x-goog-api-key}; never logged.
 *
 * <p>A schema Gemini cannot compile ("too many states": the sound pass) is sent again with long enums and
 * number / array bounds relaxed ({@link #relax}), the reply snapped back inside the original schema
 * ({@link #snap}); still too big, the top-level keys are asked in halves and merged. Free-tier quota counts
 * failed requests too: a 503 is retried once, a per-minute 429 up to 3 times, a daily 429 never.</p>
 */
public final class GeminiClient implements LlmClient
{
    public static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";
    static final String URL = "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Set<String> BOUNDS = new HashSet<>(Arrays.asList("minimum", "maximum", "minItems", "maxItems"));

    private final String key;
    private final String model;

    public GeminiClient(String key, String model)
    {
        this.key = key == null ? "" : key.trim();
        this.model = model == null || model.isEmpty() ? DEFAULT_MODEL : model;
    }

    /** Thrown inside the client for a schema the server cannot compile. */
    private static final class TooManyStates extends IOException
    {
        TooManyStates(String m) { super(m); }
    }

    @Override
    public JsonObject call(String name, String system, String user, JsonObject schema, int seed, int maxTokens)
            throws IOException
    {
        int budget = Math.max(maxTokens, 8192);
        if ("timing".equals(name))
        {
            // The timing schema lists every sentence id per slot: far past what Gemini compiles. Relaxed up
            // front, so no refused request costs the free quota; the decoder drops ids still outside it.
            JsonObject d = generate(system, user, relax(schema, 0), seed, budget);
            return d == null ? null : snap(d, schema).getAsJsonObject();
        }
        try
        {
            return generate(system, user, schema, seed, budget);
        }
        catch (TooManyStates first)
        {
            for (int n : new int[]{40, 0})   // long enums first, then every enum
            {
                try
                {
                    JsonObject d = generate(system, user, relax(schema, n), seed, budget);
                    return d == null ? null : snap(d, schema).getAsJsonObject();
                }
                catch (TooManyStates again)
                {
                    // relax further
                }
            }
            List<String> keys = new ArrayList<>(schema.getAsJsonObject("properties").keySet());
            if (keys.size() < 2) { throw first; }
            JsonObject merged = new JsonObject();
            int half = keys.size() / 2;
            for (List<String> ks : Arrays.asList(keys.subList(0, half), keys.subList(half, keys.size())))
            {
                JsonObject part = call(name, system, user, OpenRouterClient.subSchema(schema, ks), seed, maxTokens);
                if (part == null) { return null; }
                for (Map.Entry<String, JsonElement> e : part.entrySet()) { merged.add(e.getKey(), e.getValue()); }
            }
            return merged;
        }
    }

    /** Long enums ({@code > n} values) become plain strings; number and array bounds are dropped. */
    static JsonElement relax(JsonElement schema, int n)
    {
        if (schema.isJsonObject())
        {
            JsonObject in = schema.getAsJsonObject(), out = new JsonObject();
            for (Map.Entry<String, JsonElement> e : in.entrySet())
            {
                if (BOUNDS.contains(e.getKey())) { continue; }
                out.add(e.getKey(), relax(e.getValue(), n));
            }
            if (in.has("enum") && in.get("enum").isJsonArray() && in.getAsJsonArray("enum").size() > n)
            {
                out.remove("enum");
            }
            return out;
        }
        if (schema.isJsonArray())
        {
            JsonArray out = new JsonArray();
            for (JsonElement e : schema.getAsJsonArray()) { out.add(relax(e, n)); }
            return out;
        }
        return schema;
    }

    static JsonObject relax(JsonObject schema, int n)
    {
        return relax((JsonElement) schema, n).getAsJsonObject();
    }

    /**
     * Back inside the original schema: a string outside its enum becomes the closest value (similarity
     * >= 0.6, else left as is and scored as wrong); numbers clamped to minimum/maximum; arrays cut to maxItems.
     */
    static JsonElement snap(JsonElement data, JsonElement schemaEl)
    {
        if (data == null || schemaEl == null || !schemaEl.isJsonObject()) { return data; }
        JsonObject schema = schemaEl.getAsJsonObject();
        if (schema.has("enum") && data.isJsonPrimitive() && data.getAsJsonPrimitive().isString())
        {
            String v = data.getAsString();
            String best = null;
            double bestScore = 0.6;
            for (JsonElement e : schema.getAsJsonArray("enum"))
            {
                if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) { continue; }
                if (e.getAsString().equals(v)) { return data; }
                double s = similarity(v, e.getAsString());
                if (s >= bestScore && (best == null || s > bestScore)) { best = e.getAsString(); bestScore = s; }
            }
            return best == null ? data : new JsonPrimitive(best);
        }
        if (data.isJsonPrimitive() && data.getAsJsonPrimitive().isNumber())
        {
            double d = data.getAsDouble();
            boolean changed = false;
            if (schema.has("minimum") && d < schema.get("minimum").getAsDouble()) { d = schema.get("minimum").getAsDouble(); changed = true; }
            if (schema.has("maximum") && d > schema.get("maximum").getAsDouble()) { d = schema.get("maximum").getAsDouble(); changed = true; }
            if (!changed) { return data; }
            return d == Math.rint(d) ? new JsonPrimitive((long) d) : new JsonPrimitive(d);
        }
        if (data.isJsonObject() && schema.has("properties"))
        {
            JsonObject out = new JsonObject(), props = schema.getAsJsonObject("properties");
            for (Map.Entry<String, JsonElement> e : data.getAsJsonObject().entrySet())
            {
                out.add(e.getKey(), snap(e.getValue(), props.get(e.getKey())));
            }
            return out;
        }
        if (data.isJsonArray() && schema.has("items"))
        {
            JsonArray out = new JsonArray();
            int max = schema.has("maxItems") ? schema.get("maxItems").getAsInt() : Integer.MAX_VALUE;
            for (JsonElement e : data.getAsJsonArray())
            {
                if (out.size() >= max) { break; }
                out.add(snap(e, schema.get("items")));
            }
            return out;
        }
        return data;
    }

    /** difflib.SequenceMatcher-style ratio: 2 * matches / total, matches from longest common blocks. */
    static double similarity(String a, String b)
    {
        int total = a.length() + b.length();
        return total == 0 ? 1.0 : 2.0 * matches(a, 0, a.length(), b, 0, b.length()) / total;
    }

    private static int matches(String a, int a0, int a1, String b, int b0, int b1)
    {
        int bestLen = 0, bi = 0, bj = 0;
        for (int i = a0; i < a1; i++)
        {
            for (int j = b0; j < b1; j++)
            {
                int k = 0;
                while (i + k < a1 && j + k < b1 && a.charAt(i + k) == b.charAt(j + k)) { k++; }
                if (k > bestLen) { bestLen = k; bi = i; bj = j; }
            }
        }
        if (bestLen == 0) { return 0; }
        return bestLen + matches(a, a0, bi, b, b0, bj) + matches(a, bi + bestLen, a1, b, bj + bestLen, b1);
    }

    private JsonObject generate(String system, String user, JsonObject schema, int seed, int maxTokens)
            throws IOException
    {
        if (key.isEmpty()) { throw new IOException("Gemini key is not set"); }
        JsonObject gen = new JsonObject();
        gen.addProperty("responseMimeType", "application/json");
        gen.add("responseJsonSchema", schema);
        gen.addProperty("maxOutputTokens", maxTokens);
        gen.addProperty("seed", seed);
        gen.addProperty("temperature", 0.2);
        JsonObject thinking = new JsonObject();
        thinking.addProperty("thinkingLevel", "MINIMAL");
        gen.add("thinkingConfig", thinking);
        JsonObject body = new JsonObject();
        body.add("systemInstruction", parts(system));
        JsonArray contents = new JsonArray();
        JsonObject turn = parts(user);
        turn.addProperty("role", "user");
        contents.add(turn);
        body.add("contents", contents);
        body.add("generationConfig", gen);
        Request req = new Request.Builder().url(String.format(Locale.ROOT, URL, model))
                .header("x-goog-api-key", key)
                .post(RequestBody.create(body.toString(), JSON))
                .build();
        for (int attempt = 0; attempt < 4; attempt++)
        {
            String text;
            int code;
            try (Response r = OpenRouterClient.http().newCall(req).execute())
            {
                code = r.code();
                text = r.body() != null ? r.body().string() : "";
            }
            if (code >= 200 && code < 300) { return reply(text); }
            if (code == 400 && text.contains("too many states")) { throw new TooManyStates("Gemini: schema too large"); }
            if (code == 400 && text.contains("API_KEY_INVALID") || code == 401 || code == 403)
            {
                throw new IOException("Gemini key rejected (HTTP " + code + ")");
            }
            boolean daily = text.contains("PerDay") || text.contains("per day");
            if (code == 429 && daily)
            {
                throw new IOException("Gemini daily free quota reached; it resets at midnight Pacific time");
            }
            if ((code == 429 && attempt < 3) || ((code == 500 || code == 503) && attempt < 1))
            {
                sleep(60_000L * (attempt + 1));
                continue;
            }
            throw new IOException("Gemini HTTP " + code);
        }
        throw new IOException("Gemini failed");
    }

    private static JsonObject parts(String text)
    {
        JsonObject part = new JsonObject();
        part.addProperty("text", text);
        JsonArray arr = new JsonArray();
        arr.add(part);
        JsonObject o = new JsonObject();
        o.add("parts", arr);
        return o;
    }

    /** The candidate's non-thought text parts as a JSON object (null when it is not JSON). */
    static JsonObject reply(String body)
    {
        try
        {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            JsonArray cands = o.getAsJsonArray("candidates");
            if (cands == null || cands.size() == 0) { return null; }
            JsonObject content = cands.get(0).getAsJsonObject().getAsJsonObject("content");
            if (content == null || !content.has("parts")) { return null; }
            StringBuilder sb = new StringBuilder();
            for (JsonElement p : content.getAsJsonArray("parts"))
            {
                JsonObject po = p.getAsJsonObject();
                if (po.has("thought") && po.get("thought").getAsBoolean()) { continue; }
                if (po.has("text")) { sb.append(po.get("text").getAsString()); }
            }
            return JsonSalvage.parseObject(sb.toString());
        }
        catch (RuntimeException e)
        {
            return null;
        }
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
