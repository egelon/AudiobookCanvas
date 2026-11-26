package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonObject;

import java.io.IOException;

/**
 * One structured-output model call, made SYNCHRONOUSLY (callers run on a background executor, never the
 * main thread). Implemented per provider ({@link OpenRouterClient}, {@link GeminiClient}).
 */
public interface LlmClient
{
    /**
     * @return the reply's JSON object, or null when the model produced no usable JSON (the caller may
     *         retry with another seed)
     * @throws IOException transport failure, quota exhausted, bad key: the chunk fails and is retried later
     */
    JsonObject call(String name, String system, String user, JsonObject schema, int seed, int maxTokens)
            throws IOException;
}
