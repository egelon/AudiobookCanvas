package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenAudio;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenKeys;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenPrompts;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.TextBlockWithDataDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.util.CooldownPolicy;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.PhoneThermal;
import com.nimbusbg.audiobookcanvas.util.SoundGenPacing;
import com.nimbusbg.audiobookcanvas.util.SoundGenSupport;
import com.nimbusbg.soundgen.Sa3Engine;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

/**
 * Turns the sounds a scene wants into a book's own GENERATED {@link AmbienceAsset} rows and WAV files,
 * making only what is missing with the on-device generator (Stable Audio 3 small-sfx, {@code :soundgen}).
 *
 * <p><b>One sound per book and cue.</b> A sound is identified by {@code (role, semantic key, tier)}
 * ({@link SoundGenKeys#effectKey}) and shared by every scene of the book that asks for it. Its row
 * and its file together are the cache: a row is reused only while it was made by the current
 * {@link SoundGenKeys#GENERATOR_ID} AND its file is still there.</p>
 *
 * <p><b>What a call may touch.</b> Only this generator's own rows (licence {@code SA3-Generated} and
 * a {@code gen:} effect key; other generators store {@code GENERATED} rows too), and of those only
 * the keys the call wants. A wanted row whose file is gone is deleted and made again. A wanted row
 * from an earlier generator version still plays, so it stays until its replacement is stored, and a
 * batch that fails leaves it alone. Deleting an asset row deletes every scene layer that points at
 * it (CASCADE), which is why nothing is deleted on suspicion.</p>
 *
 * <p><b>Threads.</b> A call that needs nothing generated answers on its caller's thread, reading
 * only: it never queues, so it never stands behind another scene's batch. Everything else runs on
 * ONE static single-thread executor (the engine thread), shared by every instance;
 * {@link #ensureGeneratedSync} blocks its caller on the result. So two scene jobs
 * never generate at once, and the second finds what the first made. Never call
 * {@link #ensureGeneratedSync} from the main thread, from Kitten's engine thread or from
 * {@code CloudLlmRepository}'s thread (the lease waits for work only those threads can do).</p>
 *
 * <p><b>Memory.</b> A batch runs under the {@link BigModelGate} lease, taken only when something has
 * to be generated. Nothing heavy stays loaded between batches: the engine is built per batch and
 * opens and closes each model inside it.</p>
 *
 * <p><b>Heat.</b> No batch starts, and none goes on, while the phone is severely hot
 * ({@link SoundGenPacing}). A call that has something to generate first waits (the safety floor,
 * and the on-device analysis model's cool-down setting while that model is selected), BEFORE it
 * asks for the lease: a waiting generator must not keep the other big models out of memory. It
 * looks again once it has the lease, and gives it back to cool if the phone got hot meanwhile. The
 * running batch looks before every unit of work and pauses there. A call cools for ten minutes at
 * most before its batch, and its batch pauses for ten minutes at most in all (both takes together);
 * after that it goes on, hot or not. So the rule is "pause while severely hot", not "never hotter":
 * the phone can still pass the floor for a short while (the unit in hand runs on, and other work
 * heats it too). The batch runs on fewer threads when another scene job is queued or running as it
 * starts.</p>
 *
 * <p><b>Files.</b> {@code filesDir/ambience_gen/<projectId>/<effect key with ':' as '_'>.wav},
 * 16-bit stereo 44.1 kHz, written to {@code .wav.tmp} and renamed BEFORE the row is inserted, so a
 * row never points at a half-written file.</p>
 */
public final class SoundGenRepository
{
    private static final String TAG = "SoundGenRepository";

    /**
     * Clip lengths that fill a DiT rung exactly: 704 latents for a bed, 48 for a one-shot. A bed is
     * generated much longer than a loop needs, because the model often fades a sound in and lets it
     * die away inside the requested length: only its steady part is looped ({@link #steadyLoop}), and
     * a bed that has none is generated once more with the next seed.
     */
    static final float BED_SECONDS = 65.38f;
    static final float ONESHOT_SECONDS = 4.45f;
    /** Sampler steps (part of {@link SoundGenKeys#GENERATOR_ID}: "steps8"). */
    private static final int STEPS = 8;
    /** How often a call that waits for the phone to cool looks again. */
    private static final long HEAT_RECHECK_MS = 2000;
    /** Block length the one-shot loudness is measured over: 50 ms at 44.1 kHz. */
    private static final int ACTIVE_RMS_FRAME = 2205;
    /** A raw clip quieter than this over its whole length is a failed generation, not a quiet sound. */
    private static final double FAILED_BELOW_DBFS = -70.0;
    /** Takes of a bed: the first, and one more with the next seed when it has no steady part. */
    private static final int BED_TAKES = 2;

