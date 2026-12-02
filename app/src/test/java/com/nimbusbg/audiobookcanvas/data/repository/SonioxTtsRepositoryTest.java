package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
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

    // ---- PCM helpers ---------------------------------------------------------------------------

    /** {@code samples} 16-bit little-endian samples, distinct per {@code seed}, within ±10000. */
    private static byte[] pcm(int samples, int seed) {
        byte[] b = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short s = (short) (((i * 37 + seed * 101) % 20001) - 10000);
            b[2 * i] = (byte) s;
            b[2 * i + 1] = (byte) (s >> 8);
        }
        return b;
    }

    private static MockResponse pcmAnswer(byte[] pcm) {
        return new MockResponse().setBody(new okio.Buffer().write(pcm));
    }

    private static short[] samplesOf(byte[] pcm) {
        short[] s = new short[pcm.length / 2];
        for (int i = 0; i < s.length; i++) {
            s[i] = (short) ((pcm[2 * i] & 0xff) | (pcm[2 * i + 1] << 8));
        }
        return s;
    }

    /** The samples of a 16-bit mono 24 kHz WAV, after checking its header says exactly that. */
    private static short[] wavSamples(File wav) throws Exception {
        byte[] b = Files.readAllBytes(wav.toPath());
        ByteBuffer h = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("RIFF", new String(b, 0, 4, StandardCharsets.US_ASCII));
        assertEquals("WAVE", new String(b, 8, 4, StandardCharsets.US_ASCII));
        assertEquals(1, h.getShort(20));        // linear PCM
        assertEquals(1, h.getShort(22));        // mono
        assertEquals(24000, h.getInt(24));      // sample rate
        assertEquals(16, h.getShort(34));       // bits per sample
        assertEquals("data", new String(b, 36, 4, StandardCharsets.US_ASCII));
        int dataBytes = h.getInt(40);
        assertEquals(b.length - 44, dataBytes);
        return samplesOf(Arrays.copyOfRange(b, 44, b.length));
    }

    /** About {@code length} characters of ordinary sentences, single-spaced, no trailing space. */
    private static String longLine(int length) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        while (sb.length() < length) {
            sb.append("Sentence ").append(n++).append(" of the long speech goes on, and on, here. ");
        }
        String s = sb.substring(0, length).trim();
        assertTrue(s.length() >= length - 1);
        return s;
    }

    private static JsonObject bodyOf(RecordedRequest req) {
        return JsonParser.parseString(req.getBody().readUtf8()).getAsJsonObject();
    }

    // ---- one request per short line ------------------------------------------------------------

    @Test
    public void synthesize_shortLine_isOneRequest_forPcm24k_andWritesAWav() throws Exception {
        byte[] answer = pcm(1234, 1);
        server.enqueue(pcmAnswer(answer));
        File dir = tmp.newFolder("clips");
        File out = new File(dir, "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hello  there.", "snx:Maya", "bg_BG", out, r.listener());
        r.await();

        assertNull(r.failed.get());
        assertEquals(out, r.done.get());
        assertArrayEquals(samplesOf(answer), wavSamples(out));
        assertArrayEquals(new String[]{"clip.mp3"}, dir.list());
        assertEquals(1, server.getRequestCount());

        RecordedRequest req = server.takeRequest();
        assertEquals("POST", req.getMethod());
        assertEquals("/tts", req.getPath());
        assertEquals("Bearer k", req.getHeader("Authorization"));
        JsonObject body = bodyOf(req);
        assertEquals("tts-rt-v2", body.get("model").getAsString());
        assertEquals("bg", body.get("language").getAsString());
        assertEquals("Maya", body.get("voice").getAsString());
        assertEquals("pcm_s16le", body.get("audio_format").getAsString());
        assertEquals(24000, body.get("sample_rate").getAsInt());
        // A short line goes as it is: no whitespace touched.
        assertEquals("Hello  there.", body.get("text").getAsString());
    }

    @Test
    public void synthesize_overwritesAnExistingClip() throws Exception {
        File out = new File(tmp.getRoot(), "clip.mp3");
        Files.write(out.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        byte[] answer = pcm(50, 2);
        server.enqueue(pcmAnswer(answer));
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertNull(r.failed.get());
        assertArrayEquals(samplesOf(answer), wavSamples(out));
    }

    // ---- a long line: split, voiced piece by piece, joined into one clip --------------------------

    @Test
    public void synthesize_longLine_isThreeRequests_joinedIntoOneWavWithTwoGaps() throws Exception {
        String text = longLine(2000);
        byte[][] answers = {pcm(1000, 1), pcm(1500, 2), pcm(700, 3)};
        for (byte[] a : answers) {
            server.enqueue(pcmAnswer(a));
        }
        File dir = tmp.newFolder("clips");
        File out = new File(dir, "clip.mp3");
        Result r = new Result();

        repo("k").synthesize(text, "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertNull(r.failed.get());
        assertEquals(out, r.done.get());
        assertEquals(3, server.getRequestCount());
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            RecordedRequest req = server.takeRequest();
            assertEquals("Bearer k", req.getHeader("Authorization"));
            JsonObject body = bodyOf(req);
            String piece = body.get("text").getAsString();
            assertTrue("piece " + i + " is " + piece.length() + " chars", piece.length() <= 900);
            assertEquals("Maya", body.get("voice").getAsString());
            assertEquals("en", body.get("language").getAsString());
            assertEquals("pcm_s16le", body.get("audio_format").getAsString());
            assertEquals(24000, body.get("sample_rate").getAsInt());
            joined.append(i == 0 ? "" : " ").append(piece);
        }
        assertEquals(text, joined.toString());

        int gap = 24000 * 120 / 1000;
        short[] wav = wavSamples(out);
        assertEquals(1000 + 1500 + 700 + 2 * gap, wav.length);
        int pos = 0;
        for (int i = 0; i < answers.length; i++) {
            if (i > 0) {
                for (int g = 0; g < gap; g++) {
                    assertEquals("gap sample", 0, wav[pos++]);
                }
            }
            short[] piece = samplesOf(answers[i]);
            assertArrayEquals(piece, Arrays.copyOfRange(wav, pos, pos + piece.length));
            pos += piece.length;
        }
        assertArrayEquals(new String[]{"clip.mp3"}, dir.list());
    }

    @Test
    public void synthesize_secondPiece402_isOutOfCredits_noClip_noTmp() throws Exception {
        server.enqueue(pcmAnswer(pcm(1000, 1)));
        server.enqueue(new MockResponse().setResponseCode(402)
                .setBody("{\"error_code\":402,\"error_type\":\"organization_balance_exhausted\"}"));
        server.enqueue(pcmAnswer(pcm(700, 3)));
        File dir = tmp.newFolder("clips");
        File out = new File(dir, "clip.mp3");
        Result r = new Result();

        repo("k").synthesize(longLine(2000), "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertNull(r.done.get());
        assertEquals(PremiumFailure.Kind.OUT_OF_CREDITS, r.failed.get().kind);
        assertEquals(402, r.failed.get().httpCode);
        assertEquals(PremiumKeys.Provider.SONIOX, r.failed.get().provider);
        assertEquals("the third piece is never asked for", 2, server.getRequestCount());
        assertFalse(out.exists());
        assertArrayEquals(new String[0], dir.list());
    }

    private SonioxTtsRepository fastRetryRepo(String key) {
        SonioxTtsRepository r = repo(key);
        r.pieceRetryBaseMillis = 1;
        return r;
    }

    @Test
    public void synthesize_secondPiece503_isRetriedAlone_thePaidFirstPieceIsNotBoughtAgain() throws Exception {
        byte[] p1 = pcm(1000, 1);
        byte[] p2 = pcm(1500, 2);
        byte[] p3 = pcm(700, 3);
        server.enqueue(pcmAnswer(p1));
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(pcmAnswer(p2));
        server.enqueue(pcmAnswer(p3));
        File out = new File(tmp.newFolder("clips"), "clip.mp3");
        Result r = new Result();
        String line = longLine(2000);
        List<String> pieces = SonioxTtsRepository.pieces(line);
        assertEquals(3, pieces.size());

        fastRetryRepo("k").synthesize(line, "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertNull(r.failed.get());
        assertEquals(out, r.done.get());
        assertEquals("piece 1 once, piece 2 twice, piece 3 once", 4, server.getRequestCount());
        String[] sent = new String[4];
        for (int i = 0; i < 4; i++) {
            sent[i] = JsonParser.parseString(server.takeRequest().getBody().readUtf8())
                    .getAsJsonObject().get("text").getAsString();
        }
        assertEquals(pieces.get(0), sent[0]);
        assertEquals(pieces.get(1), sent[1]);
        assertEquals("the retry asks for the failed piece, not the line", pieces.get(1), sent[2]);
        assertEquals(pieces.get(2), sent[3]);
        assertEquals(1000 + 1500 + 700 + 2 * 2880, wavSamples(out).length);
    }

    @Test
    public void synthesize_laterPieceStillFailing_isOneOff_soTheLineIsNotSentAgain() throws Exception {
        server.enqueue(pcmAnswer(pcm(1000, 1)));
        for (int i = 0; i < SonioxTtsRepository.PIECE_MAX_ATTEMPTS; i++) {
            server.enqueue(new MockResponse().setResponseCode(429));
        }
        File dir = tmp.newFolder("clips");
        File out = new File(dir, "clip.mp3");
        Result r = new Result();

        fastRetryRepo("k").synthesize(longLine(2000), "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertNull(r.done.get());
        assertEquals("a RETRYABLE here would make the caller buy piece 1 again",
                PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertEquals(429, r.failed.get().httpCode);
        assertEquals(1 + SonioxTtsRepository.PIECE_MAX_ATTEMPTS, server.getRequestCount());
        assertFalse(out.exists());
        assertArrayEquals(new String[0], dir.list());
    }

    @Test
    public void synthesize_firstPieceRetryable_goesToTheCallerAsIs_nothingWasPaid() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503));
        File out = new File(tmp.newFolder("clips"), "clip.mp3");
        Result r = new Result();

        fastRetryRepo("k").synthesize(longLine(2000), "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.RETRYABLE, r.failed.get().kind);
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void synthesize_splitLine_reportsProgressPerPiece() throws Exception {
        server.enqueue(pcmAnswer(pcm(1000, 1)));
        server.enqueue(pcmAnswer(pcm(1500, 2)));
        server.enqueue(pcmAnswer(pcm(700, 3)));
        File out = new File(tmp.newFolder("clips"), "clip.mp3");
        java.util.concurrent.atomic.AtomicInteger progress = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);

        repo("k").synthesize(longLine(2000), "snx:Maya", "en_US", out, new CloudTtsListener() {
            @Override
            public void onDone(File clip) {
                done.countDown();
            }

            @Override
            public void onFailed(PremiumFailure f) {
                done.countDown();
            }

            @Override
            public void onProgress() {
                progress.incrementAndGet();
            }
        });

        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertTrue(out.exists());
        assertEquals("one touch after each piece but the last", 2, progress.get());
    }

    @Test
    public void pieces_aHardCut_neverSplitsAnEventTag() {
        // No space at all near the limit: the chunker must hard-cut, but not inside [sighs].
        StringBuilder sb = new StringBuilder();
        while (sb.length() < SonioxTtsRepository.SONIOX_MAX_CHARS - 3) {
            sb.append('a');
        }
        sb.append("[sighs]");
        while (sb.length() < 1500) {
            sb.append('b');
        }
        List<String> pieces = SonioxTtsRepository.pieces(sb.toString());
        assertTrue(pieces.size() > 1);
        int whole = 0;
        for (String piece : pieces) {
            if (piece.contains("[sighs]")) {
                whole++;
            }
            assertEquals("a piece holds a split tag: " + piece.substring(Math.max(0, piece.length() - 12)),
                    piece.chars().filter(c -> c == '[').count(), piece.chars().filter(c -> c == ']').count());
        }
        assertEquals(1, whole);
    }

    @Test
    public void synthesize_pieceLongerThan115s_isOneOff_noClip() throws Exception {
        // Soniox cuts audio at 2 minutes and still answers 200: past 115 s it was cut.
        server.enqueue(pcmAnswer(new byte[115 * 24000 * 2 + 2]));
        File dir = tmp.newFolder("clips");
        File out = new File(dir, "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertFalse(out.exists());
        assertArrayEquals(new String[0], dir.list());
    }

    @Test
    public void synthesize_pieceOfExactly115s_isKept() throws Exception {
        server.enqueue(pcmAnswer(new byte[115 * 24000 * 2]));
        File out = new File(tmp.getRoot(), "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertNull(r.failed.get());
        assertEquals(44L + 115 * 24000 * 2, out.length());
    }

    @Test
    public void synthesize_oddByteCount_isOneOff_noClip() throws Exception {
        server.enqueue(pcmAnswer(new byte[101]));
        File dir = tmp.newFolder("clips");
        File out = new File(dir, "clip.mp3");
        Result r = new Result();

        repo("k").synthesize("Hi.", "snx:Maya", "en_US", out, r.listener());
        r.await();

        assertEquals(PremiumFailure.Kind.ONE_OFF, r.failed.get().kind);
        assertArrayEquals(new String[0], dir.list());
    }

    // ---- the split itself (pure) ----------------------------------------------------------------

    @Test
    public void pieces_shortLine_isTheLineUntouched() {
        assertEquals(Collections.singletonList("[calm] Hi  there."),
                SonioxTtsRepository.pieces("[calm] Hi  there."));
        String exactly900 = longLine(2000).substring(0, 900);
        assertEquals(Collections.singletonList(exactly900), SonioxTtsRepository.pieces(exactly900));
    }

    @Test
    public void pieces_longLineWithAMoodTag_carryTheTagOnEveryPiece_within900() {
        // [calm] / [happy] / [warm] are Soniox's own words, not the Kitten moods the chunker knows.
        for (String tag : new String[]{"[calm]", "[happy]", "[warm]", "[surprised]"}) {
            String body = longLine(2000);
            List<String> pieces = SonioxTtsRepository.pieces(tag + " " + body);
            assertTrue(pieces.size() >= 3);
            StringBuilder joined = new StringBuilder();
            for (String p : pieces) {
                assertTrue(tag + ": " + p.length() + " chars", p.length() <= 900);
                assertTrue(p, p.startsWith(tag + " "));
                assertEquals(p, -1, p.indexOf(tag, 1));
                joined.append(joined.length() == 0 ? "" : " ").append(p.substring(tag.length() + 1));
            }
            assertEquals(body, joined.toString());
        }
    }

    @Test
    public void pieces_aLeadingEventTag_staysOnTheFirstPieceOnly() {
        String text = "[sighs] " + longLine(2000);
        List<String> pieces = SonioxTtsRepository.pieces(text);
        assertTrue(pieces.get(0).startsWith("[sighs] "));
        for (int i = 1; i < pieces.size(); i++) {
            assertFalse(pieces.get(i), pieces.get(i).contains("[sighs]"));
        }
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
    public void clipKey_isTheModelFormatAndSplit() {
        // PCM at 24 kHz, lines split at 900 chars joined with 120 ms: the old MP3 clips re-key.
        assertEquals("tts-rt-v2/pcm24k/split900/g120", SonioxTtsRepository.CLIP_KEY);
        assertTrue(SonioxTtsRepository.CLIP_KEY.startsWith(SonioxTtsRepository.MODEL + "/"));
    }
}
