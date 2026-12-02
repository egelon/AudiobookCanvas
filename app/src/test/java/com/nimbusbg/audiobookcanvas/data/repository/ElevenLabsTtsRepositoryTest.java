package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.KeyVerdictListener;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/** ElevenLabs TTS against a local server: request shape, clip write, failure mapping, key check. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ElevenLabsTtsRepositoryTest {

    private static final String GEORGE = "el:JBFqnCBsd6RMkjVDRZzb";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private MockWebServer server;
    private Context ctx;

    @Before
    public void setUp() throws Exception {
        ctx = ApplicationProvider.getApplicationContext();
        server = new MockWebServer();
        server.start();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private ElevenLabsTtsRepository repo(String key) {
        return new ElevenLabsTtsRepository(ctx, new OkHttpClient(), server.url("/").toString(), () -> key);
    }

    private static final class Result {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<File> done = new AtomicReference<>();
        final AtomicReference<PremiumFailure> failed = new AtomicReference<>();

        CloudTtsListener listener() {
            return new CloudTtsListener() {
                @Override
                public void onDone(File clip) {
                    done.set(clip);
                    latch.countDown();
                }

                @Override
                public void onFailed(PremiumFailure f) {
                    failed.set(f);
                    latch.countDown();
                }
            };
        }

        void await() throws Exception {
            assertTrue("no callback", latch.await(10, TimeUnit.SECONDS));
        }
    }

    private static final class Verdict {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<ApiKeyPreferences.Verdict> verdict = new AtomicReference<>();
        final AtomicReference<String> detail = new AtomicReference<>();

        KeyVerdictListener listener() {
            return (v, d) -> {
                verdict.set(v);
                detail.set(d);
                latch.countDown();
            };
        }

        void await() throws Exception {
            assertTrue("no verdict", latch.await(10, TimeUnit.SECONDS));
        }
    }

    @Test
    public void synthesize_pathQueryHeaderBody() throws Exception {
        server.enqueue(new MockResponse().setBody("ID3abc"));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("[sad] Go.", GEORGE, "en_US", out, r.listener());
        r.await();

        assertNull(r.failed.get());
        assertEquals(out, r.done.get());
        assertEquals("ID3abc", new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8));
        assertFalse(new File(tmp.getRoot(), "clip.mp3.tmp").exists());

        RecordedRequest req = server.takeRequest();
        assertEquals("POST", req.getMethod());
        assertEquals("/v1/text-to-speech/JBFqnCBsd6RMkjVDRZzb?output_format=mp3_44100_128", req.getPath());
        assertEquals("k", req.getHeader("xi-api-key"));
        assertNull(req.getHeader("Authorization"));
        JsonObject body = JsonParser.parseString(req.getBody().readUtf8()).getAsJsonObject();
        assertEquals("eleven_v4", body.get("model_id").getAsString());
        assertEquals("en", body.get("language_code").getAsString());
        assertEquals("[sad] Go.", body.get("text").getAsString());
    }

    @Test
    public void synthesize_401QuotaExceeded_reportsOutOfCredits_writesNothing() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(401)
                .setBody("{\"detail\":{\"status\":\"quota_exceeded\",\"message\":\"no credits\"}}"));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", GEORGE, "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.OUT_OF_CREDITS, r.failed.get().kind);
        assertEquals(PremiumKeys.Provider.ELEVENLABS, r.failed.get().provider);
        assertFalse(out.exists());
        assertFalse(new File(tmp.getRoot(), "clip.mp3.tmp").exists());
    }

    @Test
    public void synthesize_500_reportsRetryable() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("oops"));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", GEORGE, "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.RETRYABLE, r.failed.get().kind);
        assertEquals(500, r.failed.get().httpCode);
        assertFalse(out.exists());
    }

    @Test
    public void synthesize_noKey_reportsKeyMissing_sendsNothing() throws Exception {
        Result r = new Result();
        repo("  ").synthesize("Hi.", GEORGE, "en_US", new File(tmp.getRoot(), "c.mp3"), r.listener());
        r.await();
        assertEquals(PremiumFailure.Kind.KEY_MISSING, r.failed.get().kind);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void synthesize_voiceOutsideTheCatalog_isRefused_sendsNothing() throws Exception {
        Result r = new Result();
        repo("k").synthesize("Hi.", "el:../../user", "en_US", new File(tmp.getRoot(), "c.mp3"), r.listener());
        r.await();
        assertEquals(PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void validate_2xx_reportsCreditsLeft() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"character_count\":1000,\"character_limit\":10000}"));
        Verdict v = new Verdict();

        repo("unused").validateKey(" k \n", v.listener());
        v.await();

        RecordedRequest req = server.takeRequest();
        assertEquals("GET", req.getMethod());
        assertEquals("/v1/user/subscription", req.getPath());
        assertEquals("k", req.getHeader("xi-api-key"));
        assertEquals(ApiKeyPreferences.Verdict.VALID, v.verdict.get());
        assertNotNull(v.detail.get());
        assertTrue(v.detail.get(), v.detail.get().contains("9,000"));
    }

    @Test
    public void validate_2xxWithoutCounts_isValidWithoutDetail() throws Exception {
        server.enqueue(new MockResponse().setBody("{}"));
        Verdict v = new Verdict();
        repo("k").validateKey("k", v.listener());
        v.await();
        assertEquals(ApiKeyPreferences.Verdict.VALID, v.verdict.get());
        assertNull(v.detail.get());
    }

    @Test
    public void validate_401MissingPermissions_isValid() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(401)
                .setBody("{\"detail\":{\"status\":\"missing_permissions\",\"message\":\"x\"}}"));
        Verdict v = new Verdict();
        repo("k").validateKey("k", v.listener());
        v.await();
        assertEquals(ApiKeyPreferences.Verdict.VALID, v.verdict.get());
        assertEquals(ctx.getString(com.nimbusbg.audiobookcanvas.R.string.premium_key_no_account_read),
                v.detail.get());
    }

    @Test
    public void validate_401InvalidKey_isInvalid() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(401)
                .setBody("{\"detail\":{\"status\":\"invalid_api_key\",\"message\":\"x\"}}"));
        Verdict v = new Verdict();
        repo("k").validateKey("k", v.listener());
        v.await();
        assertEquals(ApiKeyPreferences.Verdict.INVALID, v.verdict.get());
    }

    @Test
    public void validate_5xx_isUnverified() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(502));
        Verdict v = new Verdict();
        repo("k").validateKey("k", v.listener());
        v.await();
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, v.verdict.get());
        assertEquals("502", v.detail.get());
    }

    @Test
    public void clipKey_isTheModel() {
        assertEquals("eleven_v4", ElevenLabsTtsRepository.CLIP_KEY);
        assertEquals(ElevenLabsTtsRepository.MODEL, ElevenLabsTtsRepository.CLIP_KEY);
    }
}