    private static final String DIR_NAME = "ambience_gen";
    private static final String SOURCE_GENERATED = "GENERATED";
    private static final String LICENSE = "SA3-Generated";
    private static final String BUNDLE_ID = "generated";
    /** Every effect key this generator stores starts with this ({@link SoundGenKeys#effectKey}). */
    private static final String OWN_KEY_PREFIX = "gen:";
    private static final String CATEGORY_BED = "BED";
    private static final String CATEGORY_ONESHOT = "ONESHOT";

    /** Makes the raw clips of one batch: in order, one {@code [2][frames]} stereo clip per request. */
    public interface ClipEngine
    {
        /** @param threads the engine's worker threads for this batch ({@link SoundGenPacing#threads}) */
        List<float[][]> generate(List<Sa3Engine.Request> reqs, int threads, Sa3Engine.Progress p) throws Exception;
    }

    /**
     * What the wait for a cooler phone reads, and the clock it runs on. A seam: the production one is
     * {@link #phoneHeat}, and a test supplies its own readings and a clock that does not take time.
     */
    public interface Heat
    {
        /** {@code PowerManager.THERMAL_STATUS_*}: 0 none ... 3 severe, 4 critical. */
        int thermalStatus();

        /** Battery temperature in °C, or NaN when unknown. */
        double batteryCelsius();

        /** A clock that only moves forward and is never 0 once a batch has ended. */
        long nowMs();

        /** Waits until the next check. */
        void sleep(long millis) throws InterruptedException;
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

    /**
     * Progress of one call. {@link #onWaiting} and {@link #onCue} are called on the engine thread,
     * {@link #onQueued} on the caller's; none of them may block.
     */
    public interface Listener
    {
        /**
         * The call has something to generate and is about to queue for the engine thread, where it
         * may stand behind another call's batch (and that batch's cooling and lease waits) and hear
         * nothing for minutes. Called once, on the CALLING thread, before it blocks. Never called
         * for a call that only reuses: that one does not queue.
         */
        default void onQueued()
        {
        }

        /**
         * The batch waits: for the phone to cool ({@link BigModelGate.WaitReason#COOLING}; before the
         * batch, and again between two {@link #onCue} calls when a running batch pauses), or for the
         * big-model lease (every other reason). Called again at every re-check.
         */
        void onWaiting(BigModelGate.WaitReason r);

        /**
         * The engine starts a unit of work on {@code current}. The batch runs stage by stage (text for
         * every sound, then diffusion for every sound, then decoding), so {@code done} counts from 0
         * again in each stage. A bed with no steady part is generated once more in a second, smaller
         * batch of the same call: its three stages follow the first batch's, with {@code total} the
         * number of beds taken again.
         *
         * @param done  sounds of this batch already through {@code stage} (the 0-based position of
         *              {@code current})
         * @param total sounds this engine batch generates (the missing ones; in the second batch, the
         *              beds taken again)
         * @param step  DIFFUSION: the 1-based step now starting, of {@code steps}. TEXT and DECODE
         *              report 0 of 0: never divide by {@code steps}
         */
        void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps);
    }

    /** The engine thread. Static: one generator per process, whatever the number of instances. */
    private static final ExecutorService ENGINE_EXECUTOR = Executors.newSingleThreadExecutor();
    private static SoundGenRepository instance;
    /**
     * When the engine last finished a batch, whatever became of it, on the {@link Heat} clock; 0 until
     * one has. Process-wide like the engine thread: the cool-down setting rests the phone from the
     * last batch, whichever scene or book it was for. Written on the engine thread.
     */
    private static volatile long lastBatchEndMs;

    private final Context context;
    private final AmbienceAssetDao assetDao;
    private final TextBlockWithDataDao projectDao;
    private final ClipEngine engine;
    private final BigModelGate.Probe probe;
    private final Heat heat;

    public SoundGenRepository(Context ctx, AudiobookProjectDatabase db, ClipEngine engine, BigModelGate.Probe probe,
                              Heat heat)
    {
        this.context = ctx.getApplicationContext();
        this.assetDao = db.ambienceAssetDao();
        this.projectDao = db.textBlockWithDataDao();
        this.engine = engine;
        this.probe = probe;
        this.heat = heat;
    }

    /** The production instance: the app database, the real engine, the real big-model probe and the phone's heat. */
    public static synchronized SoundGenRepository get(Context ctx)
    {
        if (instance == null)
        {
            Context app = ctx.getApplicationContext();
            instance = new SoundGenRepository(app, AudiobookProjectDatabase.getInstance(app),
                    sa3Engine(app, new SoundGenModelRepository(app)), BigModelGate.defaultProbe(), phoneHeat(app));
        }
        return instance;
    }

