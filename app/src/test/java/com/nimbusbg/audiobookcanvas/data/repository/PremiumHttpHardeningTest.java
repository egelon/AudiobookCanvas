package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.KeyVerdictListener;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;

/**
 * The premium HTTP path's hardening: a temp file of its own per request, no retry of a paid answer
 * that failed locally, a key a header cannot carry never reaching OkHttp's message, and no redirect
 * followed (xi-api-key would go with it).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PremiumHttpHardeningTest {

    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String BAD_KEY = "k\u00e9y";
    private static final String GEORGE = "el:JBFqnCBsd6RMkjVDRZzb";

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

    private SonioxTtsRepository soniox(OkHttpClient http, String key) {
        return new SonioxTtsRepository(http, server.url("/tts").toString(),
                server.url("/v1/tts-models").toString(), () -> key);
    }

    private ElevenLabsTtsRepository eleven(OkHttpClient http, String key) {
        return new ElevenLabsTtsRepository(ctx, http, server.url("/").toString(), () -> key);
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

        KeyVerdictListener listener() {
            return (v, detail) -> {
                verdict.set(v);
                latch.countDown();
            };
        }

        void await() throws Exception {
            assertTrue("no verdict", latch.await(10, TimeUnit.SECONDS));
        }
    }

    private void assertNoTmpFiles() {
        String[] left = tmp.getRoot().list((dir, name) -> name.endsWith(".tmp"));
        assertNotNull(left);
        assertEquals("left over: " + Arrays.toString(left), 0, left.length);
    }

    // ---- 1: a temp file of its own per request -------------------------------------------------

    @Test
    public void twoConcurrentSavesToOneClip_leaveOneBodyWhole_andNoTmp() throws Exception {
        byte[] a = new byte[1_500_000];
        byte[] b = new byte[1_500_000];
        new Random(1).nextBytes(a);
        new Random(2).nextBytes(b);
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(a)));
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(b)));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Request request = new Request.Builder().url(server.url("/x")).build();
        OkHttpClient http = PremiumHttp.client();

        CountDownLatch go = new CountDownLatch(1);
        Thread[] t = new Thread[2];
        for (int i = 0; i < 2; i++) {
            t[i] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                PremiumHttp.downloadSync(http, PremiumKeys.Provider.SONIOX, request, out);
            });
            t[i].start();
        }
        go.countDown();
        for (Thread th : t) {
            th.join(30_000);
        }

        byte[] got = Files.readAllBytes(out.toPath());
        assertTrue("out must be exactly one of the two bodies",
                Arrays.equals(a, got) || Arrays.equals(b, got));
        assertNoTmpFiles();
    }

    // ---- 2: a failure after the 2xx is never retried -------------------------------------------

    @Test
    public void bodyCutMidStream_isOneOff_noOut_noTmp() throws Exception {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(new byte[200_000]))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY));
        File out = new File(tmp.getRoot(), "clip.mp3");

        PremiumFailure f = PremiumHttp.downloadSync(PremiumHttp.client(), PremiumKeys.Provider.ELEVENLABS,
                new Request.Builder().url(server.url("/x")).build(), out);

        assertNotNull(f);
        assertEquals(PremiumFailure.Kind.ONE_OFF, f.kind);
        assertFalse(out.exists());
        assertNoTmpFiles();
    }

    @Test
    public void bodyCutMidStream_viaTheAsyncPath_isOneOff() throws Exception {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(new byte[200_000]))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        soniox(PremiumHttp.client(), "k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertFalse(out.exists());
        assertNoTmpFiles();
    }

    @Test
    public void failedRename_isOneOff_noTmp() throws Exception {
        server.enqueue(new MockResponse().setBody("ID3abc"));
        // out is a non-empty directory: the rename over it fails after a good 2xx.
        File out = tmp.newFolder("clip.mp3");
        assertTrue(new File(out, "keep").createNewFile());

        PremiumFailure f = PremiumHttp.downloadSync(PremiumHttp.client(), PremiumKeys.Provider.SONIOX,
                new Request.Builder().url(server.url("/x")).build(), out);

        assertNotNull(f);
        assertEquals(PremiumFailure.Kind.ONE_OFF, f.kind);
        assertNoTmpFiles();
    }

    // ---- 3: a key a header cannot carry --------------------------------------------------------

    @Test
    public void sonioxSynthesize_keyOutsideAscii_isKeyRejected_nothingSent() throws Exception {
        Result r = new Result();

        soniox(PremiumHttp.client(), BAD_KEY).synthesize("Hi.", "snx:Maya", "en_US",
                new File(tmp.getRoot(), "c.mp3"), r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.KEY_REJECTED, r.failed.get().kind);
        assertEquals(PremiumKeys.Provider.SONIOX, r.failed.get().provider);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void elevenSynthesize_keyOutsideAscii_isKeyRejected_nothingSent() throws Exception {
        Result r = new Result();

        eleven(PremiumHttp.client(), BAD_KEY).synthesize("Hi.", GEORGE, "en_US",
                new File(tmp.getRoot(), "c.mp3"), r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.KEY_REJECTED, r.failed.get().kind);
        assertEquals(PremiumKeys.Provider.ELEVENLABS, r.failed.get().provider);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void validate_keyOutsideAscii_isInvalid_nothingSent() throws Exception {
        Verdict s = new Verdict();
        Verdict e = new Verdict();

        soniox(PremiumHttp.client(), "unused").validateKey(BAD_KEY, s.listener());
        eleven(PremiumHttp.client(), "unused").validateKey(BAD_KEY, e.listener());
        s.await();
        e.await();

        assertEquals(ApiKeyPreferences.Verdict.INVALID, s.verdict.get());
        assertEquals(ApiKeyPreferences.Verdict.INVALID, e.verdict.get());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void withKeyHeader_swallowsTheMessage_returnsNull() {
        Request.Builder b = new Request.Builder().url(server.url("/x"));
        assertNull(PremiumHttp.withKeyHeader(b, "xi-api-key", BAD_KEY));
        assertNotNull(PremiumHttp.withKeyHeader(new Request.Builder().url(server.url("/x")), "xi-api-key", "k"));
    }

    // ---- 4: no redirect is followed ------------------------------------------------------------

    @Test
    public void premiumClient_doesNotFollowRedirects() {
        assertFalse(PremiumHttp.client().followRedirects());
        assertFalse(PremiumHttp.client().followSslRedirects());
    }

    @Test
    public void redirect_isOneOff_andExactlyOneRequest() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere").toString()));
        server.enqueue(new MockResponse().setBody("ID3abc"));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        eleven(PremiumHttp.client(), "k").synthesize("Hi.", GEORGE, "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertEquals(302, r.failed.get().httpCode);
        assertEquals(1, server.getRequestCount());
        assertFalse(out.exists());
        assertNoTmpFiles();
    }
}
