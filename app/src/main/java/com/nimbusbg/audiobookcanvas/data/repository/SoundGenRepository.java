package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenAudio;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenKeys;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenPrompts;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.util.SoundGenSupport;
import com.nimbusbg.soundgen.Sa3Engine;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Turns the sounds a scene wants into a book's own GENERATED {@link AmbienceAsset} rows and WAV files,
 * making only what is missing with the on-device generator (Stable Audio 3 small-sfx, {@code :soundgen}).
 *
 * <p><b>One sound per book and cue.</b> A sound is identified by {@code (role, semantic key, tier)}
 * ({@link SoundGenKeys#effectKey}) and shared by every scene of the book that asks for it. Its row
 * and its file together are the cache: a row counts only while it was made by the current
 * {@link SoundGenKeys#GENERATOR_ID} AND its file is still there. Anything else is deleted (row and
 * file) and made again.</p>
 *
 * <p><b>Threads.</b> Everything runs on ONE static single-thread executor (the engine thread), shared
 * by every instance; {@link #ensureGeneratedSync} blocks its caller on the result. So two scene jobs
 * never generate at once, and the second finds what the first made. Never call
 * {@link #ensureGeneratedSync} from the main thread, from Kitten's engine thread or from
 * {@code CloudLlmRepository}'s thread (the lease waits for work only those threads can do).</p>
 *
 * <p><b>Memory.</b> A batch runs under the {@link BigModelGate} lease, taken only when something has
 * to be generated. Nothing heavy stays loaded between batches: the engine is built per batch and
 * opens and closes each model inside it.</p>
 *
 * <p><b>Files.</b> {@code filesDir/ambience_gen/<projectId>/<effect key with ':' as '_'>.wav},
 * 16-bit stereo 44.1 kHz, written to {@code .wav.tmp} and renamed BEFORE the row is inserted, so a
 * row never points at a half-written file.</p>
 */
public final class SoundGenRepository
{
    private static final String TAG = "SoundGenRepository";

    /** Clip lengths that fill a DiT rung exactly: 416 latents for a bed, 48 for a one-shot. */
    static final float BED_SECONDS = 38.6f;
    static final float ONESHOT_SECONDS = 4.45f;
    /** Engine worker threads, and sampler steps (part of {@link SoundGenKeys#GENERATOR_ID}: "steps8"). */
    private static final int ENGINE_THREADS = 4;
    private static final int STEPS = 8;
    /** Block length the one-shot loudness is measured over: 50 ms at 44.1 kHz. */
    private static final int ACTIVE_RMS_FRAME = 2205;
    /** A raw clip quieter than this over its whole length is a failed generation, not a quiet sound. */
    private static final double FAILED_BELOW_DBFS = -70.0;

    private static final String DIR_NAME = "ambience_gen";
    private static final String SOURCE_GENERATED = "GENERATED";
    private static final String LICENSE = "SA3-Generated";
    private static final String BUNDLE_ID = "generated";
    private static final String CATEGORY_BED = "BED";
    private static final String CATEGORY_ONESHOT = "ONESHOT";

    /** Makes the raw clips of one batch: in order, one {@code [2][frames]} stereo clip per request. */
    public interface ClipEngine
    {
        List<float[][]> generate(List<Sa3Engine.Request> reqs, Sa3Engine.Progress p) throws Exception;
    }

    /** One sound a scene wants. {@code role} is the cue's role LOWER-CASED ("bed" / "oneshot"). */
    public static final class Want
    {
        public final String role;
        public final String semanticKey;
        public final int tier;

        public Want(String role, String semanticKey, int tier)
        {
            this.role = role;
            this.semanticKey = semanticKey;
            this.tier = tier;
        }

        @Override
        public boolean equals(Object o)
        {
            if (this == o)
            {
                return true;
            }
            if (!(o instanceof Want))
            {
                return false;
            }
            Want w = (Want) o;
            return tier == w.tier && Objects.equals(role, w.role) && Objects.equals(semanticKey, w.semanticKey);
        }

        @Override
        public int hashCode()
        {
            return Objects.hash(role, semanticKey, tier);
        }

        @Override
        public String toString()
        {
            return role + ":" + semanticKey + ":" + tier;
        }
    }

    /** What a call found and made. A failed sound is counted in {@code failed} and absent from {@code assets}. */
    public static final class Outcome
    {
        /** The stored row (with its database id) of every want that now has a sound. */
        public final Map<Want, AmbienceAsset> assets;
        public final int generated;
        public final int reused;
        public final int failed;

        Outcome(Map<Want, AmbienceAsset> assets, int generated, int reused, int failed)
        {
            this.assets = Collections.unmodifiableMap(assets);
            this.generated = generated;
            this.reused = reused;
            this.failed = failed;
        }
    }

    /** Progress of one call. Both methods are called on the engine thread and must not block. */
    public interface Listener
    {
        /** The batch waits for the big-model lease; called again at every re-check. */
        void onWaiting(BigModelGate.WaitReason r);

        /**
         * The engine starts a unit of work on {@code current}. The batch runs stage by stage (text for
         * every sound, then diffusion for every sound, then decoding), so {@code done} counts from 0
         * again in each stage.
         *
         * @param done  sounds of this batch already through {@code stage} (the 0-based position of
         *              {@code current})
         * @param total sounds this batch generates (the missing ones only)
         * @param step  DIFFUSION: the 1-based step now starting, of {@code steps}. TEXT and DECODE
         *              report 0 of 0: never divide by {@code steps}
         */
        void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps);
    }

    /** The engine thread. Static: one generator per process, whatever the number of instances. */
    private static final ExecutorService ENGINE_EXECUTOR = Executors.newSingleThreadExecutor();
    private static SoundGenRepository instance;

    private final Context context;
    private final AmbienceAssetDao assetDao;
    private final ClipEngine engine;
    private final BigModelGate.Probe probe;

    public SoundGenRepository(Context ctx, AudiobookProjectDatabase db, ClipEngine engine, BigModelGate.Probe probe)
    {
        this.context = ctx.getApplicationContext();
        this.assetDao = db.ambienceAssetDao();
        this.engine = engine;
        this.probe = probe;
    }

    /** The production instance: the app database, the real engine and the real big-model probe. */
    public static synchronized SoundGenRepository get(Context ctx)
    {
        if (instance == null)
        {
            Context app = ctx.getApplicationContext();
            instance = new SoundGenRepository(app, AudiobookProjectDatabase.getInstance(app),
                    sa3Engine(app, new SoundGenModelRepository(app)), BigModelGate.defaultProbe());
        }
        return instance;
    }

    /**
     * The real engine: built for one batch and closed after it. A missing model, or a phone that
     * cannot run the generator, fails the batch before anything native is loaded (its sounds count as
     * failed, and the caller falls back to the packs). {@code Sa3Engine} has no gate of its own.
     */
    static ClipEngine sa3Engine(Context app, SoundGenModelRepository models)
    {
        return (reqs, progress) -> {
            File modelDir = models.getModelDir();
            if (modelDir == null)
            {
                throw new IOException("the sound generation model is not installed");
            }
            if (!SoundGenSupport.isDeviceSupported(app))
            {
                throw new IOException("this device cannot run the sound generator");
            }
            try (Sa3Engine sa3 = new Sa3Engine(modelDir, ENGINE_THREADS, line -> Log.d(TAG, line)))
            {
                return sa3.generateBatch(reqs, STEPS, progress);
            }
        };
    }

    /**
     * Frees whatever the generator keeps loaded, before the model files are deleted. A no-op today:
     * nothing is resident between batches. It exists so model deletion has its one call site.
     */
    public static void unloadBlocking()
    {
    }

    // ---- files ---------------------------------------------------------------------------

    /** Where a project's generated sounds live. */
    static File projectDir(Context ctx, int projectId)
    {
        return new File(new File(ctx.getFilesDir(), DIR_NAME), String.valueOf(projectId));
    }

    /** {@code gen:bed:desert:3} → {@code gen_bed_desert_3.wav} (a colon is not legal in every file name). */
    static String fileName(String effectKey)
    {
        return effectKey.replace(':', '_') + ".wav";
    }

    /** Removes a deleted project's generated sounds (its rows go with the project, by CASCADE). */
    static void deleteProjectFiles(Context ctx, int projectId)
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

    // ---- generation ----------------------------------------------------------------------

    /**
     * Makes sure every want has a generated sound, generating the missing ones in one engine batch,
     * and blocks until that is done (minutes when it generates; unbounded while it waits for the
     * big-model lease).
     *
     * <p>It does not throw for a sound that cannot be made: an engine failure (the model not
     * installed included), a cue without a prompt, unusable output and a failed write all count as
     * {@code failed}, and the caller uses another source for the wants missing from
     * {@code Outcome.assets}.</p>
     *
     * @param wants duplicates are generated once
     * @param genre the book's genre for the prompt, or null; it never keys or invalidates a sound
     * @param l     progress, called on the engine thread; null for none
     * @throws InterruptedException if the calling thread is interrupted while it waits. Its interrupt
     *                              flag is set again and the engine thread is interrupted for this
     *                              call: a call still queued never runs, a wait for the lease is
     *                              abandoned, and a batch already inside the engine ends as soon as
     *                              the engine notices (the real engine is native code and mostly
     *                              runs on; what it stored stays). The lease is released in every case
     */
    public Outcome ensureGeneratedSync(int projectId, Collection<Want> wants, @Nullable String genre,
                                       @Nullable Listener l) throws InterruptedException
    {
        final Set<Want> unique = new LinkedHashSet<>(wants);
        Future<Outcome> result = ENGINE_EXECUTOR.submit(() -> ensureOnEngineThread(projectId, unique, genre, l));
        try
        {
            return result.get();
        }
        catch (InterruptedException e)
        {
            result.cancel(true);   // interrupts the engine thread if this call is the one running
            Thread.currentThread().interrupt();
            throw e;
        }
        catch (ExecutionException e)
        {
            Throwable cause = e.getCause();
            if (cause instanceof InterruptedException)
            {
                throw (InterruptedException) cause;
            }
            if (cause instanceof RuntimeException)
            {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error)
            {
                throw (Error) cause;
            }
            throw new IllegalStateException(cause);
        }
    }

    /** Engine thread. */
    private Outcome ensureOnEngineThread(int projectId, Set<Want> wants, @Nullable String genre,
                                         @Nullable Listener l) throws InterruptedException
    {
        Map<Want, AmbienceAsset> assets = new LinkedHashMap<>();
        if (missingAfterReuse(projectId, wants, assets).isEmpty())
        {
            return new Outcome(assets, 0, assets.size(), 0);   // nothing to make: no lease, no engine
        }
        try
        {
            try
            {
                // Outside the inner try: when it throws, the lease is not held and must not be released.
                BigModelGate.acquireGenerator(probe, l == null ? null : l::onWaiting);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw e;
            }
            try
            {
                // Read again: the wait can be long, and whatever appeared meanwhile is not made twice.
                assets.clear();
                List<Want> missing = missingAfterReuse(projectId, wants, assets);
                int reused = assets.size();
                int generated = generate(projectId, missing, genre, l, assets);
                return new Outcome(assets, generated, reused, missing.size() - generated);
            }
            finally
            {
                BigModelGate.releaseGenerator();
            }
        }
        finally
        {
            SoundGenActivity.idle();   // whatever the listener showed for this batch is over
        }
    }

    /**
     * Drops the project's stale generated sounds (row and file), puts the row of every want that has
     * a usable sound into {@code found}, and returns the wants that have none.
     */
    private List<Want> missingAfterReuse(int projectId, Set<Want> wants, Map<Want, AmbienceAsset> found)
    {
        Map<String, AmbienceAsset> byKey = new HashMap<>();
        for (AmbienceAsset row : assetDao.getForProject(projectId))
        {
            if (!SOURCE_GENERATED.equals(row.getSource()))
            {
                continue;
            }
            File file = new File(row.getFilePath());
            boolean usable = SoundGenKeys.isCurrent(row) && file.isFile();
            if (usable && !byKey.containsKey(row.getEffectKey()))
            {
                byKey.put(row.getEffectKey(), row);
            }
            else
            {
                assetDao.deleteById(row.getId());
                if (!usable)
                {
                    delete(file);   // a second row for a kept key shares the kept row's file: leave it
                }
            }
        }
        List<Want> missing = new ArrayList<>();
        for (Want w : wants)
        {
            AmbienceAsset row = byKey.get(SoundGenKeys.effectKey(w.role, w.semanticKey, w.tier));
            if (row != null)
            {
                found.put(w, row);
            }
            else
            {
                missing.add(w);
            }
        }
        return missing;
    }

    /**
     * One engine batch for {@code missing}, with the lease held. Adds each stored sound to
     * {@code assets} and returns how many there are; every other want of {@code missing} failed.
     */
    private int generate(int projectId, List<Want> missing, @Nullable String genre, @Nullable Listener l,
                         Map<Want, AmbienceAsset> assets) throws InterruptedException
    {
        final List<Want> batch = new ArrayList<>();
        List<Sa3Engine.Request> requests = new ArrayList<>();
        for (Want w : missing)
        {
            try
            {
                String prompt = SoundGenPrompts.build(w.role, w.semanticKey, w.tier, genre);
                String effectKey = SoundGenKeys.effectKey(w.role, w.semanticKey, w.tier);
                requests.add(new Sa3Engine.Request(prompt, isBed(w) ? BED_SECONDS : ONESHOT_SECONDS,
                        SoundGenKeys.seed(projectId, effectKey)));
                batch.add(w);
            }
            catch (IllegalArgumentException e)
            {
                Log.w(TAG, "no prompt for " + w + ": " + e.getMessage());   // a prompt is never guessed
            }
        }
        if (batch.isEmpty())
        {
            return 0;
        }
        List<float[][]> clips;
        try
        {
            clips = engine.generate(requests, (stage, requestIndex, requestCount, step, steps) -> {
                if (l != null && requestIndex >= 0 && requestIndex < batch.size())
                {
                    l.onCue(requestIndex, batch.size(), batch.get(requestIndex), stage, step, steps);
                }
            });
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw e;
        }
        catch (Throwable t)   // incl. OutOfMemoryError / UnsatisfiedLinkError from the native engine
        {
            Log.e(TAG, "sound generation failed for " + batch.size() + " sound(s) of project " + projectId, t);
            return 0;
        }
        int generated = 0;
        for (int i = 0; i < batch.size(); i++)
        {
            Want w = batch.get(i);
            float[][] raw = clips != null && i < clips.size() ? clips.get(i) : null;
            AmbienceAsset stored = null;
            try
            {
                stored = store(projectId, w, raw, genre);
            }
            catch (Exception e)
            {
                Log.e(TAG, "could not store " + w + " of project " + projectId, e);
            }
            if (stored != null)
            {
                assets.put(w, stored);
                generated++;
            }
        }
        return generated;
    }

    /**
     * Post-processes one raw clip, writes its WAV and inserts its row.
     *
     * @return the stored row, or null when the clip is not a usable sound (nothing is written)
     * @throws IOException      the file could not be written or moved into place (nothing is left)
     * @throws RuntimeException the row could not be inserted, e.g. the project was deleted meanwhile
     *                          (the file is removed again)
     */
    @Nullable
    private AmbienceAsset store(int projectId, Want w, @Nullable float[][] raw, @Nullable String genre)
            throws IOException
    {
        // Judged on the RAW clip: post-processing reads NaN/Inf as 0 and would lift a near-silent
        // failure by tens of dB into a "sound".
        if (!isUsable(raw))
        {
            Log.w(TAG, "unusable output (missing, NaN/Inf or near-silent) for " + w);
            return null;
        }
        float[][] clip = isBed(w)
                ? SoundGenAudio.normalizeRms(SoundGenAudio.makeLoop(raw, SoundGenAudio.LOOP_CROSSFADE_FRAMES),
                        SoundGenAudio.BED_TARGET_DBFS, SoundGenAudio.PEAK_CEILING_DBFS)
                : SoundGenAudio.normalizeActiveRms(SoundGenAudio.trimTrailingSilence(raw, SoundGenAudio.SILENCE_DB,
                        SoundGenAudio.ONESHOT_FADE_FRAMES),
                        SoundGenAudio.ONESHOT_TARGET_DBFS, SoundGenAudio.PEAK_CEILING_DBFS, ACTIVE_RMS_FRAME);
        if (clip[0].length == 0)
        {
            Log.w(TAG, "nothing left after post-processing for " + w);
            return null;
        }

        String effectKey = SoundGenKeys.effectKey(w.role, w.semanticKey, w.tier);
        File dir = projectDir(context, projectId);
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            throw new IOException("cannot create " + dir);
        }
        File wav = new File(dir, fileName(effectKey));
        File tmp = new File(dir, wav.getName() + ".tmp");
        try
        {
            Sa3Engine.writeWav(tmp, clip, clip[0].length);
            if (wav.exists() && !wav.delete() || !tmp.renameTo(wav))
            {
                throw new IOException("could not move " + tmp.getName() + " into place");
            }
        }
        catch (IOException | RuntimeException e)
        {
            delete(tmp);
            throw e;
        }

        AmbienceAsset row = new AmbienceAsset(projectId, effectKey, isBed(w) ? CATEGORY_BED : CATEGORY_ONESHOT,
                w.tier, wav.getAbsolutePath(), 0, 0, SOURCE_GENERATED, LICENSE, SoundGenKeys.provenance(genre));
        row.setSemanticKey(w.semanticKey);
        row.setBundleId(BUNDLE_ID);
        try
        {
            row.setId((int) assetDao.insert(row));   // the table's rowid IS its id (INTEGER PRIMARY KEY)
        }
        catch (RuntimeException e)
        {
            delete(wav);   // a file without a row would never be found, nor cleaned up
            throw e;
        }
        return row;
    }

    private static boolean isBed(Want w)
    {
        return SoundGenKeys.ROLE_BED.equals(w.role);
    }

    /** A raw clip is usable when it is stereo, not empty, all finite and not near-silent as a whole. */
    static boolean isUsable(@Nullable float[][] raw)
    {
        if (raw == null || raw.length != 2 || raw[0] == null || raw[1] == null
                || raw[0].length == 0 || raw[0].length != raw[1].length)
        {
            return false;
        }
        double sum = 0;
        for (float[] channel : raw)
        {
            for (float v : channel)
            {
                if (Float.isNaN(v) || Float.isInfinite(v))
                {
                    return false;
                }
                sum += (double) v * v;
            }
        }
        double rms = Math.sqrt(sum / (2.0 * raw[0].length));
        return rms >= Math.pow(10.0, FAILED_BELOW_DBFS / 20.0);
    }
}
