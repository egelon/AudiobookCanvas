package com.nimbusbg.audiobookcanvas.debug;

import android.content.Context;
import android.util.Log;

import com.google.gson.JsonObject;
import com.nimbusbg.audiobookcanvas.data.extraction.JsonSalvage;
import com.nimbusbg.audiobookcanvas.data.extraction.LlmClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.repository.ModelActivity;
import com.nimbusbg.kittentts.KittenSupport;
import com.nimbusbg.llamaspike.LlamaSpike;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * DEBUG BUILDS ONLY: the extraction chain on the side-loaded Gemma 4 E4B GGUF through {@code :llamaspike}
 * (the same engine, template, grammar and sampler the phone replay was scored with: thinking off, so the
 * JSON-schema grammar applies from the first token; temperature 0.2; 16K context; 6 threads).
 *
 * <p>Model: the first {@code *.gguf} whose name contains "gemma" in
 * {@code getExternalFilesDir(null)/llm_models/} (where the LLM spike reads it). Loaded on first use
 * (~5 GB of RAM) and kept loaded for the following chunks; {@link #release} frees it. The CPU gate
 * ({@code KittenSupport.isDeviceSupported}) must pass before the native library is touched.</p>
 */
final class LocalGemmaFactory implements LocalLlm.Factory
{
    private static final String TAG = "LocalGemma";
    private static final int CONTEXT_TOKENS = 16384;
    private static final int THREADS = 6;
    private static final float TEMPERATURE = 0.2f;

    private LlamaSpike llm;
    private File loaded;

    static File modelFile(Context ctx)
    {
        File dir = new File(ctx.getExternalFilesDir(null), "llm_models");
        File[] found = dir.listFiles((d, name) -> name.endsWith(".gguf")
                && name.toLowerCase(Locale.ROOT).contains("gemma"));
        if (found == null || found.length == 0) { return null; }
        java.util.Arrays.sort(found);
        return found[0];
    }

    @Override
    public boolean isAvailable(Context ctx)
    {
        return KittenSupport.isDeviceSupported(ctx) && modelFile(ctx) != null;
    }

    @Override
    public String describe(Context ctx)
    {
        if (!KittenSupport.isDeviceSupported(ctx)) { return "this phone's CPU is not supported"; }
        File f = modelFile(ctx);
        return f == null ? "no Gemma .gguf in Android/data/<app>/files/llm_models/" : f.getName();
    }

    @Override
    public synchronized LlmClient open(Context ctx) throws IOException
    {
        File f = modelFile(ctx);
        if (f == null || !KittenSupport.isDeviceSupported(ctx)) { throw new IOException(describe(ctx)); }
        if (llm == null || !f.equals(loaded))
        {
            release();
            long t0 = System.currentTimeMillis();
            try
            {
                llm = LlamaSpike.load(f, CONTEXT_TOKENS, THREADS, THREADS);
            }
            catch (RuntimeException e)
            {
                throw new IOException("could not load " + f.getName() + ": " + e.getMessage(), e);
            }
            loaded = f;
            Log.i(TAG, "loaded " + f.getName() + " in " + (System.currentTimeMillis() - t0) + " ms");
        }
        final LlamaSpike engine = llm;
        return (name, system, user, schema, seed, maxTokens) ->
        {
            long t0 = System.currentTimeMillis();
            LlamaSpike.Result r;
            synchronized (LocalGemmaFactory.this)
            {
                final long genStart[] = {0};
                r = engine.generate(new String[]{"system", "user"}, new String[]{system, user}, schema.toString(),
                        false, maxTokens, TEMPERATURE, seed, (promptDone, promptTotal, generated, piece) ->
                        {
                            // Live status for the import / preparing screens (ModelActivity throttles posts).
                            if (generated == 0)
                            {
                                ModelActivity.reading(promptDone, promptTotal);
                            }
                            else
                            {
                                long now = System.currentTimeMillis();
                                if (genStart[0] == 0) { genStart[0] = now; }
                                double secs = Math.max(0.001, (now - genStart[0]) / 1000.0);
                                ModelActivity.writing(generated, generated > 1 ? (generated - 1) / secs : 0);
                            }
                            return true;
                        });
            }
            Log.i(TAG, String.format(Locale.US, "%s: %d prompt tok (%.1f/s), %d gen tok (%.1f/s), stop=%s, %d s",
                    name, r.promptTokens, r.promptTokensPerSec(), r.genTokens, r.genTokensPerSec(), r.stop,
                    (System.currentTimeMillis() - t0) / 1000));
            if ("cancelled".equals(r.stop)) { throw new IOException("cancelled"); }
            // A cut reply (length / context_full) keeps its complete members; the decoders default the rest.
            JsonObject data = JsonSalvage.parseObject(r.content);
            return data;
        };
    }

    @Override
    public void cancel()
    {
        LlamaSpike.cancel();   // not synchronized: generate() holds the lock while it runs
    }

    @Override
    public synchronized boolean isLoaded()
    {
        return llm != null;
    }

    @Override
    public String displayName()
    {
        return "On-device Gemma";
    }

    @Override
    public synchronized void release()
    {
        if (llm != null)
        {
            llm.close();
            llm = null;
            loaded = null;
        }
    }
}
