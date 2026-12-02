package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenPrompts;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Outcome;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * ElevenLabs scene sounds against a local server and an in-memory database: the request, what is
 * stored, what is reused (a paid sound is never bought again while its file is there), that two
 * jobs wanting the same new sound buy it once, and what a failure leaves. MP3 decoding is
 * {@code MediaCodec}, which the JVM has not, so the repository's {@code Decoder} seam gives back a
 * synthetic clip.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ElevenLabsSoundRepositoryTest
{
    /** Every test blocks on the server and the repository's lock: a regression must fail, not hang. */
    @Rule
    public final Timeout perTest = Timeout.seconds(60);

    private static final Want RAIN_BED = new Want("bed", "rain", 2);
    private static final Want SPLASH = new Want("oneshot", "splash", 2);
    private static final byte[] MP3 = "ID3abc".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OLD_SOUND = "a stored sound".getBytes(StandardCharsets.UTF_8);

    private Context context;
    private AudiobookProjectDatabase db;
    private MockWebServer server;
    private FakeDecoder decoder;
    private List<Long> sleeps;
    private int projectId;
    private ElevenLabsSoundRepository repo;

    @Before
    public void setUp() throws Exception
    {
        context = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(context, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        server = new MockWebServer();
        server.start();
        decoder = new FakeDecoder();
        sleeps = new CopyOnWriteArrayList<>();
        projectId = newProject();
        repo = repo("k");
    }

    @After
    public void tearDown() throws Exception
    {
        server.shutdown();
        db.close();
    }

    private ElevenLabsSoundRepository repo(String key)
    {
        return new ElevenLabsSoundRepository(context, db, new OkHttpClient(), server.url("/").toString(),
                () -> key, decoder, sleeps::add);
    }

    // ---- the request ---------------------------------------------------------------------------

    @Test
    public void ensureSync_bedRequestBody() throws Exception
    {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));

        repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), "fantasy");

        RecordedRequest req = server.takeRequest();
        assertEquals("POST", req.getMethod());
        assertEquals("/v1/sound-generation?output_format=mp3_44100_128", req.getPath());
        assertEquals("k", req.getHeader("xi-api-key"));
        assertNull(req.getHeader("Authorization"));
        JsonObject body = JsonParser.parseString(req.getBody().readUtf8()).getAsJsonObject();
        assertEquals("eleven_text_to_sound_v3", body.get("model_id").getAsString());
        assertEquals(30.0, body.get("duration_seconds").getAsDouble(), 0.0);
        assertFalse("the app loops the bed itself", body.has("loop"));
        assertEquals(SoundGenPrompts.build("bed", "rain", 2, "fantasy"), body.get("text").getAsString());
        // Only the 2xx body reaches the decoder, and its temporary MP3 is gone afterwards.
        assertArrayEquals(MP3, decoder.lastBytes.get());
        assertFalse(decoder.lastFile.get().exists());
    }

    @Test
    public void ensureSync_oneShotHasNoDuration() throws Exception
    {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));

        repo.ensureSync(projectId, Collections.singletonList(SPLASH), null);

        JsonObject body = JsonParser.parseString(server.takeRequest().getBody().readUtf8()).getAsJsonObject();
        assertEquals("eleven_text_to_sound_v3", body.get("model_id").getAsString());
        assertFalse("the API picks a one-shot's length", body.has("duration_seconds"));
        assertFalse(body.has("loop"));
        assertEquals(SoundGenPrompts.build("oneshot", "splash", 2, null), body.get("text").getAsString());
    }

    // ---- what is stored and reused ----------------------------------------------------------------

    @Test
    public void ensureSync_storesRowAndWav() throws Exception
    {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));

        Outcome out = repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), "fantasy");

        assertEquals(1, out.generated);
        assertEquals(0, out.reused);
        assertEquals(0, out.failed);
        AmbienceAsset row = out.assets.get(RAIN_BED);
        assertNotNull(row);
        assertEquals("ElevenLabs-BYO", row.getLicense());
        assertEquals("el:bed:rain:2", row.getEffectKey());
        assertEquals("elevenlabs", row.getBundleId());
        assertEquals("GENERATED", row.getSource());
        assertEquals("BED", row.getCategory());
        assertEquals("rain", row.getSemanticKey());
        assertEquals(2, row.getIntensityLevel());
        assertEquals(ElevenLabsSoundRepository.RECIPE + "|genre=fantasy", row.getProvenance());
        assertEquals(Integer.valueOf(projectId), row.getProjectId());
        File dir = new File(new File(context.getFilesDir(), "ambience_el"), String.valueOf(projectId));
        File wav = new File(dir, "el_bed_rain_2.wav");
        assertEquals(wav.getAbsolutePath(), row.getFilePath());
        assertTrue(wav.isFile());
        assertEquals("a 16-bit stereo 44.1 kHz WAV", "RIFF",
                new String(Arrays.copyOf(Files.readAllBytes(wav.toPath()), 4), StandardCharsets.US_ASCII));
        assertEquals(Collections.singletonList(wav.getName()), Arrays.asList(dir.list()));
        // The row handed back is the stored one, with its database id.
        List<AmbienceAsset> rows = db.ambienceAssetDao().getForProject(projectId);
        assertEquals(1, rows.size());
        assertEquals(rows.get(0).getId(), row.getId());
        assertEquals(1, repo.countProjectSounds(projectId));
    }

    /** Owner decision: a paid sound stays in use while its file exists, whatever recipe made it. */
    @Test
    public void ensureSync_reusesStoredSoundWhateverRecipe() throws Exception
    {
        AmbienceAsset stored = ownRow(RAIN_BED, "elevenlabs/old|genre=x");

        Outcome out = repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), "fantasy");

        assertEquals(0, server.getRequestCount());
        assertEquals(1, out.reused);
        assertEquals(0, out.generated);
        assertEquals(stored.getId(), out.assets.get(RAIN_BED).getId());
        assertArrayEquals(OLD_SOUND, Files.readAllBytes(new File(stored.getFilePath()).toPath()));
    }

    @Test
    public void ensureSync_missingFile_buysAgain() throws Exception
    {
        AmbienceAsset stored = ownRow(RAIN_BED, ElevenLabsSoundRepository.RECIPE + "|genre=");
        assertTrue(new File(stored.getFilePath()).delete());
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));

        Outcome out = repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), null);

        assertEquals(1, server.getRequestCount());
        assertEquals(1, out.generated);
        List<AmbienceAsset> rows = db.ambienceAssetDao().getForProject(projectId);
        assertEquals("the broken row is gone, the new one stored", 1, rows.size());
        assertEquals(out.assets.get(RAIN_BED).getId(), rows.get(0).getId());
        assertTrue(new File(rows.get(0).getFilePath()).isFile());
    }

    /** Review Focus 5: two scene jobs want the same new sound at the same time; it is bought once. */
    @Test
    public void twoCallsSameWant_oneRequest() throws Exception
    {
        // Two answers: a broken lock then sends a second request and fails the count, not the clock.
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));
        CountDownLatch firstDecoding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        decoder.holdFirst(firstDecoding, release);
        AtomicReference<Outcome> first = new AtomicReference<>();
        AtomicReference<Outcome> second = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread a = call(first, error);
        a.start();
        assertTrue("the first call bought its sound", firstDecoding.await(20, TimeUnit.SECONDS));
        Thread b = call(second, error);
        b.start();
        // The second call stands at the lock while the first is inside it.
        long deadline = System.currentTimeMillis() + 10_000;
        while (b.getState() != Thread.State.WAITING && b.getState() != Thread.State.BLOCKED
                && b.getState() != Thread.State.TERMINATED && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(5);
        }
        Thread.sleep(100);
        release.countDown();
        a.join(20_000);
        b.join(20_000);

        assertNull(error.get());
        assertEquals(1, server.getRequestCount());
        assertEquals(1, first.get().generated);
        assertEquals(0, second.get().generated);
        assertEquals(1, second.get().reused);
        assertEquals(first.get().assets.get(RAIN_BED).getId(), second.get().assets.get(RAIN_BED).getId());
        assertEquals(1, db.ambienceAssetDao().getForProject(projectId).size());
    }

    // ---- failures ----------------------------------------------------------------------------------

    @Test
    public void ensureSync_401_throwsKeyRejected_storesNothing() throws Exception
    {
        server.enqueue(new MockResponse().setResponseCode(401)
                .setBody("{\"detail\":{\"status\":\"invalid_api_key\",\"message\":\"bad\"}}"));

        PremiumFailure f = expectFailure(Collections.singletonList(RAIN_BED));

        assertEquals(PremiumKeys.Provider.ELEVENLABS, f.provider);
        assertEquals(PremiumFailure.Kind.KEY_REJECTED, f.kind);
        assertEquals(1, server.getRequestCount());
        assertTrue(db.ambienceAssetDao().getForProject(projectId).isEmpty());
        assertEquals("no error body, no .tmp", 0, filesIn(projectId).size());
        assertFalse("the error body never reached the decoder", decoder.called());
    }

    @Test
    public void ensureSync_401QuotaExceeded_isOutOfCredits() throws Exception
    {
        server.enqueue(new MockResponse().setResponseCode(401)
                .setBody("{\"detail\":{\"status\":\"quota_exceeded\"}}"));

        assertEquals(PremiumFailure.Kind.OUT_OF_CREDITS,
                expectFailure(Collections.singletonList(RAIN_BED)).kind);
    }

    @Test
    public void ensureSync_noKey_throwsKeyMissing_sendsNothing() throws Exception
    {
        repo = repo("  ");

        PremiumFailure f = expectFailure(Collections.singletonList(RAIN_BED));

        assertEquals(PremiumFailure.Kind.KEY_MISSING, f.kind);
        assertEquals(0, server.getRequestCount());
    }

    /** A stored sound needs no key: nothing is bought. */
    @Test
    public void ensureSync_noKey_allStored_reuses() throws Exception
    {
        ownRow(RAIN_BED, ElevenLabsSoundRepository.RECIPE + "|genre=");
        repo = repo("");

        Outcome out = repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), null);

        assertEquals(1, out.reused);
        assertEquals(0, server.getRequestCount());
    }

    /** Sounds bought before a failure stay: a retry after topping up pays only for what is missing. */
    @Test
    public void ensureSync_failureKeepsSoundsAlreadyStored() throws Exception
    {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));
        server.enqueue(new MockResponse().setResponseCode(401).setBody("{\"detail\":{\"status\":\"quota_exceeded\"}}"));

        expectFailure(Arrays.asList(RAIN_BED, SPLASH));

        List<AmbienceAsset> rows = db.ambienceAssetDao().getForProject(projectId);
        assertEquals(1, rows.size());
        assertEquals("el:bed:rain:2", rows.get(0).getEffectKey());
        assertTrue(new File(rows.get(0).getFilePath()).isFile());
    }

    @Test
    public void ensureSync_retryableThenOk_retries() throws Exception
    {
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "7"));
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));

        Outcome out = repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), null);

        assertEquals(1, out.generated);
        assertEquals(2, server.getRequestCount());
        assertEquals("Retry-After wins", Collections.singletonList(7_000L), sleeps);
    }

    @Test
    public void ensureSync_retryableAtTheCap_throws() throws Exception
    {
        for (int i = 0; i < 4; i++)
        {
            server.enqueue(new MockResponse().setResponseCode(500));
        }

        PremiumFailure f = expectFailure(Collections.singletonList(RAIN_BED));

        assertEquals(PremiumFailure.Kind.RETRYABLE, f.kind);
        assertEquals(500, f.httpCode);
        assertEquals("three attempts, like the TTS rule", 3, server.getRequestCount());
        assertEquals(Arrays.asList(2_000L, 4_000L), sleeps);
        assertTrue(db.ambienceAssetDao().getForProject(projectId).isEmpty());
    }

    /** A clip that is not a sound (here: silence) is a one-off failure, and nothing is stored. */
    @Test
    public void ensureSync_silentClip_isOneOff() throws Exception
    {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));
        decoder.silent = true;

        PremiumFailure f = expectFailure(Collections.singletonList(RAIN_BED));

        assertEquals(PremiumFailure.Kind.ONE_OFF, f.kind);
        assertFalse(f.isAccountLevel());
        assertTrue(db.ambienceAssetDao().getForProject(projectId).isEmpty());
        assertEquals(0, filesIn(projectId).size());
    }

    // ---- other generators' rows ------------------------------------------------------------------

    @Test
    public void ensureSync_doesNotTouchSa3Rows() throws Exception
    {
        AmbienceAsset sa3 = foreignRow("gen:bed:rain:2", "SA3-Generated", "sa3|genre=", "gen_bed_rain_2.wav");
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(MP3)));

        Outcome out = repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), null);

        assertEquals("the on-phone generator's sound is not reused", 1, out.generated);
        assertEquals(1, repo.countProjectSounds(projectId));
        File elFile = new File(out.assets.get(RAIN_BED).getFilePath());

        repo.forgetProjectSounds(projectId);

        List<AmbienceAsset> rows = db.ambienceAssetDao().getForProject(projectId);
        assertEquals(1, rows.size());
        assertEquals(sa3.getId(), rows.get(0).getId());
        assertArrayEquals(OLD_SOUND, Files.readAllBytes(new File(sa3.getFilePath()).toPath()));
        assertFalse(elFile.exists());
        assertEquals(0, repo.countProjectSounds(projectId));
    }

    @Test
    public void deleteProjectFiles_removesTheProjectsFolderOnly() throws Exception
    {
        File mine = new File(new File(context.getFilesDir(), "ambience_el"), String.valueOf(projectId));
        File other = new File(new File(context.getFilesDir(), "ambience_el"), String.valueOf(projectId + 1));
        assertTrue(mine.mkdirs());
        assertTrue(other.mkdirs());
        Files.write(new File(mine, "el_bed_rain_2.wav").toPath(), OLD_SOUND);
        Files.write(new File(other, "el_bed_rain_2.wav").toPath(), OLD_SOUND);

        ElevenLabsSoundRepository.deleteProjectFiles(context, projectId);

        assertFalse(mine.exists());
        assertTrue(new File(other, "el_bed_rain_2.wav").isFile());
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private Thread call(AtomicReference<Outcome> result, AtomicReference<Throwable> error)
    {
        return new Thread(() -> {
            try
            {
                result.set(repo.ensureSync(projectId, Collections.singletonList(RAIN_BED), null));
            }
            catch (Throwable t)
            {
                error.set(t);
            }
        });
    }

    @Test
    public void ensureSync_keyOutsideAscii_isKeyRejected_nothingSent() throws Exception
    {
        repo = repo("k\u00e9y");

        PremiumFailure f = expectFailure(Collections.singletonList(RAIN_BED));

        assertEquals(PremiumFailure.Kind.KEY_REJECTED, f.kind);
        assertEquals(0, server.getRequestCount());
        assertTrue(db.ambienceAssetDao().getForProject(projectId).isEmpty());
    }

    @Test
    public void ensureSync_answerCutMidStream_isOneOff_notRetried() throws Exception
    {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(new byte[200_000]))
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY));
        repo = new ElevenLabsSoundRepository(context, db, PremiumHttp.client(), server.url("/").toString(),
                () -> "k", decoder, sleeps::add);

        PremiumFailure f = expectFailure(Collections.singletonList(RAIN_BED));

        assertEquals(PremiumFailure.Kind.ONE_OFF, f.kind);
        assertEquals("a paid answer is not bought again", 1, server.getRequestCount());
        assertTrue(sleeps.isEmpty());
    }

    private PremiumFailure expectFailure(List<Want> wants) throws InterruptedException
    {
        try
        {
            repo.ensureSync(projectId, wants, null);
        }
        catch (PremiumFailureException e)
        {
            assertNotNull(e.failure);
            return e.failure;
        }
        fail("expected a PremiumFailureException");
        return null;
    }

    private List<String> filesIn(int project)
    {
        File dir = new File(new File(context.getFilesDir(), "ambience_el"), String.valueOf(project));
        String[] names = dir.list();
        return names == null ? new ArrayList<>() : Arrays.asList(names);
    }

    private int newProject()
    {
        long rowId = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", "book", new Date(), new Date()));
        return db.projectWithMetadataDao().getProjectIdByRowId(rowId);
    }

    /** A sound this repository stored earlier, with its file. */
    private AmbienceAsset ownRow(Want w, String provenance) throws IOException
    {
        File dir = new File(new File(context.getFilesDir(), "ambience_el"), String.valueOf(projectId));
        assertTrue(dir.isDirectory() || dir.mkdirs());
        String key = "el:" + w.role + ":" + w.semanticKey + ":" + w.tier;
        File file = new File(dir, key.replace(':', '_') + ".wav");
        Files.write(file.toPath(), OLD_SOUND);
        AmbienceAsset row = new AmbienceAsset(projectId, key, "bed".equals(w.role) ? "BED" : "ONESHOT", w.tier,
                file.getAbsolutePath(), 0, 0, "GENERATED", "ElevenLabs-BYO", provenance);
        row.setSemanticKey(w.semanticKey);
        row.setBundleId("elevenlabs");
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }

    private AmbienceAsset foreignRow(String effectKey, String license, String provenance, String fileName)
            throws IOException
    {
        File file = new File(context.getFilesDir(), fileName);
        Files.write(file.toPath(), OLD_SOUND);
        AmbienceAsset row = new AmbienceAsset(projectId, effectKey, "BED", 2, file.getAbsolutePath(), 0, 0,
                "GENERATED", license, provenance);
        row.setSemanticKey("rain");
        row.setBundleId("generated");
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }

    /**
     * Two seconds of stereo noise for any MP3 (silence when {@link #silent}). Records what it was
     * given; can hold its first call until released.
     */
    private static final class FakeDecoder implements ElevenLabsSoundRepository.Decoder
    {
        final AtomicReference<byte[]> lastBytes = new AtomicReference<>();
        final AtomicReference<File> lastFile = new AtomicReference<>();
        volatile boolean silent;
        private volatile CountDownLatch entered;
        private volatile CountDownLatch release;

        void holdFirst(CountDownLatch entered, CountDownLatch release)
        {
            this.entered = entered;
            this.release = release;
        }

        boolean called()
        {
            return lastFile.get() != null;
        }

        @Override
        public float[][] decode(File mp3) throws IOException
        {
            lastFile.set(mp3);
            lastBytes.set(Files.readAllBytes(mp3.toPath()));
            CountDownLatch in = entered;
            if (in != null)
            {
                entered = null;
                in.countDown();
                try
                {
                    release.await(20, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            int frames = 2 * 44100;
            float[][] clip = new float[2][frames];
            if (!silent)
            {
                Random r = new Random(7);
                for (int c = 0; c < 2; c++)
                {
                    for (int i = 0; i < frames; i++)
                    {
                        clip[c][i] = (float) (r.nextGaussian() * 0.1);
                    }
                }
            }
            return clip;
        }
    }
}
