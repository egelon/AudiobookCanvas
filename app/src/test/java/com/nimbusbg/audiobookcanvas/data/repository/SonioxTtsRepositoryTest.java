package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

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

/** Soniox TTS against a local server: request shape, clip write, failure mapping, key check. */
public class SonioxTtsRepositoryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private MockWebServer server;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private SonioxTtsRepository repo(String key) {
        return new SonioxTtsRepository(new OkHttpClient(),
                server.url("/tts").toString(), server.url("/v1/tts-models").toString(), () -> key);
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

    @Test
    public void synthesize_postsModelLanguageVoiceAndWritesClip() throws Exception {
        server.enqueue(new MockResponse().setBody("ID3abc"));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hello there.", "snx:Maya", "bg_BG", out, r.listener());
        r.await();

        assertNull(r.failed.get());
        assertEquals(out, r.done.get());
        assertEquals("ID3abc", new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8));
        assertFalse(new File(tmp.getRoot(), "clip.mp3.tmp").exists());

        RecordedRequest req = server.takeRequest();
        assertEquals("POST", req.getMethod());
        assertEquals("/tts", req.getPath());
        assertEquals("Bearer k", req.getHeader("Authorization"));
        JsonObject body = JsonParser.parseString(req.getBody().readUtf8()).getAsJsonObject();
        assertEquals("tts-rt-v2", body.get("model").getAsString());
        assertEquals("bg", body.get("language").getAsString());
        assertEquals("Maya", body.get("voice").getAsString());
        assertEquals("mp3", body.get("audio_format").getAsString());
        assertEquals("Hello there.", body.get("text").getAsString());
    }

    @Test
    public void synthesize_overwritesAnExistingClip() throws Exception {
        File out = new File(tmp.getRoot(), "clip.mp3");
        Files.write(out.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        server.enqueue(new MockResponse().setBody("ID3new"));
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals("ID3new", new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void synthesize_401_reportsKeyRejected_writesNothing() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(401).setBody("{\"error\":\"bad key\"}"));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertNull(r.done.get());
        assertEquals(PremiumFailure.Kind.KEY_REJECTED, r.failed.get().kind);
        assertEquals(PremiumKeys.Provider.SONIOX, r.failed.get().provider);
        assertFalse(out.exists());
        assertFalse(new File(tmp.getRoot(), "clip.mp3.tmp").exists());
    }

    @Test
    public void synthesize_500_reportsRetryable_withRetryAfter() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "5").setBody("down"));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.RETRYABLE, r.failed.get().kind);
        assertEquals(5, r.failed.get().retryAfterSeconds);
        assertFalse(out.exists());
    }

    @Test
    public void synthesize_emptyBody_isOneOff_writesNothing() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertFalse(out.exists());
        assertFalse(new File(tmp.getRoot(), "clip.mp3.tmp").exists());
    }

    @Test
    public void synthesize_connectionDropped_isRetryable_noTmpLeft() throws Exception {
        server.shutdown();
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.RETRYABLE, r.failed.get().kind);
        assertEquals(0, r.failed.get().httpCode);
        assertFalse(out.exists());
        assertFalse(new File(tmp.getRoot(), "clip.mp3.tmp").exists());
    }

    @Test
    public void synthesize_noKey_reportsKeyMissing_sendsNothing() throws Exception {
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.KEY_MISSING, r.failed.get().kind);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void synthesize_voiceOutsideTheCatalog_isRefused_sendsNothing() throws Exception {
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "../Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void synthesize_sendsTrimmedKey() throws Exception {
        server.enqueue(new MockResponse().setBody("ID3abc"));
        Result r = new Result();

        repo(" k \n").synthesize("Hi.", "snx:Maya", "en_US", new File(tmp.getRoot(), "c.mp3"), r.listener());
        r.await();

        assertEquals("Bearer k", server.takeRequest().getHeader("Authorization"));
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
    public void validate_sendsTrimmedKey() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"models\":[]}"));
        Verdict v = new Verdict();

        repo("unused").validateKey(" k \n", v.listener());
        v.await();

        RecordedRequest req = server.takeRequest();
        assertEquals("GET", req.getMethod());
        assertEquals("/v1/tts-models", req.getPath());
        assertEquals("Bearer k", req.getHeader("Authorization"));
        assertEquals(ApiKeyPreferences.Verdict.VALID, v.verdict.get());
    }

    @Test
    public void validate_401And403_areInvalid() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(401));
        server.enqueue(new MockResponse().setResponseCode(403));
        Verdict a = new Verdict();
        repo("k").validateKey("k", a.listener());
        a.await();
        Verdict b = new Verdict();
        repo("k").validateKey("k", b.listener());
        b.await();
        assertEquals(ApiKeyPreferences.Verdict.INVALID, a.verdict.get());
        assertEquals(ApiKeyPreferences.Verdict.INVALID, b.verdict.get());
    }

    @Test
    public void validate_500_isUnverifiedWithTheCode() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500));
        Verdict v = new Verdict();
        repo("k").validateKey("k", v.listener());
        v.await();
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, v.verdict.get());
        assertEquals("500", v.detail.get());
    }

    @Test
    public void validate_networkError_isUnverified() throws Exception {
        server.shutdown();
        Verdict v = new Verdict();
        repo("k").validateKey("k", v.listener());
        v.await();
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, v.verdict.get());
        assertNotNull(v.verdict.get());
    }

    @Test
    public void clipKey_isTheModel() {
        assertEquals("tts-rt-v2", SonioxTtsRepository.CLIP_KEY);
        assertEquals(SonioxTtsRepository.MODEL, SonioxTtsRepository.CLIP_KEY);
    }
}
