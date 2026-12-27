package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.extraction.LlmClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Response;

/**
 * With a chain provider selected, GptApiRepository's OpenAI-shaped calls (language detection at import)
 * go to that provider and come back as a synthetic chat-completions response. Regression: the import
 * screen read {@code call.request().body()} and a body-less placeholder request made it hang silently.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class CloudCompletionAdapterTest
{
    @After
    public void tearDown() throws Exception
    {
        BigModelGate.resetForTest();
        CloudLlmRepository.releaseOnDeviceModel();   // ends an extraction run a test left open
        CloudLlmRepository.drainForTest();
        LocalLlm.register(null);
    }

    private static void useFakeLocalModel(Context ctx, LlmClient client)
    {
        LocalLlm.register(new LocalLlm.Factory()
        {
            @Override public boolean isAvailable(Context c) { return true; }
            @Override public String describe(Context c) { return "fake"; }
            @Override public LlmClient open(Context c) { return client; }
            @Override public void release() { }
        });
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putString(LlmProviderPreferences.KEY_PROVIDER, LlmProviderPreferences.VALUE_LOCAL).commit();
    }

    @Test
    public void languageDetectionComesBackAsAChatCompletionWithARequestBody() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        useFakeLocalModel(app, (name, system, user, schema, seed, maxTokens) ->
                JsonParser.parseString("{\"language\":\"en_US\"}").getAsJsonObject());
        CountDownLatch done = new CountDownLatch(1);
        final String[] content = new String[1];
        final boolean[] bodyPresent = new boolean[1];
        final String[] error = new String[1];
        new GptApiRepository(app).getTextLanguage("It was a dark and stormy night.", "t", new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                bodyPresent[0] = call.request().body() != null;   // what TextChunkingViewModel used to log
                GptChatResponse r = new Gson().fromJson(response.body().string(), GptChatResponse.class);
                content[0] = r.getChoices().get(0).getMessage().getContent();
                done.countDown();
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                error[0] = e.getMessage();
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(error[0]);
        assertTrue(bodyPresent[0]);
        assertEquals("en_US", JsonParser.parseString(content[0]).getAsJsonObject().get("language").getAsString());
    }

    @Test
    public void aModelThatCannotLoadIsReportedOnceAsAnError() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        useFakeLocalModel(app, (name, system, user, schema, seed, maxTokens) ->
        {
            throw new OutOfMemoryError("no room for the model");
        });
        CountDownLatch done = new CountDownLatch(1);
        final int[] calls = new int[1];
        final String[] error = new String[1];
        new GptApiRepository(app).getTextLanguage("Text.", "t", new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response)
            {
                calls[0]++;
                done.countDown();
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                calls[0]++;
                error[0] = e.getMessage();
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        Thread.sleep(200);
        assertEquals(1, calls[0]);
        assertNotNull(error[0]);
        assertTrue(error[0].contains("no room"));
    }

    // ---- the big-model lease around the on-device model's load (BigModelGate) ----

    /** A model that is not loaded yet: counts its loads and says when the repository asked about it. */
    private static final class CountingModel implements LocalLlm.Factory
    {
        final AtomicInteger opens = new AtomicInteger();
        final CountDownLatch asked = new CountDownLatch(1);
        final CountDownLatch opened = new CountDownLatch(1);

        @Override public boolean isAvailable(Context c) { return true; }
        @Override public String describe(Context c) { return "fake"; }
        @Override public void release() { }

        @Override
        public boolean isLoaded()
        {
            asked.countDown();
            return false;
        }

        @Override
        public LlmClient open(Context c)
        {
            opens.incrementAndGet();
            opened.countDown();
            return (name, system, user, schema, seed, maxTokens) ->
                    JsonParser.parseString("{\"ok\":true}").getAsJsonObject();
        }
    }

    /** One structured call on the registered model; the latch opens at its single callback. */
    private static CountDownLatch complete(Context app, String[] content, String[] error)
    {
        CountDownLatch done = new CountDownLatch(1);
        CloudLlmRepository.completeJson(app, "probe", "system", "user", new JsonObject(), 16,
                new CloudLlmRepository.ContentListener()
                {
                    @Override
                    public void onContent(String json)
                    {
                        content[0] = json;
                        done.countDown();
                    }

                    @Override
                    public void onError(String message)
                    {
                        error[0] = message;
                        done.countDown();
                    }
                });
        return done;
    }

    private static CountingModel useCountingModel(Context ctx)
    {
        CountingModel model = new CountingModel();
        LocalLlm.register(model);
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putString(LlmProviderPreferences.KEY_PROVIDER, LlmProviderPreferences.VALUE_LOCAL).commit();
        return model;
    }

    private static final BigModelGate.Probe NOTHING_LOADED = new BigModelGate.Probe()
    {
        @Override public boolean analysisModelLoaded() { return false; }
        @Override public boolean kittenLoaded() { return false; }
        @Override public void releaseKittenBlocking() { }
    };

    @Test
    public void theOnDeviceModelIsNotLoadedWhileSoundsAreGenerated() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        CountingModel model = useCountingModel(app);
        BigModelGate.acquireGenerator(NOTHING_LOADED, null);
        String[] content = new String[1];
        String[] error = new String[1];

        CountDownLatch done = complete(app, content, error);
        assertTrue(model.asked.await(10, TimeUnit.SECONDS));
        assertFalse("loaded beside the sound generator", model.opened.await(300, TimeUnit.MILLISECONDS));

        BigModelGate.releaseGenerator();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(error[0]);
        assertNotNull(content[0]);
        assertEquals(1, model.opens.get());
    }

    @Test
    public void aStopWhileWaitingForTheSoundGeneratorLoadsNothing() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        CountingModel model = useCountingModel(app);
        BigModelGate.acquireGenerator(NOTHING_LOADED, null);
        String[] content = new String[1];
        String[] error = new String[1];

        CountDownLatch done = complete(app, content, error);
        assertTrue(model.asked.await(10, TimeUnit.SECONDS));   // past the point where a Stop is noticed
        CloudLlmRepository.cancelRunning();
        BigModelGate.releaseGenerator();

        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals("cancelled", error[0]);
        assertNull(content[0]);
        assertEquals(0, model.opens.get());

        // The gate is balanced: the next call loads normally.
        assertTrue(complete(app, content, error).await(10, TimeUnit.SECONDS));
        assertNotNull(content[0]);
        assertEquals(1, model.opens.get());
    }

    // ---- the on-device model is released when extraction ends normally ----

    /** Loaded by {@code open}, unloaded by {@code release}; remembers where and how often. */
    private static final class TrackedModel implements LocalLlm.Factory
    {
        final CountDownLatch inCall = new CountDownLatch(1);
        final CountDownLatch mayAnswer = new CountDownLatch(1);
        final CountDownLatch released = new CountDownLatch(1);
        final AtomicInteger releases = new AtomicInteger();
        volatile boolean loaded;
        volatile String releaseThread;

        @Override public boolean isAvailable(Context c) { return true; }
        @Override public String describe(Context c) { return "fake"; }
        @Override public boolean isLoaded() { return loaded; }

        @Override
        public LlmClient open(Context c)
        {
            loaded = true;
            return (name, system, user, schema, seed, maxTokens) ->
            {
                inCall.countDown();
                try
                {
                    mayAnswer.await();
                }
                catch (InterruptedException e)
                {
                    throw new IOException(e);
                }
                return JsonParser.parseString("{\"ok\":true}").getAsJsonObject();
            };
        }

        @Override
        public void release()
        {
            releases.incrementAndGet();
            releaseThread = Thread.currentThread().getName();
            loaded = false;
            released.countDown();
        }
    }

    private static TrackedModel useTrackedModel(Context ctx, boolean answersAtOnce)
    {
        TrackedModel model = new TrackedModel();
        if (answersAtOnce) { model.mayAnswer.countDown(); }
        LocalLlm.register(model);
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putString(LlmProviderPreferences.KEY_PROVIDER, LlmProviderPreferences.VALUE_LOCAL).commit();
        return model;
    }

    /**
     * One chunk of an extraction run on the registered model; the latch opens at its single callback.
     * The fake's replies are no real extraction, so the chunk may well fail: what matters here is
     * that a run is in progress and the model was loaded for it.
     */
    private static CountDownLatch extractAChunk(Context app)
    {
        CountDownLatch done = new CountDownLatch(1);
        CloudLlmRepository.extractChunk(app, "\"Hello,\" she said.\nHe nodded.", null, "en_US", new ArrayList<>(), null,
                null, new CloudLlmRepository.ContentListener()
                {
                    @Override
                    public void onContent(String json)
                    {
                        done.countDown();
                    }

                    @Override
                    public void onError(String message)
                    {
                        done.countDown();
                    }
                });
        return done;
    }

    @Test
    public void theOnDeviceModelIsReleasedAfterTheRunningStepNotDuringIt() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        TrackedModel model = useTrackedModel(app, false);

        CountDownLatch done = extractAChunk(app);
        assertTrue(model.inCall.await(10, TimeUnit.SECONDS));      // the model is answering a step
        CloudLlmRepository.releaseOnDeviceModel();
        assertFalse("unloaded under a running step", model.released.await(300, TimeUnit.MILLISECONDS));
        assertTrue(model.loaded);

        model.mayAnswer.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertTrue(model.released.await(10, TimeUnit.SECONDS));
        assertEquals("cloud-llm", model.releaseThread);
        assertFalse(model.loaded);

        // Nothing is loaded any more: asking again does nothing.
        CloudLlmRepository.releaseOnDeviceModel();
        CloudLlmRepository.drainForTest();
        assertEquals(1, model.releases.get());
    }

    /** The status line must not keep saying the model is loaded; a failure message stays. */
    @Test
    public void releasingTheOnDeviceModelPutsTheStatusBackToIdleButKeepsAFailure() throws Exception
    {
        TrackedModel model = new TrackedModel();
        LocalLlm.register(model);
        model.loaded = true;
        ModelActivity.modelLoaded("fake", 5);

        CloudLlmRepository.releaseOnDeviceModel();
        assertTrue(model.released.await(10, TimeUnit.SECONDS));
        assertEquals(ModelActivity.Phase.IDLE, statusAfterTheQueueDrained().phase);

        model.loaded = true;
        ModelActivity.failed("fake", "Stopped to save the battery");
        CloudLlmRepository.releaseOnDeviceModel();
        ModelActivity.State state = statusAfterTheQueueDrained();
        assertEquals(2, model.releases.get());
        assertEquals(ModelActivity.Phase.FAILED, state.phase);
    }

    /** Waits for everything queued on the repository's thread, then reads the status line. */
    private static ModelActivity.State statusAfterTheQueueDrained() throws Exception
    {
        CloudLlmRepository.drainForTest();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        return ModelActivity.get().getValue();
    }

    // ---- who frees the on-device model: single calls, and every end of an extraction run ----

    /** Scene translation / language detection with no extraction running: nothing else would free it. */
    @Test
    public void aSingleCallOutsideAnExtractionRunReleasesTheModelAfterItsCallback() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        TrackedModel model = useTrackedModel(app, true);
        final int[] releasesAtCallback = {-1};
        final boolean[] loadedAtCallback = new boolean[1];

        CloudLlmRepository.completeJson(app, "translate", "system", "user", new JsonObject(), 16,
                new CloudLlmRepository.ContentListener()
                {
                    @Override
                    public void onContent(String json)
                    {
                        releasesAtCallback[0] = model.releases.get();
                        loadedAtCallback[0] = model.loaded;
                    }

                    @Override
                    public void onError(String message)
                    {
                        throw new AssertionError(message);
                    }
                });

        assertTrue("the model stayed loaded after the call", model.released.await(10, TimeUnit.SECONDS));
        assertEquals("released before the callback was delivered", 0, releasesAtCallback[0]);
        assertTrue(loadedAtCallback[0]);
        assertEquals("cloud-llm", model.releaseThread);
        assertFalse(model.loaded);
        CloudLlmRepository.drainForTest();
        assertEquals(1, model.releases.get());
    }

    /** The chain keeps the model across a book's chunks: a translation in between must not unload it. */
    @Test
    public void aSingleCallDuringAnExtractionRunKeepsTheModel() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        TrackedModel model = useTrackedModel(app, true);
        String[] content = new String[1];
        String[] error = new String[1];

        assertTrue(extractAChunk(app).await(10, TimeUnit.SECONDS));     // the run is in progress
        assertTrue(complete(app, content, error).await(10, TimeUnit.SECONDS));
        CloudLlmRepository.drainForTest();

        assertNotNull(content[0]);
        assertEquals("unloaded between two chunks of a run", 0, model.releases.get());
        assertTrue(model.loaded);
    }

    /**
     * A run that halts (retries exhausted) ends like a finished one: the view model reports it with
     * {@code releaseOnDeviceModel}. The model is freed, and the run is over, so a later single call
     * frees the model it loads as well.
     */
    @Test
    public void aHaltedRunReleasesTheModelAndIsOver() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        TrackedModel model = useTrackedModel(app, true);
        String[] content = new String[1];
        String[] error = new String[1];

        assertTrue(extractAChunk(app).await(10, TimeUnit.SECONDS));
        CloudLlmRepository.releaseOnDeviceModel();      // what the halt path calls
        CloudLlmRepository.drainForTest();
        assertEquals(1, model.releases.get());
        assertFalse(model.loaded);

        assertTrue(complete(app, content, error).await(10, TimeUnit.SECONDS));
        CloudLlmRepository.drainForTest();
        assertEquals("the run was still counted as in progress", 2, model.releases.get());
        assertFalse(model.loaded);
    }

    @Test
    public void aStoppedRunIsOverToo() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        TrackedModel model = useTrackedModel(app, true);
        String[] content = new String[1];
        String[] error = new String[1];

        assertTrue(extractAChunk(app).await(10, TimeUnit.SECONDS));
        CloudLlmRepository.cancelRunning();
        CloudLlmRepository.drainForTest();
        assertEquals(1, model.releases.get());

        assertTrue(complete(app, content, error).await(10, TimeUnit.SECONDS));
        CloudLlmRepository.drainForTest();
        assertEquals("the run was still counted as in progress", 2, model.releases.get());
        assertFalse(model.loaded);
    }

    /**
     * Stop raced a chunk: the view model's roster callback had passed its {@code stopped} check when
     * Stop (or a teardown) ended the run, and asked for its chunk a moment later. That call begins a
     * run again, so the model it loads is kept, by a run nobody will ever report the end of, and
     * sound generation waits for it for good. The caller's guard is a second {@code cancelRunning}
     * right after the call ({@code ProcessTextFileViewModel.processChunk}): it ends that run and
     * frees the model.
     */
    @Test
    public void aChunkAskedForJustAfterStopKeepsTheModelUntilItsCallerCancelsAgain() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        TrackedModel model = useTrackedModel(app, true);
        String[] content = new String[1];
        String[] error = new String[1];

        assertTrue(extractAChunk(app).await(10, TimeUnit.SECONDS));
        CloudLlmRepository.cancelRunning();                              // Stop
        CloudLlmRepository.drainForTest();
        assertEquals(1, model.releases.get());
        assertFalse(model.loaded);

        assertTrue(extractAChunk(app).await(10, TimeUnit.SECONDS));      // the chunk that slipped past
        CloudLlmRepository.drainForTest();
        assertTrue("without the guard the model stays, with nobody left to free it", model.loaded);
        assertEquals(1, model.releases.get());

        CloudLlmRepository.cancelRunning();                              // the guard after the call
        CloudLlmRepository.drainForTest();
        assertFalse("the model outlived a stopped run", model.loaded);
        assertEquals(2, model.releases.get());

        // And the run is over: a single call frees what it loads.
        assertTrue(complete(app, content, error).await(10, TimeUnit.SECONDS));
        CloudLlmRepository.drainForTest();
        assertEquals("the run was still counted as in progress", 3, model.releases.get());
        assertFalse(model.loaded);
    }
}
