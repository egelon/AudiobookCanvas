package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.gson.JsonObject;
import com.nimbusbg.audiobookcanvas.R;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;
import com.nimbusbg.audiobookcanvas.data.extraction.ExtractionChain;
import com.nimbusbg.audiobookcanvas.data.extraction.GeminiClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LlmClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.extraction.OpenAiChainClient;
import com.nimbusbg.audiobookcanvas.data.extraction.OpenRouterClient;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.Provider;
import com.nimbusbg.audiobookcanvas.util.Pkce;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * The chain providers (free cloud models OpenRouter / Gemini, and the debug builds' on-device model): runs the multi-pass {@link ExtractionChain} and single
 * structured calls on ONE process-wide background thread (calls of one book are sequential and free tiers
 * rate-limit per minute), checks keys, and exchanges the OpenRouter sign-in code for the user's key.
 * Results come back through listeners on that thread. Never uses the OpenAI client or key.
 *
 * <p><b>How long the on-device model stays loaded</b> (about 5 GB; sound generation waits for it to be
 * gone, see {@link BigModelGate}). It is loaded lazily by the first call that needs it and is always
 * unloaded on this repository's thread, after the call running there has returned:</p>
 * <ul>
 *   <li><b>During an extraction run</b> it is kept, across chunks and across the single calls in
 *       between. A run begins with its first {@link #extractChunk} and ends when its owner says so:
 *       {@link #releaseOnDeviceModel} (finished, halted or abandoned) or {@link #cancelRunning}
 *       (stopped). Both unload it. An owner that never reports the end keeps the model loaded.</li>
 *   <li><b>Outside a run</b>, a single call ({@link #completeJson}: scene translation, language
 *       detection) unloads it as soon as its callback has been delivered.</li>
 * </ul>
 */
public final class CloudLlmRepository
{
    private static final String TAG = "CloudLlmRepository";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r ->
    {
        Thread t = new Thread(r, "cloud-llm");
        t.setDaemon(true);
        return t;
    });
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    /** Bumped by {@link #cancelRunning}; a chain started under an older value stops at its next step. */
    private static volatile int cancelEpoch;
    /**
     * An extraction run is in progress, so the on-device model is kept loaded (see the class comment).
     * Set by every {@link #extractChunk}; cleared by {@link #releaseOnDeviceModel} and
     * {@link #cancelRunning}. A flag, not a count: runs are one at a time, and each chunk sets it again.
     */
    private static volatile boolean extractionRunActive;
    static final String OPENROUTER_KEY_URL = "https://openrouter.ai/api/v1/key";
    static final String GEMINI_MODELS_URL = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1";

    public interface ContentListener
    {
        void onContent(String json);
        void onError(String message);
    }

    public interface VerdictListener
    {
        /** detail: e.g. "HTTP 503" for UNVERIFIED. */
        void onVerdict(ApiKeyPreferences.Verdict verdict, String detail);
    }

    public interface KeyListener
    {
        void onKey(String key);
        void onError(String message);
    }

    private CloudLlmRepository() { }

    /**
     * The selected provider's client, or null when the provider is OpenAI. For the on-device model this
     * LOADS it on first use (seconds, gigabytes): call only on this repository's thread. That load
     * goes through {@link BigModelGate}: it waits here while a sound-generation batch runs, and a Stop
     * ({@link #cancelRunning}) during that wait fails with "cancelled" instead of loading.
     */
    static LlmClient clientFor(Context ctx) throws IOException
    {
        Provider p = LlmProviderPreferences.getProvider(ctx);
        String key = LlmProviderPreferences.getKey(ctx, p);
        switch (p)
        {
            case OPENROUTER: return new OpenRouterClient(key, OpenRouterClient.DEFAULT_MODEL);
            case GEMINI: return new GeminiClient(key, GeminiClient.DEFAULT_MODEL);
            case LOCAL:
                final int epoch = cancelEpoch;
                LocalLlm.Factory f = LocalLlm.get();
                if (f == null) { throw new IOException("no on-device model in this build"); }
                if (!f.isAvailable(ctx)) { throw new IOException("on-device model unavailable: " + f.describe(ctx)); }
                if (f.isLoaded()) { return f.open(ctx); }
                // The load only: never beside a sound-generation batch (it waits for the batch to end).
                try
                {
                    BigModelGate.beforeOtherModelLoad();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("interrupted while waiting to load the on-device model");
                }
                try
                {
                    // Stopped while it waited: do not load gigabytes for a run nobody wants any more.
                    if (epoch != cancelEpoch) { throw new IOException("cancelled"); }
                    ModelActivity.loadingModel(f.displayName());
                    long t0 = android.os.SystemClock.elapsedRealtime();
                    LlmClient c = f.open(ctx);
                    ModelActivity.modelLoaded(f.displayName(), android.os.SystemClock.elapsedRealtime() - t0);
                    return c;
                }
                finally
                {
                    BigModelGate.afterOtherModelLoad();
                }
            default: return null;
        }
    }

    /** Human name of the selected chain provider for status lines ("On-device Gemma", "Nemotron (OpenRouter)"). */
    public static String displayName(Context ctx)
    {
        switch (LlmProviderPreferences.getProvider(ctx))
        {
            case OPENROUTER: return "Nemotron (OpenRouter)";
            case GEMINI: return "Gemini Flash-Lite";
            case LOCAL:
                LocalLlm.Factory f = LocalLlm.get();
                return f != null ? f.displayName() : "On-device model";
            default: return "OpenAI gpt-6.2-sol";
        }
    }

    /**
     * One chunk through the chain; the listener gets the production JSON object as a string. Every step
     * start / end is published to {@link ModelActivity} (and forwarded to {@code progress}).
     *
     * <p>The call itself begins (or continues) an extraction run, which keeps the on-device model until
     * the run's owner reports its end. A caller that can be stopped from another thread must look again
     * AFTER this call and end the run ({@link #cancelRunning}) if it was stopped meanwhile: a Stop that
     * landed just before the call ended a run this call then began again.</p>
     *
     * @param paragraphStarts where the chunk's paragraphs start (offsets in {@code chunkText}), null when
     *                        not known: see {@link ExtractionChain#run}
     */
    public static void extractChunk(Context ctx, String chunkText, int[] paragraphStarts, String languageCode,
                                    List<ExtractionChain.Person> roster, String carryStateJson,
                                    ExtractionChain.Progress progress, ContentListener listener)
    {
        final Context app = ctx.getApplicationContext();
        extractionRunActive = true;   // keep the on-device model until the run's owner reports its end
        EXECUTOR.execute(() ->
        {
            String content = null, error;
            try
            {
                LlmClient client = clientFor(app);
                if (client == null)
                {
                    error = "no cloud provider selected";
                }
                else
                {
                    JsonObject carry = null;
                    if (carryStateJson != null && !carryStateJson.trim().isEmpty())
                    {
                        carry = JsonParser.parseString(carryStateJson).getAsJsonObject();
                    }
                    final String model = displayName(app);
                    final int epoch = cancelEpoch;
                    ExtractionChain.Progress tracked = new ExtractionChain.Progress()
                    {
                        @Override
                        public void onPass(String pass, int done, int total)
                        {
                            if (progress != null) { progress.onPass(pass, done, total); }
                        }

                        @Override
                        public void onPassStart(String pass, int index, int total)
                        {
                            if (epoch != cancelEpoch) { throw new IllegalStateException("cancelled"); }
                            ModelActivity.stepStarted(model, pass, index, total);
                            if (progress != null) { progress.onPassStart(pass, index, total); }
                        }

                        @Override
                        public void onNote(String note)
                        {
                            Log.w(TAG, note);   // e.g. a request that did not fit the on-device model's window
                            if (progress != null) { progress.onNote(note); }
                        }
                    };
                    content = new ExtractionChain(client, SemanticVocabulary.KEYS)
                            .run(chunkText, paragraphStarts, languageCode, roster, carry, tracked).toString();
                    client.passageDone();
                    error = null;
                }
            }
            catch (Throwable e)   // incl. OutOfMemoryError / UnsatisfiedLinkError from loading a local model
            {
                Log.w(TAG, "chain failed", e);
                error = describe(e);
            }
            finish(app, error);
            deliver(listener, content, error);
        });
    }

    /**
     * The OpenAI provider's sound-timing step: its single extraction call's production JSON ({@code content})
     * gets the chain's pass 7 ({@link ExtractionChain#addTiming}) on this repository's thread, with an
     * {@link OpenAiChainClient} on the user's OpenAI key. ALWAYS answers {@code onContent} exactly once: the
     * timed JSON, or {@code content} unchanged when timing failed (no key, an HTTP error, an unreadable
     * reply): the chunk never fails for its sound timing.
     */
    public static void addSoundTiming(Context ctx, String chunkText, String languageCode, String content,
                                      ContentListener listener)
    {
        final Context app = ctx.getApplicationContext();
        EXECUTOR.execute(() ->
        {
            String out = content;
            try
            {
                JsonObject root = JsonParser.parseString(content).getAsJsonObject();
                LlmClient client = new OpenAiChainClient(ApiKeyPreferences.getApiKey(app),
                        GptApiRepository.TEXT_MODEL, app.getString(R.string.openai_completions_endpoint));
                new ExtractionChain(client, SemanticVocabulary.KEYS).addTiming(chunkText, languageCode, root,
                        new ExtractionChain.Progress()
                        {
                            @Override
                            public void onPass(String pass, int done, int total) { }

                            @Override
                            public void onNote(String note)
                            {
                                Log.w(TAG, note);   // e.g. the timing call failed: the chunk stays untimed
                            }
                        });
                out = root.toString();
            }
            catch (Throwable e)
            {
                Log.w(TAG, "sound timing skipped: " + e.getClass().getSimpleName());
            }
            deliver(listener, out, null);
        });
    }

    /**
     * Exactly one callback per request, made OUTSIDE the model call's try: an exception thrown by the
     * listener itself must not come back as a second, error callback (it is logged instead).
     */
    private static void deliver(ContentListener listener, String content, String error)
    {
        try
        {
            if (content != null) { listener.onContent(content); }
            else { listener.onError(error != null ? error : "no result"); }
        }
        catch (RuntimeException e)
        {
            Log.e(TAG, "listener failed", e);
        }
    }

    /**
     * The user stopped processing (a normal end goes through {@link #releaseOnDeviceModel} instead):
     * abort the on-device generation in flight and unload the model (cloud
     * calls just finish and their result is ignored by the stopped caller). Without this a stopped run kept the phone busy for
     * minutes and a new run queued behind it on this repository's single thread.
     */
    public static void cancelRunning()
    {
        extractionRunActive = false;
        cancelEpoch++;   // a chain between two steps stops before the next one
        LocalLlm.Factory f = LocalLlm.get();
        if (f != null)
        {
            f.cancel();
            // Free the model's memory (~5 GB) too. Queued on this repository's thread, so it runs right after
            // the cancelled step returns (release() waits for the engine lock; never block the caller).
            EXECUTOR.execute(() ->
            {
                try
                {
                    f.release();
                }
                catch (Throwable e)
                {
                    Log.w(TAG, "release failed", e);
                }
                ModelActivity.idleUnlessFailed();   // keep a "stopped to save the battery" line visible
            });
        }
    }

    /**
     * The extraction run is over without a Stop (finished, halted on an error, or abandoned by its
     * owner): free the on-device model's memory (about 5 GB), if it is loaded. Queued on this
     * repository's thread, so it runs only after every step already running or queued there has
     * returned, never under one. The model reloads lazily at its next use. Without this the model
     * stayed loaded until the process died, and sound generation, which waits for it
     * ({@link BigModelGate}), never started for a book analysed on-device.
     */
    public static void releaseOnDeviceModel()
    {
        extractionRunActive = false;
        EXECUTOR.execute(CloudLlmRepository::releaseModelUnlessRunActive);
    }

    /**
     * Unloads the on-device model if one is loaded and no extraction run needs it. This repository's
     * thread only (the model is never unloaded from another thread, or under a running step).
     */
    private static void releaseModelUnlessRunActive()
    {
        if (extractionRunActive) { return; }   // a run began meanwhile: its chunks keep the model
        LocalLlm.Factory f = LocalLlm.get();
        if (f == null || !f.isLoaded()) { return; }
        try
        {
            f.release();
        }
        catch (Throwable e)
        {
            Log.w(TAG, "release failed", e);
        }
        ModelActivity.idleUnlessFailed();   // never a stale "model loaded"; a failure line stays
    }

    /** Tests only: returns when everything queued so far on this repository's thread has run. */
    static void drainForTest() throws InterruptedException
    {
        CountDownLatch drained = new CountDownLatch(1);
        EXECUTOR.execute(drained::countDown);
        if (!drained.await(10, TimeUnit.SECONDS))
        {
            throw new IllegalStateException("the repository thread is stuck");
        }
    }

    /** The request is over: idle, or the error for the status line. */
    private static void finish(Context app, String error)
    {
        if (error == null || "cancelled".equals(error)) { ModelActivity.idle(); }
        else { ModelActivity.failed(displayName(app), error); }
    }

    private static String describe(Throwable e)
    {
        String m = e.getMessage();
        return m != null && !m.isEmpty() ? m : e.getClass().getSimpleName();
    }

    /**
     * One structured call (language detection, translation) on the selected cloud provider. Outside an
     * extraction run the on-device model it loaded is unloaded again right after the callback: a scene
     * job translates BEFORE it generates sounds, and the generator waits for that model to be gone.
     */
    public static void completeJson(Context ctx, String name, String system, String user, JsonObject schema,
                                    int maxTokens, ContentListener listener)
    {
        final Context app = ctx.getApplicationContext();
        EXECUTOR.execute(() ->
        {
            String content = null, error = null;
            try
            {
                LlmClient client = clientFor(app);
                if (client == null)
                {
                    error = "no cloud provider selected";
                }
                else
                {
                    ModelActivity.stepStarted(displayName(app), name, 0, 0);
                    JsonObject data = client.call(name, system, user, schema, 1, maxTokens);
                    if (data == null) { data = client.call(name, system, user, schema, 101, maxTokens); }
                    if (data == null) { error = name + ": no JSON from the model"; }
                    else { content = data.toString(); }
                }
            }
            catch (Throwable e)   // incl. OutOfMemoryError / UnsatisfiedLinkError from loading a local model
            {
                Log.w(TAG, name + " failed", e);
                error = describe(e);
            }
            finish(app, error);
            deliver(listener, content, error);
            releaseModelUnlessRunActive();
        });
    }

    /** Pure: HTTP status of a key check -> verdict (Gemini answers a bad key with 400). */
    public static ApiKeyPreferences.Verdict classify(Provider p, int code, String body)
    {
        if (code >= 200 && code < 300) { return ApiKeyPreferences.Verdict.VALID; }
        if (code == 401 || code == 403) { return ApiKeyPreferences.Verdict.INVALID; }
        if (p == Provider.GEMINI && code == 400 && body != null && body.contains("API_KEY_INVALID"))
        {
            return ApiKeyPreferences.Verdict.INVALID;
        }
        return ApiKeyPreferences.Verdict.UNVERIFIED;
    }

    /** Checks a cloud key with a cheap authenticated GET (no quota used). */
    public static void validateKey(Provider p, String key, VerdictListener listener)
    {
        Request.Builder b = new Request.Builder();
        if (p == Provider.OPENROUTER)
        {
            b.url(OPENROUTER_KEY_URL).header("Authorization", "Bearer " + key.trim());
        }
        else
        {
            b.url(GEMINI_MODELS_URL).header("x-goog-api-key", key.trim());
        }
        http().newCall(b.get().build()).enqueue(new Callback()
        {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e)
            {
                listener.onVerdict(ApiKeyPreferences.Verdict.UNVERIFIED, e.getClass().getSimpleName());
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                String body = response.body() != null ? response.body().string() : "";
                int code = response.code();
                response.close();
                listener.onVerdict(classify(p, code, body), "HTTP " + code);
            }
        });
    }

    /** Exchanges the sign-in callback's code (with the stored verifier) for the user's OpenRouter key. */
    public static void exchangeOpenRouterCode(String code, String verifier, KeyListener listener)
    {
        JsonObject body = new JsonObject();
        body.addProperty("code", code);
        body.addProperty("code_verifier", verifier);
        body.addProperty("code_challenge_method", "S256");
        Request req = new Request.Builder().url(Pkce.EXCHANGE_URL)
                .post(RequestBody.create(body.toString(), JSON)).build();
        http().newCall(req).enqueue(new Callback()
        {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e)
            {
                listener.onError(e.getClass().getSimpleName());
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                String text = response.body() != null ? response.body().string() : "";
                int status = response.code();
                response.close();
                if (status < 200 || status >= 300)
                {
                    listener.onError("HTTP " + status);
                    return;
                }
                try
                {
                    String key = JsonParser.parseString(text).getAsJsonObject().get("key").getAsString();
                    listener.onKey(key);
                }
                catch (RuntimeException e)
                {
                    listener.onError("no key in the reply");
                }
            }
        });
    }

    private static OkHttpClient http()
    {
        return OpenRouterClient.http();
    }
}