    /** The phone's own heat ({@link PhoneThermal}) on the time since boot, with a real sleep. */
    static Heat phoneHeat(Context app)
    {
        return new Heat()
        {
            @Override
            public int thermalStatus()
            {
                return PhoneThermal.status(app);
            }

            @Override
            public double batteryCelsius()
            {
                return PhoneThermal.batteryCelsius(app);
            }

            @Override
            public long nowMs()
            {
                return SystemClock.elapsedRealtime();
            }

            @Override
            public void sleep(long millis) throws InterruptedException
            {
                Thread.sleep(millis);
            }
        };
    }

    /**
     * The real engine: built for one batch and closed after it. A missing model, or a phone that
     * cannot run the generator, fails the batch before anything native is loaded (its sounds count as
     * failed, and the caller falls back to the packs). {@code Sa3Engine} has no gate of its own.
     */
    static ClipEngine sa3Engine(Context app, SoundGenModelRepository models)
    {
        return (reqs, threads, progress) -> {
            File modelDir = models.getModelDir();
            if (modelDir == null)
            {
                throw new IOException("the sound generation model is not installed");
            }
            if (!SoundGenSupport.isDeviceSupported(app))
            {
                throw new IOException("this device cannot run the sound generator");
            }
            try (Sa3Engine sa3 = new Sa3Engine(modelDir, threads, line -> Log.d(TAG, line)))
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

    /** {@link #ensureGeneratedSync(int, Collection, String, BooleanSupplier, Listener)} with no other job busy. */
    public Outcome ensureGeneratedSync(int projectId, Collection<Want> wants, @Nullable String genre,
                                       @Nullable Listener l) throws InterruptedException
    {
        return ensureGeneratedSync(projectId, wants, genre, () -> false, l);
    }

    /**
     * Makes sure every want has a generated sound, generating the missing ones in one engine batch
     * (and a second one for the beds that came out with no steady part, each taken once more),
     * and blocks until that is done (minutes when it generates; up to ten more while it waits for a
     * hot phone to cool before the batch, and up to ten more, in all, paused inside a batch that the
     * phone stays severely hot in; unbounded while it waits for the big-model lease, or behind
     * another call that does any of this).
     *
     * <p>A call whose wants all have a current sound does none of that: it returns them at once, on
     * the calling thread, without the engine thread, the lease or a look at the heat, deleting
     * nothing and telling {@code l} nothing. Only a call that has something to generate queues, and
     * {@code l} hears {@link Listener#onQueued} first.</p>
     *
     * <p>It does not throw for a sound that cannot be made: an engine failure (the model not
     * installed included), a cue without a prompt, unusable output and a failed write all count as
     * {@code failed}, and the caller uses another source for the wants missing from
     * {@code Outcome.assets}.</p>
     *
     * @param wants duplicates are generated once
     * @param genre the book's genre for the prompt, or null; it never keys or invalidates a sound
     * @param anotherJobBusy another scene job than this call's still has work to do (it is queued
     *                       or running, in any phase): the batch then runs on fewer threads
     *                       ({@link SoundGenPacing#threads}). Asked once, on the engine
     *                       thread, when the batch starts (a call can wait for minutes before that);
     *                       it must not block
     * @param l     progress, called on the engine thread ({@link Listener#onQueued} on the calling
     *              one); null for none
     * @throws InterruptedException if the calling thread is interrupted while it waits. Its interrupt
     *                              flag is set again and the engine thread is interrupted for this
     *                              call: a call still queued never runs, a wait for a cooler phone
     *                              or for the lease is abandoned, and a batch inside the engine
     *                              is stopped at its next unit of work (the heat check before each
     *                              one notices the interrupt; a paused batch at once). The native
     *                              code of the unit in hand runs on until then, so a batch caught
     *                              in its last unit comes back whole: what it stored stays, and no
     *                              second take is started.
     *                              The lease is released in every case
     */
    public Outcome ensureGeneratedSync(int projectId, Collection<Want> wants, @Nullable String genre,
                                       BooleanSupplier anotherJobBusy, @Nullable Listener l)
            throws InterruptedException
    {
        final Set<Want> unique = new LinkedHashSet<>(wants);
        // Nothing to make: answered here, on the caller's thread. The engine thread may be another
        // scene's for a long time (its batch, its cooling, its wait for the lease), and a call
        // that only reuses has no business behind it.
        Map<Want, AmbienceAsset> stored = allStored(projectId, unique);
        if (stored != null)
        {
            return new Outcome(stored, 0, stored.size(), 0);
        }
        if (l != null)
        {
            l.onQueued();
        }
        Future<Outcome> result = ENGINE_EXECUTOR.submit(
                () -> ensureOnEngineThread(projectId, unique, genre, anotherJobBusy, l));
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

    /**
     * Engine thread: a call that had something missing when it was asked ({@link #allStored}). It
     * looks again, because the call may have stood behind the batch that made its sounds.
     */
    private Outcome ensureOnEngineThread(int projectId, Set<Want> wants, @Nullable String genre,
                                         BooleanSupplier anotherJobBusy, @Nullable Listener l)
            throws InterruptedException
    {
        Lookup before = lookUp(projectId, wants);
        if (before.missing.isEmpty())
        {
            // Nothing to make: no wait for a cooler phone, no lease, no engine.
            return new Outcome(before.found, 0, before.found.size(), 0);
        }
        try
        {
            try
            {
                // Outside the inner try: when it throws, the lease is not held and must not be released.
                acquireWhenCool(l);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw e;
            }
            try
            {
                // Read again: the wait can be long, and whatever appeared meanwhile is not made twice.
                Lookup now = lookUp(projectId, wants);
                int reused = now.found.size();
                if (projectDeleted(projectId))
                {
                    // Deleted while this call waited (another scene's batch, the lease, a hot
                    // phone: hours at worst). No batch for a book that is gone.
                    Log.i(TAG, "project " + projectId + " was deleted: its sounds are not created");
                    return new Outcome(now.found, 0, reused, now.missing.size());
                }
                int generated = generate(projectId, now, genre, anotherJobBusy, l);
                return new Outcome(now.found, generated, reused, now.missing.size() - generated);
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
     * Engine thread. Takes the lease for a batch that may start now: it waits while the phone is hot
     * (holding nothing: a generator that only cools down must not keep the analysis model or Kitten
     * out of memory), asks for the lease, and looks at the heat again once it has it, because the
     * wait for the lease has no time limit. Severely hot by then, it gives the lease back, cools and
     * asks again. All of it shares ONE ten minutes of cooling ({@link SoundGenPacing#MAX_WAIT_MS}):
     * after that the lease is kept and the batch starts, hot or not.
     *
     * <p>Returns with the lease held. When it throws, the lease is NOT held and must not be released:
     * call it where {@link BigModelGate#acquireGenerator} would be called, before the {@code try}
     * whose {@code finally} releases.</p>
     *
     * @throws InterruptedException the caller gave up; the thread's interrupt flag is left clear
     */
    private void acquireWhenCool(@Nullable Listener l) throws InterruptedException
    {
        long cooledMs = 0;
        for (;;)
        {
            cooledMs = coolDown(l, cooledMs, true);
            BigModelGate.acquireGenerator(probe, l == null ? null : l::onWaiting);
            boolean coolEnough = false;
            try
            {
                int status = heat.thermalStatus();
                long now = heat.nowMs();
                coolEnough = !SoundGenPacing.keepWaiting(SoundGenPacing.FLOOR_ONLY, now, 0, now - cooledMs, status,
                        Double.NaN, Double.NaN);
                if (!coolEnough)
                {
                    Log.i(TAG, "thermal status " + status + " with the lease in hand: giving it back to cool down");
                }
            }
            finally
            {
                if (!coolEnough)
                {
                    BigModelGate.releaseGenerator();   // also when a reading threw: nothing is held then
                }
            }
            if (coolEnough)
            {
                return;
            }
        }
    }

    /**
     * Engine thread. Blocks while {@link SoundGenPacing#keepWaiting} says the phone is too hot,
     * looking again every {@link #HEAT_RECHECK_MS} and telling {@code l}
     * ({@link BigModelGate.WaitReason#COOLING}) at each look. Returns at once, and tells nobody, when
     * there is nothing to wait for.
     *
     * @param alreadyMs      cooling this call has done before under the same ten minutes (before its
     *                       batch, or paused inside it: the two are counted apart): it counts
     *                       against this wait
     * @param betweenBatches true before a batch (no lease held): the rule is the on-device analysis
     *                       model's cool-down setting, when that model is the selected provider, or
     *                       the safety floor. False inside a batch: the safety floor alone
     * @return {@code alreadyMs} plus the time waited here ({@code alreadyMs} itself when it did not wait)
     * @throws InterruptedException the caller gave up; the thread's interrupt flag is left clear
     */
    private long coolDown(@Nullable Listener l, long alreadyMs, boolean betweenBatches) throws InterruptedException
    {
        long entered = heat.nowMs();
        long start = entered - alreadyMs;
        double tempAtStart = betweenBatches ? heat.batteryCelsius() : Double.NaN;
        int firstStatus = -1;
        for (;;)
        {
            if (Thread.interrupted())
            {
                throw new InterruptedException();
            }
            // Read at every look: a changed setting ends a wait.
            CooldownPolicy.Settings setting = betweenBatches ? cooldownSetting() : SoundGenPacing.FLOOR_ONLY;
            int status = heat.thermalStatus();
            long now = heat.nowMs();
            if (!SoundGenPacing.keepWaiting(setting, now, betweenBatches ? lastBatchEndMs : 0, start, status,
                    betweenBatches ? heat.batteryCelsius() : Double.NaN, tempAtStart))
            {
                if (firstStatus >= 0)
                {
                    String waited = (betweenBatches ? "waited " : "paused the batch for ") + (now - entered) / 1000
                            + " s for the phone to cool: thermal status " + firstStatus + " -> " + status;
                    if (status >= SoundGenPacing.SAFETY_THERMAL_STATUS)
                    {
                        Log.w(TAG, waited + "; still hot, going on anyway");
                    }
                    else
                    {
                        Log.i(TAG, waited);
                    }
                }
                // A look that did not wait costs nothing of the ten minutes.
                return firstStatus >= 0 ? now - start : alreadyMs;
            }
            if (firstStatus < 0)
            {
                firstStatus = status;
                Log.i(TAG, (betweenBatches ? "cooling down before creating sounds" : "pausing the batch to cool down")
                        + ": thermal status " + status + ", cool-down setting "
                        + (setting.enabled ? setting.mode.toString() : "off"));
            }
            if (l != null)
            {
                l.onWaiting(BigModelGate.WaitReason.COOLING);
            }
            heat.sleep(HEAT_RECHECK_MS);
        }
    }

    /**
     * The cool-down setting that paces batches: Settings shows its rows only while the on-device
     * analysis model is the selected provider, so only then is it this user's choice. For every other
     * provider the stored (or never touched) value is ignored and the safety floor alone applies.
     */
    private CooldownPolicy.Settings cooldownSetting()
    {
        boolean onDeviceAnalysis =
                LlmProviderPreferences.getProvider(context) == LlmProviderPreferences.Provider.LOCAL;
        return SoundGenPacing.settingFor(onDeviceAnalysis, CooldownPolicy.read(context));
    }

    /**
     * Engine thread, inside the engine's progress callback, lease held: holds the engine at the unit
     * of work it is about to start while the phone is severely hot (the safety floor alone). All the
     * pauses of one call share ONE ten minutes ({@link SoundGenPacing#MAX_WAIT_MS}), over every unit
     * and both takes: a pause per unit would hold a batch of four sounds for hours on a phone that
     * stays severe. Once they are spent the batch goes on without pausing, hot or not.
     *
     * @param pausedMs one element: how long this call's batch has been paused so far (both takes);
     *                 this pause is added to it
     * @throws PauseInterrupted the caller gave up during the pause: the engine is stopped right
     *                          there instead of being left to run on, hot, for nobody
     */
    private void pauseWhileSevere(@Nullable Listener l, long[] pausedMs)
    {
        try
        {
            pausedMs[0] = coolDown(l, pausedMs[0], false);
        }
        catch (InterruptedException e)
        {
            throw new PauseInterrupted();
        }
    }

    /** Carries a caller's interrupt out of the engine's progress callback, which cannot throw it. */
    private static final class PauseInterrupted extends RuntimeException
    {
        PauseInterrupted()
        {
            super("interrupted while the batch was paused to cool down", null, false, false);
        }
    }

    /** What this generator's own rows say about the wanted keys. */
    private static final class Lookup
    {
        /** Wants that have a current sound, with its row. A batch adds what it stores. */
        final Map<Want, AmbienceAsset> found = new LinkedHashMap<>();
        /** Wants that have none. */
        final List<Want> missing = new ArrayList<>();
        /** Missing wants that still have a playable sound of an earlier generator: kept until replaced. */
        final Map<Want, List<AmbienceAsset>> stale = new HashMap<>();
    }

    /** A row this generator made. Other generators store {@code GENERATED} rows of their own. */
    private static boolean isOwn(AmbienceAsset row)
    {
        return LICENSE.equals(row.getLicense()) && row.getEffectKey().startsWith(OWN_KEY_PREFIX);
    }

    /**
     * The caller's thread; reads only. Every want's current sound when ALL of them have one (a row
     * of this generator and of the current {@code GENERATOR_ID} whose file exists: the row
     * {@link #lookUp} would pick), else null. It deletes nothing, takes no lease and reads no heat:
     * the rows {@link #lookUp} clears away (a broken one, a replaced one) stay until a call that has
     * something to generate comes by on the engine thread.
     *
     * <p>Safe beside a running batch: a sound's file is in place before its row is inserted, and a
     * current row with its file is never deleted by a batch.</p>
     */
    @Nullable
    private Map<Want, AmbienceAsset> allStored(int projectId, Set<Want> wants)
    {
        Map<Want, AmbienceAsset> found = new LinkedHashMap<>();
        if (wants.isEmpty())
        {
            return found;
        }
        Map<String, Want> wantedKeys = new HashMap<>();
        for (Want w : wants)
        {
            wantedKeys.put(SoundGenKeys.effectKey(w.role, w.semanticKey, w.tier), w);
        }
        Map<String, AmbienceAsset> current = new HashMap<>();
        for (AmbienceAsset row : assetDao.getForProject(projectId))
        {
            if (isOwn(row) && wantedKeys.containsKey(row.getEffectKey()) && !current.containsKey(row.getEffectKey())
                    && SoundGenKeys.isCurrent(row) && new File(row.getFilePath()).isFile())
            {
                current.put(row.getEffectKey(), row);
            }
        }
        for (Want w : wants)
        {
            AmbienceAsset row = current.get(SoundGenKeys.effectKey(w.role, w.semanticKey, w.tier));
            if (row == null)
            {
                return null;
            }
            found.put(w, row);
        }
        return found;
    }

    /**
     * Sorts the wants into those that have a current sound and those that need one. It looks at this
     * generator's own rows of the WANTED keys only, and deletes only what is certainly useless there:
     * a row whose file is gone, and an out-of-date row whose replacement is already stored.
     */
    private Lookup lookUp(int projectId, Set<Want> wants)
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
        Lookup result = new Lookup();
        for (Want w : wants)
        {
            AmbienceAsset current = null;
            List<AmbienceAsset> stale = new ArrayList<>();
            List<AmbienceAsset> rows = own.get(SoundGenKeys.effectKey(w.role, w.semanticKey, w.tier));
            for (AmbienceAsset row : rows == null ? Collections.<AmbienceAsset>emptyList() : rows)
            {
                if (!new File(row.getFilePath()).isFile())
                {
                    assetDao.deleteById(row.getId());   // nothing to play: broken, whoever's version it is
                }
                else if (!SoundGenKeys.isCurrent(row))
                {
                    stale.add(row);
                }
                else if (current == null)
                {
                    current = row;
                }
            }
            if (current != null)
            {
                result.found.put(w, current);
                dropReplaced(stale, current);
            }
            else
            {
                result.missing.add(w);
                if (!stale.isEmpty())
                {
                    result.stale.put(w, stale);
                }
            }
        }
        return result;
    }

    /**
     * Deletes the out-of-date rows of a key whose {@code replacement} is stored. Their file is usually
     * the replacement's own (same key, same name, already overwritten): only another file is deleted.
     */
    private void dropReplaced(@Nullable List<AmbienceAsset> stale, AmbienceAsset replacement)
    {
        if (stale == null)
        {
            return;
        }
        for (AmbienceAsset old : stale)
        {
            assetDao.deleteById(old.getId());
            if (!old.getFilePath().equals(replacement.getFilePath()))
            {
                delete(new File(old.getFilePath()));
            }
        }
    }

    /**
     * Generates {@code lookup.missing}, with the lease held: one engine batch for all of them, then one
     * more for the beds that came out with no steady part (each once more, with the next seed, on the
     * same threads: a second take belongs to its batch, waits for nothing before it starts, and pauses
     * for heat only within what the first take left of the call's ten minutes). Adds
     * each stored sound to {@code lookup.found}, drops the out-of-date rows it replaces, and returns
     * how many were stored; every other missing want failed (and keeps its out-of-date sound, if it
     * has one).
     */
    private int generate(int projectId, Lookup lookup, @Nullable String genre, BooleanSupplier anotherJobBusy,
                         @Nullable Listener l) throws InterruptedException
    {
        List<Want> batch = new ArrayList<>();
        List<Sa3Engine.Request> requests = new ArrayList<>();
        for (Want w : lookup.missing)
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
        // Now, not when the call was made: it may have waited for minutes since.
        boolean busy = anotherJobBusy.getAsBoolean();
        int threads = SoundGenPacing.threads(busy);
        Log.i(TAG, "creating " + batch.size() + " sound(s) for project " + projectId + " on " + threads
                + " engine threads (" + (busy ? "another scene job is busy" : "no other scene job")
                + "), thermal status " + heat.thermalStatus());
        int generated = 0;
        // The call's, not a take's: the pauses for heat inside both takes share one ten minutes.
        long[] pausedMs = {0};
        for (int take = 1; take <= BED_TAKES && !batch.isEmpty(); take++)
        {
            if (take > 1 && Thread.currentThread().isInterrupted())
            {
                // The native engine mostly runs on through an interrupt, so the first batch can come
                // back whole for a caller that gave up: no second take for that caller.
                throw new InterruptedException("interrupted before take " + take);
            }
            float[][][] raws = runEngine(projectId, batch, requests, threads, pausedMs, l);
            if (raws == null)
            {
                break;   // the engine failed: whatever is not stored yet counts as failed
            }
            List<Want> again = new ArrayList<>();
            List<Sa3Engine.Request> nextSeed = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++)
            {
                // The raw clips are the batch's big memory (a bed is 23 MB of floats, and a scene can
                // want three): each one is let go as soon as its sound is stored.
                float[][] raw = raws[i];
                raws[i] = null;
                Take result = settle(projectId, lookup, batch.get(i), raw, genre, take);
                if (result == Take.STORED)
                {
                    generated++;
                }
                else if (result == Take.UNSTEADY && take < BED_TAKES)
                {
                    Sa3Engine.Request first = requests.get(i);
                    again.add(batch.get(i));
                    nextSeed.add(new Sa3Engine.Request(first.prompt, first.seconds,
                            (first.seed + 1) & Long.MAX_VALUE));   // stays non-negative, like every seed
                }
            }
            batch = again;
            requests = nextSeed;
        }
        return generated;
    }

    /**
     * One engine batch.
     *
     * @param pausedMs the call's time paused for heat so far, see {@link #pauseWhileSevere}
     * @return the raw clip of each request, in order (null where the engine gave none), or null when
     *         the engine failed (logged): none of these sounds was made
     */
    @Nullable
    private float[][][] runEngine(int projectId, List<Want> batch, List<Sa3Engine.Request> requests,
                                  int threads, long[] pausedMs, @Nullable Listener l)
            throws InterruptedException
    {
        List<float[][]> clips;
        try
        {
            clips = engine.generate(requests, threads, (stage, requestIndex, requestCount, step, steps) -> {
                // Before every unit of work (each prompt, each diffusion step, each decode): a batch
                // can take the phone from cool to critical by itself.
                pauseWhileSevere(l, pausedMs);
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
        catch (PauseInterrupted e)
        {
            Thread.currentThread().interrupt();
            throw new InterruptedException(e.getMessage());
        }
        catch (Throwable t)   // incl. OutOfMemoryError / UnsatisfiedLinkError from the native engine
        {
            Log.e(TAG, "sound generation failed for " + batch.size() + " sound(s) of project " + projectId, t);
            return null;
        }
        finally
        {
            lastBatchEndMs = heat.nowMs();   // a failed batch heated the phone too
        }
        float[][][] raws = new float[batch.size()][][];
        for (int i = 0; i < raws.length; i++)
        {
            raws[i] = clips != null && i < clips.size() ? clips.get(i) : null;
        }
        return raws;
    }

    /** What one take of a sound came to. */
    private enum Take
    {
        /** Stored: its file and its row exist. */
        STORED,
        /** A bed with no steady part to loop: worth one more take with another seed. */
        UNSTEADY,
        /** Not a sound, or it could not be stored. */
        FAILED
    }

    /**
     * Judges and post-processes one raw clip and, when it is a sound, stores it: its file, its row,
     * {@code lookup.found}, and only then the out-of-date rows it replaces. Never throws.
     *
     * @param take 1 for a sound's first clip, 2 for a bed generated again
     */
    private Take settle(int projectId, Lookup lookup, Want w, @Nullable float[][] raw, @Nullable String genre,
                        int take)
    {
        AmbienceAsset stored;
        try
        {
            // Judged on the RAW clip: post-processing reads NaN/Inf as 0 and would lift a near-silent
            // failure by tens of dB into a "sound".
            if (!isUsable(raw))
            {
                Log.w(TAG, "unusable output (missing, NaN/Inf or near-silent) for " + w);
                return Take.FAILED;
            }
            float[][] clip = isBed(w)
                    ? steadyLoop(w, raw, take)
                    : SoundGenAudio.normalizeActiveRms(SoundGenAudio.trimTrailingSilence(raw,
                            SoundGenAudio.SILENCE_DB, SoundGenAudio.ONESHOT_FADE_FRAMES),
                            SoundGenAudio.ONESHOT_TARGET_DBFS, SoundGenAudio.PEAK_CEILING_DBFS, ACTIVE_RMS_FRAME);
            if (clip == null)
            {
                return Take.UNSTEADY;   // steadyLoop has logged why
            }
            if (clip[0].length == 0)
            {
                Log.w(TAG, "nothing left after post-processing for " + w);
                return Take.FAILED;
            }
            stored = store(projectId, w, clip, genre);
        }
        catch (Exception e)
        {
            Log.e(TAG, "could not store " + w + " of project " + projectId, e);
            return Take.FAILED;
        }
        lookup.found.put(w, stored);
        dropReplaced(lookup.stale.get(w), stored);   // only now: the new row exists
        return Take.STORED;
    }

    /**
     * Writes a post-processed sound's WAV and inserts its row.
     *
     * @return the stored row
     * @throws IOException      the file could not be written or moved into place (no new file is left,
     *                          and a file already there is untouched)
     * @throws RuntimeException the row could not be inserted, e.g. the project was deleted meanwhile
     *                          (the file is removed again, unless a stored row still plays it; for a
     *                          deleted project its whole folder, which this call re-created)
     */
    private AmbienceAsset store(int projectId, Want w, float[][] clip, @Nullable String genre)
            throws IOException
    {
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
            // ATOMIC_MOVE is one rename that replaces: an out-of-date sound at this path is either still
            // whole or already replaced. Without it the target is deleted first, then renamed onto.
            Files.move(tmp.toPath(), wav.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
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
            if (!isPlayedByAStoredRow(projectId, wav))
            {
                delete(wav);   // a file without a row would never be found, nor cleaned up
            }
            if (projectDeleted(projectId))
            {
                // The usual reason for a failed insert. The delete removed the project's folder,
                // and this batch has just made it again: it goes, with whatever is in it.
                deleteProjectFiles(context, projectId);
            }
            throw e;
        }
        return row;
    }

    /** The project's row is gone: the user deleted the project (its sounds' rows went with it). */
    private boolean projectDeleted(int projectId)
    {
        return projectDao.getProjectByIdSync(projectId) == null;
    }

    /**
     * A raw bed as the loop that is stored: its steady part only, the tail of that folded into its
     * head, at the packs' loudness.
     *
     * @param take 1 or 2 (of {@link #BED_TAKES}), for the log
     * @return the loop, or null when the clip has no steady part long enough to loop
     *         ({@link SoundGenAudio#STEADY_MIN_FRAMES}), or when that part is near-silent (a clip that
     *         is nearly all dead air is level too, and normalizing would lift it into a bed)
     */
    @Nullable
    private static float[][] steadyLoop(Want w, float[][] raw, int take)
    {
        int[] region = SoundGenAudio.steadyRegion(raw, SoundGenAudio.STEADY_BLOCK_FRAMES,
                SoundGenAudio.STEADY_TOLERANCE_DB);
        int frames = region[1] - region[0];
        String kept = String.format(Locale.US, "%s take %d of %d: steady part %.1f s (%.1f-%.1f s of %.1f s)", w,
                take, BED_TAKES, frames / (float) Sa3Engine.SR, region[0] / (float) Sa3Engine.SR,
                region[1] / (float) Sa3Engine.SR, raw[0].length / (float) Sa3Engine.SR);
        String next = take < BED_TAKES ? "; generating it once more with the next seed" : "; failed";
        if (frames < SoundGenAudio.STEADY_MIN_FRAMES)
        {
            Log.w(TAG, "no steady part long enough to loop: " + kept + next);
            return null;
        }
        float[][] clip = SoundGenAudio.crop(raw, region[0], region[1]);
        if (!isUsable(clip))
        {
            Log.w(TAG, "the steady part is near-silent: " + kept + next);
            return null;
        }
        Log.i(TAG, kept);
        if (frames < SoundGenAudio.STEADY_WARN_FRAMES)
        {
            Log.w(TAG, "short loop: " + kept);
        }
        clip = SoundGenAudio.makeLoop(clip, SoundGenAudio.LOOP_CROSSFADE_FRAMES);
        return SoundGenAudio.normalizeRms(clip, SoundGenAudio.BED_TARGET_DBFS, SoundGenAudio.PEAK_CEILING_DBFS);
    }

    /** An out-of-date row of the same key shares its file: that row must keep something to play. */
    private boolean isPlayedByAStoredRow(int projectId, File file)
    {
        String path = file.getAbsolutePath();
        for (AmbienceAsset row : assetDao.getForProject(projectId))
        {
            if (path.equals(row.getFilePath()))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean isBed(Want w)
    {
        return SoundGenKeys.ROLE_BED.equals(w.role);
    }

    /** Tests only: returns when everything queued so far on the engine thread has run. */
    static void drainForTest() throws InterruptedException
    {
        try
        {
            ENGINE_EXECUTOR.submit(() -> { }).get();
        }
        catch (ExecutionException e)
        {
            throw new IllegalStateException(e.getCause());
        }
    }

    /** Tests only: as in a new process, no batch has ended yet. */
    static void resetPacingForTest()
    {
        lastBatchEndMs = 0;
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
