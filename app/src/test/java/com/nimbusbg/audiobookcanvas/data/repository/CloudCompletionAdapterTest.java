package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.Gson;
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
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
    public void tearDown()
    {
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
}
