package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenKeys;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenPrompts;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.TextBlockWithDataDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.network.ElevenLabsSoundRequest;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Outcome;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.soundgen.Sa3Engine;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * ElevenLabs as a scene-sound source, on the user's own key: turns the sounds a scene wants into the
 * book's own {@code GENERATED} {@link AmbienceAsset} rows and WAV files, buying only what is missing
 * ({@code POST /v1/sound-generation}, SFX v3). The same flow as the on-phone generator
 * ({@link SoundGenRepository}): one sound per book and cue key, reused by every scene, the same
 * prompts ({@link SoundGenPrompts}) and the same post-processing ({@link SoundGenRepository#postProcess}),
 * so {@link SceneSoundSource} writes and renders its layers unchanged.
 *
 * <p><b>Paid sounds are never bought again automatically (owner decision).</b> A row is valid while it
 * is this repository's own (licence {@link #LICENSE} and a {@link #KEY_PREFIX} effect key) and its file
 * exists. The recipe and the genre it was made with are recorded ({@code provenance}) but never make
 * it stale: a change to the shared prompts costs nothing. A row whose file is gone is deleted and
 * bought again (nothing to play). Only {@link #forgetProjectSounds} (an explicit user action) replaces
 * the rest.</p>
 *
 * <p><b>What a call may touch.</b> Only its own rows, never another generator's {@code GENERATED} rows
 * (the on-phone {@code SA3-Generated} ones); of its own, a call deletes only a wanted row whose file is
 * gone.</p>
 *
 * <p><b>Bought once.</b> Calls that buy are serialized by ONE static lock, shared by every instance,
 * and the rows are read again inside it: a job that stood behind another job's purchase finds the
 * sound that job stored. A call whose wants are all stored answers on its caller's thread, reading
 * only, and never waits for the lock.</p>
 *
 * <p><b>No silent fallback.</b> A request that fails is retried while it is {@code RETRYABLE}, up to
 * {@link #MAX_ATTEMPTS} attempts ({@code Retry-After} wins, else 2·2^n s capped 30 s); any other
 * failure, or a clip that is not a sound, throws {@link PremiumFailureException} at once. The sounds
 * already stored stay, so a retry pays only for what is missing.</p>
 *
 * <p><b>HTTP</b> as the premium voices: {@code PremiumHttp}'s plain client, the key from the vault at
 * call time, trimmed, only in the {@code xi-api-key} header. Only a 2xx body is written, to a temporary
 * MP3 next to the sound (by {@code .tmp} then rename), decoded, deleted; an error body is read as a
 * string to classify it. Files: {@code filesDir/ambience_el/<projectId>/<effect key with ':' as
 * '_'>.wav}, 16-bit stereo 44.1 kHz, written as {@code .wav.tmp} and renamed BEFORE the row is
 * inserted.</p>
 *
 * <p>Synchronous: for a scene-job thread, never the main thread.</p>
 */
public final class ElevenLabsSoundRepository
{
    private static final String TAG = "ElevenLabsSounds";

    public static final String LICENSE = "ElevenLabs-BYO";
    /** Every effect key this repository stores starts with this: {@code el:<role>:<semantic key>:<tier>}. */
    public static final String KEY_PREFIX = "el:";
    public static final String BUNDLE_ID = "elevenlabs";
    public static final String MODEL = "eleven_text_to_sound_v3";
    /** How a sound was made; stored in its provenance for information only (it never invalidates). */
    public static final String RECIPE = "elevenlabs/eleven_text_to_sound_v3/r1";

    static final String BASE_URL = "https://api.elevenlabs.io";
    /** A bed asks for the API maximum; the app loops it itself. A one-shot sends no length. */
    static final double BED_SECONDS = 30.0;
    /** Attempts per sound for a RETRYABLE failure, as the scene job's OpenAI voices. */
    static final int MAX_ATTEMPTS = 3;

    private static final String OUTPUT_FORMAT = "mp3_44100_128";
    private static final String DIR_NAME = "ambience_el";
    private static final String SOURCE_GENERATED = "GENERATED";
    private static final String CATEGORY_BED = "BED";
    private static final String CATEGORY_ONESHOT = "ONESHOT";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Gson GSON = new Gson();
    private static final PremiumKeys.Provider PROVIDER = PremiumKeys.Provider.ELEVENLABS;

    /** One lock for every instance: two calls never buy at once, so a sound is bought once. */
    private static final ReentrantLock LOCK = new ReentrantLock(true);

    /** Turns a downloaded MP3 into a {@code [2][frames]} stereo clip at 44.1 kHz. A seam: MP3 decoding is {@code MediaCodec}. */
    interface Decoder
    {
        float[][] decode(File mp3) throws IOException;
    }

    /** Waits between attempts. A seam, so a test does not wait. */
    interface Sleeper
    {
        void sleep(long millis) throws InterruptedException;
    }

    /** What a scene job shows while its sounds are bought. Called on the CALLING thread; must not block. */
    interface Listener
    {
        /** The call has something to buy and waits for another call's purchases first. */
        void onWaiting();

        /** The call is about to buy {@code current}, the {@code done}+1-th of {@code total}. */
        void onBuying(int done, int total, Want current);
    }

    private final Context context;
    private final AmbienceAssetDao assetDao;
    private final TextBlockWithDataDao projectDao;
    private final OkHttpClient http;
    private final String baseUrl;
    private final Supplier<String> key;
    private final Decoder decoder;
    private final Sleeper sleeper;

    /** Over the app database, with the real client, the vault's key and the platform decoder. */
    public ElevenLabsSoundRepository(Context ctx)
    {
        this(ctx, AudiobookProjectDatabase.getInstance(ctx.getApplicationContext()));
    }

    /** Over a given database (the scene job's own, or a test's). */
    public ElevenLabsSoundRepository(Context ctx, AudiobookProjectDatabase db)
    {
        this(ctx, db, PremiumHttp.client(), BASE_URL, null, ElevenLabsSoundRepository::decodeMp3, Thread::sleep);
    }

    /** Test seam: a client, a base URL, a key ({@code null} = the vault), a decoder and a sleep of the test's choosing. */
    ElevenLabsSoundRepository(Context ctx, AudiobookProjectDatabase db, OkHttpClient http, String baseUrl,
                              @Nullable Supplier<String> key, Decoder decoder, Sleeper sleeper)
    {
        Context app = ctx.getApplicationContext();
        this.context = app != null ? app : ctx;
        this.assetDao = db.ambienceAssetDao();
        this.projectDao = db.textBlockWithDataDao();
        this.http = http;
        this.baseUrl = baseUrl;
        this.key = key != null ? key : () -> PremiumKeys.getKey(context, PROVIDER);
        this.decoder = decoder;
        this.sleeper = sleeper;
    }

    // ---- keys and files ------------------------------------------------------------------------

    /** {@code el:bed:rain:2}: the effect key of a want, in this repository's own namespace. */
    static String effectKey(Want w)
    {
        return KEY_PREFIX + w.role + ":" + w.semanticKey + ":" + w.tier;
    }

    /** Where a project's ElevenLabs sounds live. */
    static File projectDir(Context ctx, int projectId)
    {
        return new File(new File(ctx.getFilesDir(), DIR_NAME), String.valueOf(projectId));
    }

    /** {@code el:bed:rain:2} → {@code el_bed_rain_2.wav} (a colon is not legal in every file name). */
    static String fileName(String effectKey)
    {
        return effectKey.replace(':', '_') + ".wav";
    }

    /** Removes a deleted project's ElevenLabs sounds (its rows go with the project, by CASCADE). */
    public static void deleteProjectFiles(Context ctx, int projectId)
    {
        File dir = projectDir(ctx, projectId);
        File[] files = dir.listFiles();
        if (files != null)
        {
            for (File f : files)
            {
                delete(f);
            }
        }
        delete(dir);
    }

    private static void delete(File f)
    {
        if (f.exists() && !f.delete())
        {
            Log.w(TAG, "could not delete " + f);
        }
    }

    /** A row this repository made. Other generators store {@code GENERATED} rows of their own. */
    private static boolean isOwn(AmbienceAsset row)
    {
        return LICENSE.equals(row.getLicense()) && row.getEffectKey() != null
                && row.getEffectKey().startsWith(KEY_PREFIX);
    }

    // ---- the book's sounds ---------------------------------------------------------------------

    /** How many ElevenLabs sounds the book has stored (its own rows). Reads only. */
    public int countProjectSounds(int projectId)
    {
        int count = 0;
        for (AmbienceAsset row : assetDao.getForProject(projectId))
        {
            if (isOwn(row))
            {
                count++;
            }
        }
        return count;
    }

    /**
     * Takes the sounds' lock ({@link #LOCK}, the one every purchase and {@link #forgetProjectSounds}
     * take) for a scene job that is about to point layers at sounds it was handed, and render them:
     * while it is held no sound is deleted. Release with {@link #releaseSounds} in a {@code finally}.
     * Reentrant. Never take {@code SceneAudioOrchestrator}'s bake lock while holding it (the job takes
     * the bake lock first).
     */
    static void holdSounds()
    {
        LOCK.lock();
    }

    /** Ends a {@link #holdSounds}. */
    static void releaseSounds()
    {
        LOCK.unlock();
    }

    /**
     * Deletes the book's ElevenLabs sounds, rows and files (an explicit user action: the next scene
     * jobs buy them again). Their scene layers go with the rows (CASCADE). Never touches another
     * generator's rows. Waits for a call that is buying, and for a scene job that is writing layers
     * over the book's sounds or rendering them ({@link #holdSounds}); a job that was handed a sound
     * before this ran finds it gone at its layer write and fails instead of baking without it.
     */
    public void forgetProjectSounds(int projectId)
    {
        LOCK.lock();
        try
        {
            for (AmbienceAsset row : assetDao.getForProject(projectId))
            {
                if (isOwn(row))
                {
                    assetDao.deleteById(row.getId());
                    delete(new File(row.getFilePath()));
                }
            }
        }
        finally
        {
            LOCK.unlock();
        }
    }

    /** {@link #ensureSync(int, Collection, String, Listener)} with nobody listening. */
    public Outcome ensureSync(int projectId, Collection<Want> wants, @Nullable String genre)
            throws PremiumFailureException, InterruptedException
    {
        return ensureSync(projectId, wants, genre, null);
    }

    /**
     * Makes sure every want has a sound, buying the missing ones one after the other, and blocks
     * until that is done. A call whose wants are all stored returns them at once on the calling
     * thread, without the lock, a key or a request, and tells {@code l} nothing.
     *
     * @param wants duplicates are bought once
     * @param genre the book's genre for the prompts, or null; it never keys or invalidates a sound
     * @return every want's stored row in {@code assets}; {@code failed} counts only wants without a
     *         prompt (an unknown key), which are never sent
     * @throws PremiumFailureException a request failed for good (no key, a rejected key, no credits, a
     *                                  missing permission, a server error after its retries) or its
     *                                  clip is not a sound; the sounds stored before it stay
     * @throws InterruptedException     the calling thread was interrupted while it waited
     */
    Outcome ensureSync(int projectId, Collection<Want> wants, @Nullable String genre, @Nullable Listener l)
            throws PremiumFailureException, InterruptedException
    {
        Set<Want> unique = new LinkedHashSet<>(wants);
        Map<Want, AmbienceAsset> stored = allStored(projectId, unique);
        if (stored != null)
        {
            return new Outcome(stored, 0, stored.size(), 0);
        }
        if (!LOCK.tryLock())
        {
            if (l != null)
            {
                l.onWaiting();
            }
            LOCK.lockInterruptibly();
        }
        try
        {
            return buyMissing(projectId, unique, genre, l);
        }
        finally
        {
            LOCK.unlock();
        }
    }

    /**
     * The caller's thread; reads only. Every want's sound when ALL of them have one (an own row whose
     * file exists), else null. Deletes nothing: a broken row stays until a call that buys comes by.
     * Safe beside a purchase: a sound's file is in place before its row is inserted.
     */
    @Nullable
    private Map<Want, AmbienceAsset> allStored(int projectId, Set<Want> wants)
    {
        Map<Want, AmbienceAsset> found = new LinkedHashMap<>();
        if (wants.isEmpty())
        {
            return found;
        }
        Map<String, AmbienceAsset> playable = new HashMap<>();
        for (AmbienceAsset row : assetDao.getForProject(projectId))
        {
            if (isOwn(row) && !playable.containsKey(row.getEffectKey()) && new File(row.getFilePath()).isFile())
            {
                playable.put(row.getEffectKey(), row);
            }
        }
        for (Want w : wants)
        {
            AmbienceAsset row = playable.get(effectKey(w));
            if (row == null)
            {
                return null;
            }
            found.put(w, row);
        }
        return found;
    }

    /** With the lock held: reads the rows again and buys what is still missing. */
    private Outcome buyMissing(int projectId, Set<Want> wants, @Nullable String genre, @Nullable Listener l)
            throws PremiumFailureException, InterruptedException
    {
        Map<String, List<AmbienceAsset>> own = new HashMap<>();
        for (AmbienceAsset row : assetDao.getForProject(projectId))
        {
            if (isOwn(row))
            {
                List<AmbienceAsset> sameKey = own.get(row.getEffectKey());
                if (sameKey == null)
                {
                    sameKey = new ArrayList<>();
                    own.put(row.getEffectKey(), sameKey);
                }
                sameKey.add(row);
            }
        }
        Map<Want, AmbienceAsset> found = new LinkedHashMap<>();
        Map<Want, String> toBuy = new LinkedHashMap<>();
        int failed = 0;
        for (Want w : wants)
        {
            AmbienceAsset playable = null;
            List<AmbienceAsset> rows = own.get(effectKey(w));
            for (AmbienceAsset row : rows == null ? new ArrayList<AmbienceAsset>() : rows)
            {
                if (!new File(row.getFilePath()).isFile())
                {
                    assetDao.deleteById(row.getId());   // nothing to play: it is bought again
                }
                else if (playable == null)
                {
                    playable = row;
                }
            }
            if (playable != null)
            {
                found.put(w, playable);
                continue;
            }
            try
            {
                toBuy.put(w, SoundGenPrompts.build(w.role, w.semanticKey, w.tier, genre));
            }
            catch (IllegalArgumentException e)
            {
                Log.w(TAG, "no prompt for " + w + " - not bought");
                failed++;
            }
        }
        int reused = found.size();
        int generated = 0;
        if (!toBuy.isEmpty())
        {
            String apiKey = trimmedKey();
            if (apiKey.isEmpty())
            {
                throw new PremiumFailureException(PremiumFailure.keyMissing(PROVIDER));
            }
            for (Map.Entry<Want, String> buy : toBuy.entrySet())
            {
                if (projectDeleted(projectId))
                {
                    // Nothing is bought for a deleted project (a call can wait behind others for minutes).
                    Log.i(TAG, "project " + projectId + " was deleted - nothing more is bought for it");
                    failed += toBuy.size() - generated;
                    break;
                }
                if (l != null)
                {
                    l.onBuying(generated, toBuy.size(), buy.getKey());
                }
                found.put(buy.getKey(), buy(projectId, buy.getKey(), buy.getValue(), genre, apiKey));
                generated++;
            }
        }
        return new Outcome(found, generated, reused, failed);
    }

    /** Buys one sound and stores it; its row, or the reason it failed. The temporary MP3 never stays. */
    private AmbienceAsset buy(int projectId, Want w, String prompt, @Nullable String genre, String apiKey)
            throws PremiumFailureException, InterruptedException
    {
        File dir = projectDir(context, projectId);
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            Log.e(TAG, "cannot create " + dir);
            throw new PremiumFailureException(PremiumFailure.oneOff(PROVIDER, 0));
        }
        String effectKey = effectKey(w);
        File mp3 = new File(dir, effectKey.replace(':', '_') + ".mp3");
        try
        {
            download(request(prompt, SoundGenKeys.ROLE_BED.equals(w.role), apiKey), w, mp3);
            float[][] raw;
            try
            {
                raw = decoder.decode(mp3);
            }
            catch (IOException | RuntimeException e)
            {
                Log.w(TAG, "could not decode the clip for " + w + ": " + e);
                raw = null;
            }
            // Judged on the RAW clip, as the on-phone sounds: post-processing reads NaN/Inf as 0 and
            // would lift a near-silent clip by tens of dB into a "sound".
            if (!SoundGenRepository.isUsable(raw))
            {
                Log.w(TAG, "unusable clip (not stereo, NaN/Inf or near-silent) for " + w);
                throw new PremiumFailureException(PremiumFailure.oneOff(PROVIDER, 0));
            }
            float[][] clip = SoundGenRepository.postProcess(w, raw);
            if (clip.length != 2 || clip[0].length == 0)
            {
                Log.w(TAG, "nothing left after post-processing for " + w);
                throw new PremiumFailureException(PremiumFailure.oneOff(PROVIDER, 0));
            }
            return store(projectId, w, effectKey, clip, genre);
        }
        finally
        {
            delete(mp3);
        }
    }

    private Request request(String prompt, boolean bed, String apiKey) throws PremiumFailureException
    {
        HttpUrl base = HttpUrl.parse(baseUrl);
        if (base == null)
        {
            throw new PremiumFailureException(PremiumFailure.oneOff(PROVIDER, 0));
        }
        HttpUrl url = base.newBuilder()
                .addPathSegments("v1/sound-generation")
                .addQueryParameter("output_format", OUTPUT_FORMAT)
                .build();
        ElevenLabsSoundRequest body = new ElevenLabsSoundRequest(prompt, MODEL, bed ? BED_SECONDS : null);
        Request request = PremiumHttp.withKeyHeader(new Request.Builder()
                .url(url)
                .post(RequestBody.create(GSON.toJson(body), JSON)), "xi-api-key", apiKey);
        if (request == null)
        {
            // A key a header cannot carry: nothing is sent, and the key is never reported.
            throw new PremiumFailureException(PremiumFailure.keyRejected(PROVIDER));
        }
        return request;
    }

    /** Sends {@code request} until it succeeds (the 2xx body is then in {@code mp3}) or fails for good. */
    private void download(Request request, Want w, File mp3) throws PremiumFailureException, InterruptedException
    {
        for (int attempt = 1; ; attempt++)
        {
            PremiumFailure f = PremiumHttp.downloadSync(http, PROVIDER, request, mp3);
            if (f == null)
            {
                return;
            }
            if (Thread.currentThread().isInterrupted())
            {
                throw new InterruptedException("interrupted while buying " + w);
            }
            if (f.kind != PremiumFailure.Kind.RETRYABLE || attempt >= MAX_ATTEMPTS)
            {
                Log.w(TAG, w + ": " + f.kind + " (HTTP " + f.httpCode + ") after " + attempt + " attempt(s)");
                throw new PremiumFailureException(f);
            }
            long delaySeconds = SceneAudioOrchestrator.premiumRetryDelaySeconds(f, attempt);
            Log.w(TAG, w + ": HTTP " + f.httpCode + ", retrying in " + delaySeconds + " s (attempt "
                    + (attempt + 1) + "/" + MAX_ATTEMPTS + ")");
            sleeper.sleep(delaySeconds * 1000L);
        }
    }

    /**
     * Writes a post-processed sound's WAV and inserts its row. A failure leaves no new file and no row.
     */
    private AmbienceAsset store(int projectId, Want w, String effectKey, float[][] clip, @Nullable String genre)
            throws PremiumFailureException
    {
        File dir = projectDir(context, projectId);
        File wav = new File(dir, fileName(effectKey));
        File tmp = new File(dir, wav.getName() + ".tmp");
        try
        {
            Sa3Engine.writeWav(tmp, clip, clip[0].length);
            Files.move(tmp.toPath(), wav.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        }
        catch (IOException | RuntimeException e)
        {
            delete(tmp);
            Log.e(TAG, "could not write the sound for " + w, e);
            throw new PremiumFailureException(PremiumFailure.oneOff(PROVIDER, 0));
        }
        AmbienceAsset row = new AmbienceAsset(projectId, effectKey,
                SoundGenKeys.ROLE_BED.equals(w.role) ? CATEGORY_BED : CATEGORY_ONESHOT, w.tier,
                wav.getAbsolutePath(), 0, 0, SOURCE_GENERATED, LICENSE,
                RECIPE + "|genre=" + (genre == null ? "" : genre));
        row.setSemanticKey(w.semanticKey);
        row.setBundleId(BUNDLE_ID);
        try
        {
            row.setId((int) assetDao.insert(row));   // the table's rowid IS its id (INTEGER PRIMARY KEY)
        }
        catch (RuntimeException e)
        {
            // Usually the project was deleted meanwhile (foreign key). A file without a row would
            // never be found, nor cleaned up.
            delete(wav);
            if (projectDeleted(projectId))
            {
                deleteProjectFiles(context, projectId);
            }
            Log.e(TAG, "could not store the row for " + w + " of project " + projectId, e);
            throw new PremiumFailureException(PremiumFailure.oneOff(PROVIDER, 0));
        }
        return row;
    }

    /** The project's row is gone: the user deleted the project. */
    private boolean projectDeleted(int projectId)
    {
        return projectDao.getProjectByIdSync(projectId) == null;
    }

    private String trimmedKey()
    {
        String k = key.get();
        return k == null ? "" : k.trim();
    }

    /** The platform decoder ({@link PcmSupport}): any MP3 as stereo 44.1 kHz floats in [-1, 1). */
    static float[][] decodeMp3(File mp3) throws IOException
    {
        PcmSupport.Pcm pcm = PcmSupport.decode(mp3);
        if (pcm == null)
        {
            throw new IOException("could not decode " + mp3.getName());
        }
        PcmSupport.Pcm stereo = PcmSupport.convert(pcm, Sa3Engine.SR, 2, mp3.getName());
        if (stereo == null)
        {
            throw new IOException("could not convert " + mp3.getName());
        }
        int frames = stereo.samples.length / 2;
        float[][] clip = new float[2][frames];
        for (int i = 0; i < frames; i++)
        {
            clip[0][i] = stereo.samples[2 * i] / 32768f;
            clip[1][i] = stereo.samples[2 * i + 1] / 32768f;
        }
        return clip;
    }
}
