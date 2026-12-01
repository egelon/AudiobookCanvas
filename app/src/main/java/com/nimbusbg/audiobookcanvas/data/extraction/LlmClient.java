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

    /**
     * The model's context window in tokens, prompt and reply together, when the chain has to plan for it;
     * 0 when it does not (the cloud models read far more than a chunk's requests). With a window, the
     * chain checks a request that grows with the number of scenes against it BEFORE sending
     * ({@link ChainBudget}).
     */
    default int contextTokens()
    {
        return 0;
    }
}
