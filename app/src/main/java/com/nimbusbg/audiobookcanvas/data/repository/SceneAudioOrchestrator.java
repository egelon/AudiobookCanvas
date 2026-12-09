package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.analysis.AnchorClock;
import com.nimbusbg.audiobookcanvas.data.analysis.BedSegmentPlanner;
import com.nimbusbg.audiobookcanvas.data.analysis.CueTiming;
import com.nimbusbg.audiobookcanvas.data.analysis.PauseFinder;
import com.nimbusbg.audiobookcanvas.data.analysis.SceneTranslationParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeInputBuilder;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.TranslationLine;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.ElevenLabsVoices;
import com.nimbusbg.audiobookcanvas.util.GenerationPreferences;
import com.nimbusbg.audiobookcanvas.util.PerformanceTags;
import com.nimbusbg.audiobookcanvas.util.PremiumFailureText;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SonioxVoices;
import com.nimbusbg.audiobookcanvas.util.SoundGenPolicy;
import com.nimbusbg.audiobookcanvas.util.SoundGenSupport;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.TranslationPreferences;
import com.nimbusbg.audiobookcanvas.util.BgTtsVoices;
import com.nimbusbg.audiobookcanvas.util.KittenVoices;
import com.nimbusbg.audiobookcanvas.util.SupertonicVoices;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.Call;
import okhttp3.Response;

/**
 * The per-scene audio job chain (Phase 4 of the 2026-07-04 scene-anchored plan):
 * <b>make the scene's sounds ready → synthesize missing clips → render the scene's ambience →
 * bake the page → publish</b>.
 *
 * <p>A process-wide singleton with a SMALL job pool ({@link #SCENE_JOB_PARALLELISM}):
 * several scenes' network-bound synthesis overlaps, while every ambience render + bake
 * serializes on one lock (MediaCodec is the scarce resource). OpenAI TTS concurrency is
 * globally bounded by a fair semaphore ({@link #MAX_CONCURRENT_TTS} in-flight requests
 * across ALL jobs) and 429/5xx responses retry with Retry-After/exponential backoff —
 * the rate-limit guard that makes parallel generation safe. Both drivers share this
 * queue — the processing pass (auto-generate on scene readiness,
 * {@code GenerationPreferences}) and the review screen's manual button — and the
 * pending-set dedup means a scene can never run twice concurrently. What each running
 * scene is doing (0..1 progress, phase, a caption, whether it waits) is observable via
 * {@link #getSceneStatus} (the scene list's rows: pill, bar and caption);
 * {@link #getSceneProgress} is its progress alone.</p>
 *
 * <p><b>Sounds (soundscape on):</b> each job settles its sound source ONCE
 * ({@link #resolveUseGeneration}): on-device generation when the user chose it, the phone
 * can run it and the model is installed; ElevenLabs when the user chose it; else the pre-made
 * packs. After the page short-circuit and before the clip GC it generates or buys whatever the
 * book does not have yet (blocking) and writes the scene's layers again for that source
 * ({@link SceneSoundSource}) — layers are derived data, so every job re-resolves its own.
 * Generation never costs the page: nothing generated at all means packs for this scene.
 * ElevenLabs never falls back: no validated key, or a sound that could not be bought, is a
 * premium failure of the job (no page, the error stored, an account-level one pauses ElevenLabs).</p>
 *
 * <p><b>Premium cloud voices (Soniox, ElevenLabs) never fall back.</b> Each provider has its OWN
 * budget ({@link #PREMIUM_CONCURRENCY} in flight, up to {@link #PREMIUM_MAX_ATTEMPTS} attempts per
 * line). A job with lines to voice and no validated key sends nothing; an account-level failure
 * (rejected key, no credits, a missing permission) stops the job's sending; and ANY failure, or
 * any line still without a clip, means no page and an error naming the provider
 * ({@link JobFailure}, {@link #onPremiumFailure}). Clips already voiced stay cached. The failed
 * scene stores that error ({@code scene.last_error}, cleared when its page is published), and an
 * account-level failure PAUSES the provider for the automatic path ({@link PremiumKeys#setPaused}):
 * {@link #enqueueReadyScenes} queues nothing, and an automatic job already queued sends nothing,
 * while a job would need a provider that is paused or has no validated key ({@link #providersNeeded},
 * {@link #autoBlockedBy}), and the book is remembered for that provider
 * ({@link PremiumKeys#addBlockedProject}). The pause ends with a manual Generate
 * ({@code enqueueScene(force=true)}) or a VALID verdict for the stored key
 * ({@link #resumeAfterPauseCleared} then queues the books with a failed scene and the books held
 * back for that provider); a key edit ends it too but resumes nothing until its key is validated.
 * An ElevenLabs sound forgotten while a job uses it fails that job ONE_OFF, no page
 * ({@link SceneSoundSource#writeElevenLabsLayers}).</p>
 *
 * <p><b>Clips are content-addressed</b> ({@link AudioFileNames#clipFileName}): the name
 * is a digest of voiceMode|voice|lang|text|instructions — text/instructions exactly as the
 * engine receives them ({@link #renderFor}) — so every stale-making change simply
 * stops matching and no coupled purge is needed. {@link #gcOrphanClips} sweeps the
 * audiobook folder before each job ({@link LineClipSweeper}): content-keyed clips no
 * current line of ANY project produces (the folder is shared by every project imported
 * under the same audiobook name), ALL legacy {@code textBlock_*_Line_*.mp3} clips, and the
 * obsolete {@code .voice_mode} marker are deleted.</p>
 *
 * <p><b>Narrator POV redirect:</b> in a first-person scene ({@code pov_character_name}
 * set) the Narrator's lines resolve to the POV character's voice — a dynamic redirect,
 * never a copy, so changing that character's voice re-keys narration automatically.</p>
 *
 * <p><b>Page == scene:</b> the bake output is {@code <projectId>_scene_<sceneId>.mp3}
 * (derived, never stored). The ambience bus is exactly this scene's resolved layers over
 * one page-length window with closed edges — {@link BedSegmentPlanner} fades in/out at
 * the page boundaries (the cross-scene crossfade deferral is recorded in
 * {@code future-edits.md}).</p>
 *
 * <p><b>A deleted project:</b> the delete does not cancel its jobs. A job asks for its
 * project's row before each step that would write for it, and once more as its last step,
 * where it removes whatever it wrote for a project that is gone
 * ({@link #removeLeftoversOfDeletedProject}): a deleted project's jobs publish nothing and
 * leave nothing ({@code SceneJobOfDeletedProjectTest}).</p>
 *
 * <p><b>Translation (Phase 6, amendment D) lives here and nowhere else:</b> each job
 * captures the ACTIVE language ONCE ({@link #activeLang()} — null when translation is
 * off). When active and the scene isn't fully translated yet, the job's first step is
 * ONE blocking {@code translateScene} call whose result is ALL-OR-NOTHING: an
 * incomplete/failed/timed-out translation aborts the job with an error and persists
 * NOTHING (the auto path naturally retries on the next chunk). Spoken text then
 * resolves to the translation rows, the clip key's lang/text components become the
 * active language + translated text, and the page bakes to the lang-suffixed name
 * ({@link AudioFileNames#scenePageFileName(int, int, String)}) — original and
 * translated pages coexist, and the GC live set keeps EVERY supported language's
 * clips warm so switching back is free.</p>
 */
public class SceneAudioOrchestrator
{
    private static final String TAG = "SceneAudioOrchestrator";
    private static final String NARRATOR = "Narrator";
    private static final long PER_LINE_TIMEOUT_SECONDS = 60;
    private static final long MAX_JOB_TIMEOUT_SECONDS = 30 * 60;
    /**
     * Synthesis gives up only after this long with NO line starting or finishing in
     * ANY job. Measured from the last activity, never from when a job was queued: with
     * a slow on-device engine the second parallel job's lines legitimately wait behind
     * the first job's, and that waiting is progress, not a stall. Comfortably above the
     * longest legitimate quiet gap (<=60s permit wait, <=60s retry backoff).
     */
    private static final long SYNTHESIS_STALL_TIMEOUT_SECONDS = 5 * 60;
    /** Scene jobs allowed to run concurrently (synthesis overlaps; bakes serialize). */
    private static final int SCENE_JOB_PARALLELISM = 2;
    /** Global in-flight OpenAI TTS request budget, shared by ALL scene jobs. */
    private static final int MAX_CONCURRENT_TTS = 4;
    /** Max attempts per line for rate-limited/transient TTS responses (429/5xx). */
    private static final int MAX_TTS_ATTEMPTS = 3;
    /**
     * In-flight requests per premium provider (Soniox, ElevenLabs), each provider on its OWN fair
     * semaphore: ElevenLabs allows 2 concurrent requests on Free and 3 on Starter.
     */
    static final int PREMIUM_CONCURRENCY = 2;
    /**
     * Attempts per line for a premium RETRYABLE failure (429/408/5xx, no answer). More room than
     * OpenAI's: a 429 at the cap fails the whole scene.
     */
    static final int PREMIUM_MAX_ATTEMPTS = 5;
    /** Generous wait for the per-scene translation completion (a gpt-6.2-sol reasoning call). */
    private static final long TRANSLATION_TIMEOUT_SECONDS = 240;
    /**
     * Every supported translation target — the GC live set keeps ALL of these
     * languages' clips warm (plus the original), so toggling translation or switching
     * language never loses warm clips ("switching back is free").
     */
    static final String[] TRANSLATION_TARGET_LANGS = {
            TranslationPreferences.LANGUAGE_BULGARIAN,
            TranslationPreferences.LANGUAGE_FRENCH
    };

    private static volatile SceneAudioOrchestrator instance;

    private final Application application;
    private final AudiobookProjectDatabase database;
    private final MediaStorageRepository mediaStorageRepository;
    private final PageBaker pageBakeRepository;
    private final MusicExport musicExport;
    private final ProjectAudioCleanup.PublicMusic publicMusic;
    private final AmbienceLibraryRepository ambienceLibraryRepository;
    private final AmbienceRenderRepository ambienceRenderRepository;
    private final SoundscapeResolutionRepository soundscapeResolutionRepository;
    private final BookSourceRepository bookSourceRepository;
    private final GptApiRepository gptApiRepository;
    private final TtsRepository ttsRepository;
    private final LocalTtsRepository localTtsRepository;
    private final KittenTtsRepository kittenTtsRepository;
    private final BgTtsRepository bgTtsRepository;
    private final TranslationRepository translationRepository;
    private final SoundGenModelRepository soundGenModelRepository;
    private final SceneSoundSource sceneSoundSource;
    /** The premium cloud voice engines, by mode (SONIOX, ELEVENLABS). */
    private final Map<VoiceMode, PremiumVoiceEngine> premiumEngines;

    /**
     * Scene jobs run on a small pool so several scenes' SYNTHESIS overlaps (the win is
     * network-bound); renders/bakes still serialize on {@link #bakeLock} (MediaCodec
     * instances are the scarce resource, and this also keeps the soundscape-resolution
     * self-heal race-free). Total OpenAI TTS concurrency stays bounded by
     * {@link #ttsPermits} no matter how many jobs are in flight.
     */
    private final ExecutorService jobExecutor = Executors.newFixedThreadPool(SCENE_JOB_PARALLELISM);
    /** Delayed re-dispatch of rate-limited TTS requests (429/5xx backoff). */
    private final java.util.concurrent.ScheduledExecutorService retryScheduler =
            Executors.newScheduledThreadPool(1);
    /**
     * Runs {@link #resumeAfterPauseCleared}'s DB reads and queueing off the caller's thread, and off
     * {@link #jobExecutor} (it would wait behind the running jobs) and {@link #retryScheduler}.
     */
    private final ExecutorService resumeExecutor = Executors.newSingleThreadExecutor();
    /**
     * The global TTS budget: acquired (blocking, on a job thread) before every OpenAI
     * TTS dispatch and released when its terminal callback lands, so at most
     * {@link #MAX_CONCURRENT_TTS} requests are in flight process-wide — the rate-limit
     * guard for parallel scene generation.
     */
    private final java.util.concurrent.Semaphore ttsPermits =
            new java.util.concurrent.Semaphore(MAX_CONCURRENT_TTS, true);
    /**
     * The premium budgets: each provider's OWN fair semaphore of {@link #PREMIUM_CONCURRENCY}
     * permits across ALL jobs (never {@link #ttsPermits}), same acquire/release rule.
     */
    private final Map<VoiceMode, java.util.concurrent.Semaphore> premiumPermits = premiumBudgets();
    /** Last time any line started, finished, or was dispatched/retried (elapsedRealtime). */
    private final AtomicLong lastSynthesisActivity = new AtomicLong(SystemClock.elapsedRealtime());
    /**
     * Jobs inside their sound step right now (generating, or waiting for the generator: for the
     * analysis model, for a voice engine, or queued behind another job's batch, which reports
     * nothing). While there is one, no job's synthesis counts as stalled: a voice engine that had
     * to leave memory for the generator finishes no line until the batch is over.
     */
    private final AtomicInteger soundJobs = new AtomicInteger(0);
    /** Serializes ambience render + page bake across the job pool. */
    private final Object bakeLock = new Object();
    /**
     * Scene ids queued or running — a second enqueue of the same scene is a no-op. Also what the
     * sound generator's thread rule reads ({@link #anotherJobBusy}): a job is in here for as long
     * as it has work left.
     */
    private final Set<Integer> pending = new HashSet<>();
    /** Mirrors {@code pending}: jobStarted where an id is added, jobFinished where removed. */
    private final IdleNotifier idleNotifier = new IdleNotifier();
    /**
     * Scene id -> the number its row shows in the scene list, for each RUNNING job: looked up once
     * as the job starts and dropped when it ends. For {@link #sceneNumberOf}.
     */
    private final Map<Integer, Integer> runningSceneNumbers = new ConcurrentHashMap<>();
    /** A Kitten engine release is already waiting for the queue to go idle. */
    private final AtomicBoolean kittenReleaseScheduled = new AtomicBoolean(false);
    /** A Bulgarian engine release is already waiting for the queue to go idle. */
    private final AtomicBoolean bgReleaseScheduled = new AtomicBoolean(false);
    /**
     * What each ACTIVELY-RUNNING job is doing (not merely queued — with a small job pool
     * a queue entry can wait minutes, and an indicator that long reads as stuck). Guarded
     * by its own monitor, and written from job threads AND the sound generator's engine
     * thread. The two LiveDatas below are posted together from it, under that monitor, as
     * snapshots throttled to whole-percent steps and changes of what the row says
     * ({@link #statusChanged}), so the scene list isn't re-bound per encode chunk.
     */
    private final Map<Integer, SceneStatus> runningStatus = new HashMap<>();
    private final androidx.lifecycle.MutableLiveData<Map<Integer, SceneStatus>> sceneStatus =
            new androidx.lifecycle.MutableLiveData<>(new HashMap<>());
    /** The fractions of {@link #runningStatus}, for {@link #getSceneProgress}. */
    private final androidx.lifecycle.MutableLiveData<Map<Integer, Double>> sceneProgress =
            new androidx.lifecycle.MutableLiveData<>(new HashMap<>());

    /** The stretch of a scene job a {@link SceneStatus} belongs to, in the order they run. */
    public enum Phase { SOUNDS, VOICES, MIXING }

    /** Immutable: what one running scene job is doing right now. */
    public static final class SceneStatus
    {
        /** 0..1 of the whole job ({@link #jobProgress}). */
        public final double fraction;
        public final Phase phase;
        /** What to say under the scene's bar, already worded; null when there is nothing to say yet. */
        @Nullable
        public final String caption;
        /** The job waits for something else to finish first: the bar has nothing to count. */
        public final boolean waiting;

        public SceneStatus(double fraction, Phase phase, @Nullable String caption, boolean waiting)
        {
            this.fraction = fraction;
            this.phase = phase;
            this.caption = caption;
            this.waiting = waiting;
        }
    }

    /**
     * Progress/result callbacks. Every method may be called on a background thread:
     * the job thread, or for progress also the sound generator's engine thread.
     */
    public interface SceneAudioListener
    {
        void onProgress(double fraction);

        void onEnd(File pageFile);

        void onError(String message);
    }

    /**
     * The page bake as a job uses it (production: {@link PageBakeRepository}). A seam: the bake
     * is {@code MediaCodec}, which does not run in a JVM test of the job chain.
     */
    interface PageBaker
    {
        /** {@link PageBakeRepository#getDurationUs}. */
        long getDurationUs(File file);

        /** {@link PageBakeRepository#bakePage}: synchronous, exactly one of {@code onEnd}/{@code onError}. */
        void bakePage(List<File> lineClips, @Nullable File ambienceWav, File outputFile,
                      MixingProcessListener listener);
    }

    /**
     * The export of a baked page to the public Music folder (production:
     * {@link MediaStorageRepository#moveFileToMusicDirectory}, which removes the file it was
     * given once the copy is written).
     */
    interface MusicExport
    {
        void moveFileToMusicDirectory(File bakedFile, String musicRelPath) throws IOException;
    }

    /**
     * A premium cloud voice engine as a job uses it (production: {@link SonioxTtsRepository} /
     * {@link ElevenLabsTtsRepository}). Exactly one {@link CloudTtsListener} call per request, on
     * any thread (the caller's own when nothing was sent).
     */
    interface PremiumVoiceEngine
    {
        void synthesize(String text, String voiceId, String lang, File out, CloudTtsListener l);
    }

    /**
     * Over a given database, bake and public Music collection (the job-chain tests:
     * in-memory and fakes; production goes through {@link #getInstance}). The premium voice
     * engines are the real repositories.
     */
    SceneAudioOrchestrator(Application application, AudiobookProjectDatabase database,
                           PageBaker pageBaker, MusicExport musicExport,
                           ProjectAudioCleanup.PublicMusic publicMusic)
    {
        this(application, database, pageBaker, musicExport, publicMusic,
                productionPremiumEngines(application));
    }

    /** As above, with the premium voice engines of the test's choosing (keyed by mode). */
    SceneAudioOrchestrator(Application application, AudiobookProjectDatabase database,
                           PageBaker pageBaker, MusicExport musicExport,
                           ProjectAudioCleanup.PublicMusic publicMusic,
                           Map<VoiceMode, PremiumVoiceEngine> premiumEngines)
    {
        this.premiumEngines = new EnumMap<>(VoiceMode.class);
        this.premiumEngines.putAll(premiumEngines);
        this.application = application;
        this.database = database;
        this.mediaStorageRepository = new MediaStorageRepository(application);
        this.pageBakeRepository = pageBaker;
        this.musicExport = musicExport;
        this.publicMusic = publicMusic;
        this.ambienceLibraryRepository = new AmbienceLibraryRepository(application);
        this.ambienceRenderRepository = new AmbienceRenderRepository(application);
        this.soundscapeResolutionRepository = new SoundscapeResolutionRepository(application);
        this.bookSourceRepository = new BookSourceRepository(application);
        this.gptApiRepository = new GptApiRepository(application);
        this.ttsRepository = new TtsRepository(application);
        this.localTtsRepository = new LocalTtsRepository(application);
        this.kittenTtsRepository = new KittenTtsRepository(application);
        this.bgTtsRepository = new BgTtsRepository(application);
        this.translationRepository = new TranslationRepository(database);
        this.soundGenModelRepository = new SoundGenModelRepository(application);
        this.sceneSoundSource = new SceneSoundSource(application, database,
                () -> SoundGenRepository.get(application), this::anotherJobRunning);
    }

    private static Map<VoiceMode, java.util.concurrent.Semaphore> premiumBudgets()
    {
        Map<VoiceMode, java.util.concurrent.Semaphore> budgets = new EnumMap<>(VoiceMode.class);
        budgets.put(VoiceMode.SONIOX, new java.util.concurrent.Semaphore(PREMIUM_CONCURRENCY, true));
        budgets.put(VoiceMode.ELEVENLABS, new java.util.concurrent.Semaphore(PREMIUM_CONCURRENCY, true));
        return budgets;
    }

    /** The real premium engines: each mode's own repository. */
    private static Map<VoiceMode, PremiumVoiceEngine> productionPremiumEngines(Application application)
    {
        Map<VoiceMode, PremiumVoiceEngine> engines = new EnumMap<>(VoiceMode.class);
        engines.put(VoiceMode.SONIOX, new SonioxTtsRepository(application)::synthesize);
        engines.put(VoiceMode.ELEVENLABS, new ElevenLabsTtsRepository(application)::synthesize);
        return engines;
    }

    public static SceneAudioOrchestrator getInstance(Application application)
    {
        if (instance == null)
        {
            synchronized (SceneAudioOrchestrator.class)
            {
                if (instance == null)
                {
                    MediaStorageRepository media = new MediaStorageRepository(application);
                    instance = new SceneAudioOrchestrator(application,
                            AudiobookProjectDatabase.getInstance(application),
                            new PageBakeRepository(application),
                            media::moveFileToMusicDirectory, media);
                }
            }
        }
        return instance;
    }

    /**
     * Queue one scene's audio job. Sequential with all other scene jobs. When
     * {@code force} is false an existing non-empty page file short-circuits to
     * {@code onEnd} (the auto-generate path); the manual button passes true to
     * re-bake after review edits (missing/invalidated clips re-synthesize, warm
     * ones are free).
     *
     * <p>A manual Generate ({@code force}) always tries: it first ends the pause of every premium
     * provider the job would need ({@link #providersNeeded}). If the job fails at account level
     * again, it pauses the provider again.</p>
     */
    public void enqueueScene(int projectId, int sceneId, boolean force,
                             @Nullable SceneAudioListener listener)
    {
        if (force)
        {
            for (PremiumKeys.Provider provider : providersNeeded(application))
            {
                PremiumKeys.clearPause(application, provider);
            }
        }
        synchronized (pending)
        {
            if (!pending.add(sceneId))
            {
                Log.d(TAG, "scene " + sceneId + " already queued — skipping duplicate");
                return;
            }
            idleNotifier.jobStarted();
        }
        jobExecutor.execute(() -> {
            markRunning(sceneId, true);
            try
            {
                runSceneJob(projectId, sceneId, force, listener);
            }
            catch (Exception e)
            {
                // The job thread must survive any single job's failure.
                Log.e(TAG, "scene " + sceneId + " job failed: " + e.getMessage(), e);
                fireError(listener, "Scene audio failed: " + e.getMessage());
            }
            finally
            {
                markRunning(sceneId, false);
                // "Could not create the sounds" was about this job: it goes with it.
                SoundGenActivity.clearFailed(sceneId);
                runningSceneNumbers.remove(sceneId);
                synchronized (pending)
                {
                    pending.remove(sceneId);
                }
                idleNotifier.jobFinished();
            }
        });
    }

    /**
     * How many scene jobs are queued or running right now (a scene whose sounds wait counts: its
     * job runs). For "n scenes queued" in the processing notification. Any thread.
     */
    public int getPendingSceneCount()
    {
        synchronized (pending)
        {
            return pending.size();
        }
    }

    /**
     * The number the scene list shows for a scene whose job is RUNNING (its 1-based position in
     * its book), or 0 for any other scene. The sound generator's status carries scene ids; this
     * turns one into the "scene N" a reader recognises. Any thread, no I/O.
     */
    public int sceneNumberOf(int sceneId)
    {
        Integer number = runningSceneNumbers.get(sceneId);
        return number == null ? 0 : number;
    }

    /**
     * Run {@code r} once no scene job is queued or running (immediately, on the caller's
     * thread, if already idle). One-shot; used to hold the processing service's wake
     * lock until queued audio finishes.
     */
    public void runWhenIdle(Runnable r)
    {
        idleNotifier.runWhenIdle(r);
    }

    /**
     * Frees the ~1.9 GB Kitten engine once the queue drains (at most one pending release;
     * the release itself runs on Kitten's engine thread, after any queued synthesis). A job
     * starting later simply reloads it.
     */
    private void scheduleKittenRelease()
    {
        if (kittenReleaseScheduled.compareAndSet(false, true))
        {
            idleNotifier.runWhenIdle(() -> {
                kittenReleaseScheduled.set(false);
                KittenTtsRepository.releaseEngine(null);
            });
        }
    }

    /**
     * Frees the Bulgarian engine (its graphs and ONNX Runtime arenas, a few hundred MB) once the queue
     * drains, as {@link #scheduleKittenRelease} does for Kitten; it reloads in well under a second.
     */
    private void scheduleBgRelease()
    {
        if (bgReleaseScheduled.compareAndSet(false, true))
        {
            idleNotifier.runWhenIdle(() -> {
                bgReleaseScheduled.set(false);
                BgTtsRepository.releaseEngine(null);
            });
        }
    }

    private void markRunning(int sceneId, boolean isRunning)
    {
        synchronized (runningStatus)
        {
            if (isRunning)
            {
                // Nothing to say yet: the job's first steps (translation, the page check) show
                // an empty bar, as before. The first phase it reports replaces this.
                runningStatus.put(sceneId, new SceneStatus(0.0, Phase.VOICES, null, false));
            }
            else
            {
                runningStatus.remove(sceneId);
            }
            postRunningStatus();
        }
    }

    /** Posts both snapshots; call with {@link #runningStatus}'s monitor held, so they stay in step. */
    private void postRunningStatus()
    {
        Map<Integer, Double> fractions = new HashMap<>();
        for (Map.Entry<Integer, SceneStatus> running : runningStatus.entrySet())
        {
            fractions.put(running.getKey(), running.getValue().fraction);
        }
        sceneStatus.postValue(new HashMap<>(runningStatus));
        sceneProgress.postValue(fractions);
    }

    /**
     * Publish what one running scene is doing AND forward its progress to the job's own
     * listener. Publishes only what changes the scene's row ({@link #statusChanged}), so
     * the observing list re-binds at most ~100 times per scene plus once per caption. A
     * scene that is not running (its job is over) is never put back. Any thread.
     */
    private void reportStatus(int sceneId, @Nullable SceneAudioListener listener, Phase phase,
                              double fraction, @Nullable String caption, boolean waiting)
    {
        double clamped = Math.max(0, Math.min(1, fraction));
        synchronized (runningStatus)
        {
            SceneStatus previous = runningStatus.get(sceneId);
            if (previous != null && statusChanged(previous, phase, clamped, caption, waiting))
            {
                runningStatus.put(sceneId, new SceneStatus(clamped, phase, caption, waiting));
                postRunningStatus();
            }
        }
        fireProgress(listener, clamped);
    }

    /**
     * Pure: whether a status differs from the one shown enough to publish it — another
     * whole percent, another phase or caption, waiting or no longer, or the end (always).
     */
    static boolean statusChanged(SceneStatus shown, Phase phase, double fraction,
                                 @Nullable String caption, boolean waiting)
    {
        return (int) (shown.fraction * 100) != (int) (fraction * 100)
                || fraction >= 1.0
                || shown.phase != phase
                || shown.waiting != waiting
                || !Objects.equals(shown.caption, caption);
    }

    /**
     * Pure: a job's 0..1 progress from its phase and the 0..1 done of that phase. A job
     * whose sounds were generated gives them the first fifth: SOUNDS 0–0.2, VOICES
     * 0.2–0.6, MIXING 0.6–1. One that generated nothing keeps the old halves: VOICES
     * 0–0.5, MIXING 0.5–1 (its SOUNDS phase is 0 long).
     */
    static double jobProgress(Phase phase, double withinPhase, boolean generatedSounds)
    {
        double within = withinPhase >= 0 ? Math.min(1.0, withinPhase) : 0;   // NaN reads as 0
        double soundsEnd = generatedSounds ? 0.2 : 0.0;
        double voicesEnd = generatedSounds ? 0.6 : 0.5;
        switch (phase)
        {
            case SOUNDS:
                return soundsEnd * within;
            case VOICES:
                return soundsEnd + (voicesEnd - soundsEnd) * within;
            default:
                return voicesEnd + (1.0 - voicesEnd) * within;
        }
    }

    /** {@link #jobProgress(Phase, double, boolean)} for a job that generates its sounds. */
    static double jobProgress(Phase phase, double withinPhase)
    {
        return jobProgress(phase, withinPhase, true);
    }

    /**
     * What each ACTIVELY-running job is doing — its 0..1 progress, its phase, a caption
     * for under the bar and whether it is waiting (queued-but-not-started scenes are
     * absent). Snapshot semantics: each emission is an immutable-by-convention copy.
     */
    public androidx.lifecycle.LiveData<Map<Integer, SceneStatus>> getSceneStatus()
    {
        return sceneStatus;
    }

    /**
     * Per-scene 0..1 progress of the ACTIVELY-running jobs — the fractions of
     * {@link #getSceneStatus}, posted with it.
     */
    public androidx.lifecycle.LiveData<Map<Integer, Double>> getSceneProgress()
    {
        return sceneProgress;
    }

    /**
     * Pure: a job generates its sounds on the phone only when the soundscape is on, the
     * user chose generation, the phone can run the generator AND its model is installed.
     * Anything else means the pre-made packs. Decided once per job, before anything asks
     * the generator: a call into it without a model would still wait for, and unload,
     * the other big models.
     */
    public static boolean resolveUseGeneration(boolean soundscapeEnabled, boolean prefersGeneration,
                                               boolean deviceSupported, boolean modelInstalled)
    {
        return soundscapeEnabled && prefersGeneration && deviceSupported && modelInstalled;
    }

    /**
     * Pure: the sounds a scene's cues ask the generator for, each once. Only cues the
     * selection core would keep count — in the vocabulary, role bed or oneshot, and
     * within the caps ({@code MAX_BEDS} / {@code MAX_ONESHOT_POOLS}, highest prominence
     * kept, the earlier cue on a tie) — so nothing is generated that the scene then drops.
     */
    static Collection<SoundGenRepository.Want> wantsFor(@Nullable List<SoundscapeSelector.SoundCue> cues)
    {
        return new LinkedHashSet<>(SceneSoundSource.wantedCues(cues).values());
    }

    /**
     * Auto-generate entry point: queue every scene that is READY (all overlapping
     * chunks done, per {@code SceneReadiness}) with {@code force=false}, so scenes
     * whose page already exists are skipped almost for free. Callers gate on
     * {@code GenerationPreferences.isAutoGenerateAudio} and must already be on a
     * background thread (the readiness computation does sync DB reads). Queues nothing while a
     * premium provider the jobs would need is paused or has no validated key
     * ({@link #autoBlockedProvider}), and remembers the book for that provider
     * ({@link PremiumKeys#addBlockedProject}) so {@link #resumeAfterPauseCleared} queues it again:
     * a book held back before any of its jobs ran stores no scene error to be found by.
     */
    public void enqueueReadyScenes(int projectId)
    {
        PremiumKeys.Provider blocked = autoBlockedProvider(application, VoicePreferences.getVoiceMode(application));
        if (blocked != null)
        {
            PremiumKeys.addBlockedProject(application, blocked, projectId);
            Log.i(TAG, "project " + projectId + ": " + blocked
                    + " is paused or has no validated key - no automatic scene audio");
            return;
        }
        List<Scene> scenes = database.sceneDao().getScenesByProjectIdSync(projectId);
        List<TextBlock> blocks = database.projectWithTextBlocksDao()
                .getTextBlocksByProjectIdSync(projectId);
        Set<Integer> ready = com.nimbusbg.audiobookcanvas.util.SceneReadiness
                .readySceneIds(scenes, blocks);

        // Pre-filter already-baked scenes HERE, before they ever enter the queue:
        // this method re-runs after every chunk, and a no-op "skip" job would still
        // sit in the small pool's queue behind real work — long enough that the
        // finished scene's row kept spinning (the stuck-spinner bug).
        ProjectWithMetadata metadata =
                database.projectWithMetadataDao().getProjectWithMetadataByIdSync(projectId);
        File folder = (metadata == null || metadata.project == null) ? null
                : mediaStorageRepository.makeFolderInAppStorage(
                        metadata.project.getOutput_audiobook_path());
        // "Already baked" means the ACTIVE language's page — a language switch makes
        // the not-yet-baked translated pages queueable again while the original pages
        // stay untouched on disk.
        String activeLang = activeLang();
        for (Scene scene : scenes)
        {
            if (!ready.contains(scene.getId()))
            {
                continue;
            }
            if (folder != null)
            {
                File page = new File(folder,
                        AudioFileNames.scenePageFileName(projectId, scene.getId(), activeLang));
                if (page.isFile() && page.length() > 0)
                {
                    continue; // already baked — nothing to queue
                }
            }
            enqueueScene(projectId, scene.getId(), false, null);
        }
    }

    /**
     * The automatic path again, after a VALID verdict for {@code provider}'s stored key
     * ({@code SettingsViewModel} calls this; a key edit does not, its new key is not validated yet).
     * Every book with a failed scene ({@code SceneDao.getProjectIdsWithErrors}) and every book the
     * automatic path held back for {@code provider} ({@link PremiumKeys#takeBlockedProjects}, taken
     * and cleared BEFORE the queueing, so a book held back again, by another provider, say, is
     * remembered anew) gets {@link #enqueueReadyScenes}, while auto-generate is on: without this, a
     * key fixed after extraction has finished would resume nothing. A book whose automatic sounds
     * still wait for the genre is left to the processing pass (the same rule as
     * {@code ProcessTextFileViewModel.autoEnqueueSceneAudio}). Returns at once; the reads and the
     * queueing run on a background thread.
     */
    public void resumeAfterPauseCleared(PremiumKeys.Provider provider)
    {
        resumeExecutor.execute(() -> {
            try
            {
                if (!GenerationPreferences.isAutoGenerateAudio(application))
                {
                    return;
                }
                Set<Integer> projects = new LinkedHashSet<>();
                for (Integer projectId : database.sceneDao().getProjectIdsWithErrors())
                {
                    if (projectId != null)
                    {
                        projects.add(projectId);
                    }
                }
                projects.addAll(PremiumKeys.takeBlockedProjects(application, provider));
                for (int projectId : projects)
                {
                    // One book failing to queue must not drop the others: the held-back set is
                    // already taken, so a book skipped here would never be queued again.
                    try
                    {
                        if (!bookWaitsForGenre(projectId))
                        {
                            enqueueReadyScenes(projectId);
                        }
                    }
                    catch (RuntimeException e)
                    {
                        Log.w(TAG, "resuming scene audio for project " + projectId + " failed: " + e);
                    }
                }
            }
            catch (RuntimeException e)
            {
                Log.w(TAG, "resuming scene audio after a premium pause failed: " + e);
            }
        });
    }

    /**
     * Pure: whether automatic scene audio waits for the book's genre to settle before it is queued
     * ({@link SoundGenPolicy}): the genre flavours every sound the jobs make for the book, and each
     * is reused for the whole book. True for on-phone generation exactly when the jobs would
     * generate ({@link #resolveUseGeneration}), and for ElevenLabs sounds whenever the soundscape is
     * on (a paid sound is never bought again automatically). The packs never wait.
     *
     * @param source the stored sound source ({@code SoundscapePreferences.getSoundSource})
     */
    public static boolean soundsWaitForGenre(boolean soundscapeEnabled, @Nullable String source,
                                             boolean deviceSupported, boolean modelInstalled)
    {
        if (!soundscapeEnabled)
        {
            return false;
        }
        if (SoundscapePreferences.SOURCE_ELEVENLABS.equals(source))
        {
            return true;
        }
        return resolveUseGeneration(true, SoundscapePreferences.SOURCE_GENERATE.equals(source),
                deviceSupported, modelInstalled);
    }

    /**
     * Whether the book's automatic scene audio still waits for its genre to settle: the jobs' sounds
     * wait for it ({@link #soundsWaitForGenre(boolean, String, boolean, boolean)}) and the processing
     * pass has not reached {@link SoundGenPolicy#SETTLE_CHUNKS} chunks nor finished. Sync DB reads.
     */
    private boolean bookWaitsForGenre(int projectId)
    {
        if (!soundsWaitForGenre(SoundscapePreferences.isEnabled(application),
                SoundscapePreferences.getSoundSource(application),
                SoundGenSupport.isDeviceSupported(application), soundGenModelRepository.isInstalled()))
        {
            return false;
        }
        List<TextBlock> blocks = database.projectWithTextBlocksDao().getTextBlocksByProjectIdSync(projectId);
        boolean extractionFinished = blocks != null && !blocks.isEmpty();
        for (TextBlock block : blocks == null ? new ArrayList<TextBlock>() : blocks)
        {
            if (block.getState() != BlockState.NOT_REVIEWED && block.getState() != BlockState.REVIEWED)
            {
                extractionFinished = false;
                break;
            }
        }
        ProjectProcessingState state = database.projectProcessingStateDao().getByProjectId(projectId);
        int lastProcessedChunkIndex = state == null ? -1 : state.getLastProcessedChunkIndex();
        return SoundGenPolicy.defersAutomaticSounds(true, lastProcessedChunkIndex, extractionFinished);
    }

    /**
     * Pure: the premium providers a scene job would call. SONIOX when the voices are Soniox's;
     * ELEVENLABS when the voices are ElevenLabs' or, with the soundscape on, its sounds are.
     */
    static Set<PremiumKeys.Provider> providersNeeded(VoiceMode preferred, boolean soundscapeEnabled,
                                                     @Nullable String soundSource)
    {
        Set<PremiumKeys.Provider> needed = EnumSet.noneOf(PremiumKeys.Provider.class);
        if (preferred == VoiceMode.SONIOX)
        {
            needed.add(PremiumKeys.Provider.SONIOX);
        }
        if (preferred == VoiceMode.ELEVENLABS
                || (soundscapeEnabled && SoundscapePreferences.SOURCE_ELEVENLABS.equals(soundSource)))
        {
            needed.add(PremiumKeys.Provider.ELEVENLABS);
        }
        return needed;
    }

    /**
     * Pure: the provider that holds the automatic path back, the first {@code needed} one (enum order)
     * that is {@code paused} or {@code notReady} (no validated key: an edited key not validated again,
     * whose jobs would send nothing, or spend on translation and sounds first and then fail), or null.
     * A provider the jobs do not need holds nothing back.
     */
    @Nullable
    static PremiumKeys.Provider autoBlockedBy(Set<PremiumKeys.Provider> needed,
                                              Set<PremiumKeys.Provider> paused,
                                              Set<PremiumKeys.Provider> notReady)
    {
        for (PremiumKeys.Provider provider : PremiumKeys.Provider.values())
        {
            if (needed.contains(provider) && (paused.contains(provider) || notReady.contains(provider)))
            {
                return provider;
            }
        }
        return null;
    }

    /** {@link #providersNeeded(VoiceMode, boolean, String)} for the current settings. */
    static Set<PremiumKeys.Provider> providersNeeded(Context ctx)
    {
        return providersNeeded(VoicePreferences.getVoiceMode(ctx), SoundscapePreferences.isEnabled(ctx),
                SoundscapePreferences.getSoundSource(ctx));
    }

    /**
     * What holds the automatic path back for voices in {@code preferred} and the current sound
     * settings ({@link #autoBlockedBy}: paused, or no validated key), or null. Reads the key vault
     * (a decrypt) for the providers the jobs need, and only for them: a background thread.
     */
    @Nullable
    static PremiumKeys.Provider autoBlockedProvider(Context ctx, VoiceMode preferred)
    {
        Set<PremiumKeys.Provider> needed = providersNeeded(preferred, SoundscapePreferences.isEnabled(ctx),
                SoundscapePreferences.getSoundSource(ctx));
        Set<PremiumKeys.Provider> notReady = EnumSet.noneOf(PremiumKeys.Provider.class);
        for (PremiumKeys.Provider provider : needed)
        {
            if (!PremiumKeys.isReady(ctx, provider))
            {
                notReady.add(provider);
            }
        }
        return autoBlockedBy(needed, PremiumKeys.pausedProviders(ctx), notReady);
    }

    /**
     * The paused premium provider that the current settings need, or null: what the scene list's
     * banner and the processing notification name. Only the pause: a key that is merely not validated
     * holds the automatic path back too ({@link #autoBlockedProvider}) but shows no banner (the
     * Settings row says it). Reads preferences only (no vault, no I/O beyond them, no instance
     * needed); any thread.
     */
    @Nullable
    public static PremiumKeys.Provider pausedProviderInUse(Context ctx)
    {
        return autoBlockedBy(providersNeeded(ctx), PremiumKeys.pausedProviders(ctx),
                EnumSet.noneOf(PremiumKeys.Provider.class));
    }

    /**
     * The translation target language when translation is enabled, else null (= speak
     * the original book language). Each scene job captures this ONCE at job start so a
     * settings flip mid-job can't mix languages within one page.
     */
    @Nullable
    private String activeLang()
    {
        return TranslationPreferences.isTranslateEnabled(application)
                ? TranslationPreferences.getTargetLanguage(application)
                : null;
    }

    // ------------------------------------------------------------------
    // The job
    // ------------------------------------------------------------------

    private void runSceneJob(int projectId, int sceneId, boolean force,
                             @Nullable SceneAudioListener listener)
    {
        Scene scene = database.sceneDao().getSceneByIdSync(sceneId);
        ProjectWithMetadata metadata =
                database.projectWithMetadataDao().getProjectWithMetadataByIdSync(projectId);
        if (scene == null || metadata == null || metadata.project == null
                || metadata.audiobookData == null)
        {
            // Also a job that was queued when its project was deleted: it has written nothing.
            fireError(listener, "Scene or project not found");
            return;
        }
        try
        {
            runSceneJob(projectId, scene, metadata, force, listener);
        }
        finally
        {
            // However the job ended (a page, an error, an exception): if its project was
            // deleted meanwhile, nothing of it may stay. See the method for why this is the
            // LAST thing a job does.
            removeLeftoversOfDeletedProject(projectId, metadata.project.getOutput_audiobook_path());
        }
    }

    /**
     * True when the project's row is gone: the user deleted the project. The row is the one
     * source of truth (no list of deleted ids to keep in step with it), and the delete removes
     * it BEFORE it removes the project's files.
     */
    private boolean projectDeleted(int projectId)
    {
        return database.textBlockWithDataDao().getProjectByIdSync(projectId) == null;
    }

    /**
     * The job's stop for a deleted project, asked before each step that would write for it:
     * true (and the listener told) when the project is gone. The files the job has written so
     * far are removed when it ends ({@link #removeLeftoversOfDeletedProject}).
     */
    private boolean stoppedForDeletedProject(int projectId, int sceneId,
                                             @Nullable SceneAudioListener listener)
    {
        if (!projectDeleted(projectId))
        {
            return false;
        }
        Log.i(TAG, "scene " + sceneId + ": project " + projectId
                + " was deleted - the job stops and publishes nothing");
        fireError(listener, "The project was deleted");
        return true;
    }

    /**
     * The end of every job that got as far as knowing its project's folder: when the project is
     * deleted by now, remove what the job wrote for it — its page and bake output, the copy in
     * the public Music folder, the line clips no remaining project needs and the project's
     * generated sounds ({@link ProjectAudioCleanup#removeAudioOfDeletedProjects}, the delete's
     * own cleanup; it only removes, so running it twice is harmless).
     *
     * <p><b>Why this leaves nothing in either order.</b> The delete removes the rows first and
     * the files after ({@code AudiobookRepository.deleteProjectsAndTheirAudio}), and this check
     * comes after the job's LAST write. So either the rows were still there at this check, and
     * then every file of this job was on disk before the delete began to look for files; or
     * they were gone, and then this call removes them, whatever the delete's own cleanup had
     * already seen. It holds only while nothing of the job writes after this point: never
     * return from a job while a step of it is still writing a page or a Music copy.</p>
     *
     * @param folderName the project's {@code output_audiobook_path}, read while its row was there
     */
    private void removeLeftoversOfDeletedProject(int projectId, String folderName)
    {
        try
        {
            if (!projectDeleted(projectId))
            {
                return;
            }
            ProjectAudioCleanup.removeAudioOfDeletedProjects(application, database, publicMusic,
                    java.util.Collections.singletonList(projectId),
                    java.util.Collections.singletonMap(projectId, folderName));
        }
        catch (RuntimeException e)
        {
            Log.w(TAG, "project " + projectId + " was deleted, its job's files not removed: " + e);
        }
    }

    /** The job itself, for a scene and a project that were both there when it started. */
    private void runSceneJob(int projectId, Scene scene, ProjectWithMetadata metadata, boolean force,
                             @Nullable SceneAudioListener listener)
    {
        final int sceneId = scene.getId();
        runningSceneNumbers.put(sceneId,
                database.sceneDao().countScenesUpTo(projectId, scene.getStartOffset()));
        String audiobookName = metadata.project.getOutput_audiobook_path();
        String bookLang = metadata.audiobookData.getLanguage();
        // Captured ONCE per job (null = translation off): drives the translation step,
        // the spoken text, the clip keys' lang component, and the page file's name.
        String activeLang = activeLang();
        VoiceMode preferredMode = VoicePreferences.getVoiceMode(application);
        VoiceMode mode = effectiveMode(preferredMode, activeLang != null ? activeLang : bookLang);

        // An automatic job queued before its provider was paused (the rest of one
        // enqueueReadyScenes call, say), or before its key was edited and not validated again, sends
        // nothing and stores nothing: an empty or rejected account is not asked again by every scene
        // still in the queue. Its book is remembered, so the VALID verdict queues it again (it has no
        // stored error to be found by). A manual Generate ended the pause before it queued, so it
        // always tries.
        if (!force)
        {
            PremiumKeys.Provider blocked = autoBlockedProvider(application, preferredMode);
            if (blocked != null)
            {
                Log.i(TAG, "scene " + sceneId + ": " + blocked
                        + " is paused or has no validated key - the automatic job sends nothing");
                PremiumKeys.addBlockedProject(application, blocked, projectId);
                String reason = PremiumKeys.pausedReason(application, blocked);
                fireError(listener, PremiumFailureText.banner(application, blocked, reason != null ? reason
                        : PremiumFailureText.reason(application, PremiumFailure.keyMissing(blocked))));
                return;
            }
        }

        // Read here for the translation step only; the lines that are voiced and baked are
        // read again after the sound step (see there).
        List<CharacterLine> lines = linesOf(projectId, scene);
        if (lines == null || lines.isEmpty())
        {
            fireError(listener, "Scene has no lines to voice");
            return;
        }

        // 0) Translation (Phase 6): ensure the ACTIVE language's overlay rows exist for
        // the whole scene before anything else. ALL-OR-NOTHING: any failure aborts the
        // job without persisting a partial scene — the translated page never appears,
        // so the auto path naturally retries on the next chunk.
        if (activeLang != null && !translationRepository.isRangeFullyTranslatedSync(
                projectId, scene.getStartOffset(), scene.getEndOffset(), activeLang))
        {
            String translationError = translateSceneBlocking(
                    projectId, scene, lines, metadata, activeLang);
            if (translationError != null)
            {
                fireError(listener, "Scene translation failed: " + translationError);
                return;
            }
        }

        File folder = mediaStorageRepository.makeFolderInAppStorage(audiobookName);
        File pageFile = new File(folder,
                AudioFileNames.scenePageFileName(projectId, sceneId, activeLang));
        if (!force && pageFile.isFile() && pageFile.length() > 0)
        {
            fireEnd(listener, pageFile);
            return;
        }

        // A project deleted since the job started (the translation above can take minutes)
        // gets no sounds: the generator is not even asked.
        if (stoppedForDeletedProject(projectId, sceneId, listener))
        {
            return;
        }

        // Sounds: settle this job's source once, generate or buy what the book lacks (blocking)
        // and write the scene's layers for that source. Null = soundscape off: the page bakes
        // without ambience and the layers are left alone.
        final SceneSoundSource.Plan sounds;
        try
        {
            sounds = prepareSounds(projectId, scene, listener);
        }
        catch (PremiumFailureException e)
        {
            // ElevenLabs sounds could not be bought (no validated key, a rejected key, no credits,
            // a sound that still failed after its retries): no page, and no fallback to the packs.
            // The sounds already bought stay, so a retry pays only for what is missing.
            onPremiumFailure(projectId, sceneId, e.failure);
            fireError(listener, PremiumFailureText.sceneError(application, e.failure));
            return;
        }
        catch (InterruptedException e)
        {
            // Not the provider's fault: nothing is stored or paused, and nothing is baked.
            Thread.currentThread().interrupt();
            fireError(listener, "Scene audio was interrupted while its sounds were bought");
            return;
        }
        // The share of the progress bar the sounds took (none when nothing was generated).
        final boolean generatedSounds = sounds != null && sounds.generatedSounds;

        // The sound step can last minutes, and hours while it waits (a hot phone, the analysis
        // model, another scene's batch). The user may have edited the scene meanwhile, and a
        // Generate pressed then was dropped as a duplicate of this very job. So the lines are
        // read AGAIN here: the page is voiced and baked from the scene as it is now, never
        // from what the job read before it waited. Everything below works from this read.
        // (A project deleted during the sound step has no lines left: the job ends here.)
        lines = linesOf(projectId, scene);
        if (lines == null || lines.isEmpty())
        {
            fireError(listener, "Scene has no lines to voice");
            return;
        }

        // The language the lines are SPOKEN in — the clip keys' lang component and the
        // on-device TTS voice-filter locale.
        String speechLang = activeLang != null ? activeLang : bookLang;
        // The per-line spoken text: the active language's translation rows, loaded once
        // per job; null map = speak the original. The all-or-nothing gate above makes a
        // hole impossible by construction — still guard so a mixed-language page can
        // never bake.
        Map<Integer, String> translations = null;
        if (activeLang != null)
        {
            translations = translationRepository.getTranslationsForRangeSync(
                    projectId, scene.getStartOffset(), scene.getEndOffset(), activeLang);
            for (CharacterLine line : lines)
            {
                if (resolveSpokenText(line, translations) == null)
                {
                    fireError(listener, "Missing " + activeLang + " translation for line "
                            + line.getId() + " — refusing a mixed-language page");
                    return;
                }
            }
        }

        List<StoryCharacter> roster = database.projectWithTextBlocksDao()
                .getActiveCharactersForProjectSync(projectId);

        // Sweep stale audio BEFORE reusing anything: clips no project produces any more, all
        // legacy block-named clips, and the obsolete voice-mode marker. The folder is shared
        // with other books, so the live set is every project's. The preferred engine's clips
        // stay live too, so a temporary fallback never evicts them.
        gcOrphanClips(projectId, folder,
                gcLiveModes(preferredMode, mode, activeLang != null ? activeLang : bookLang,
                        VoicePreferences.isBgModelEnabled(application)),
                preferredMode, activeLang);

        // 1) Synthesize every line whose clip is missing (warm clips are free).
        JobFailure jobFailure = new JobFailure();
        List<File> clipsInOrder = synthesizeMissingClips(
                scene, lines, roster, mode, speechLang, translations,
                audiobookName, folder, generatedSounds, listener, jobFailure);
        PremiumFailure premiumFailure = jobFailure.get();
        if (premiumFailure != null)
        {
            // A premium engine failed (no validated key, a rejected key, no credits, a line that
            // still failed after its retries, a missing clip): no page and no fallback. The clips
            // already voiced stay cached, so a retry pays only for what is missing.
            onPremiumFailure(projectId, sceneId, premiumFailure);
            fireError(listener, PremiumFailureText.sceneError(application, premiumFailure));
            return;
        }
        if (clipsInOrder == null)
        {
            // Lines still outstanding (stalled engine or dropped utterances): baking now
            // would publish a page with holes that nothing ever revisits. Leave the page
            // absent so the next enqueue retries; finished clips stay cached.
            fireError(listener, "Line audio is incomplete for this scene - page not baked; "
                    + "it will be retried");
            return;
        }
        if (clipsInOrder.isEmpty())
        {
            fireError(listener, "No line audio could be synthesized for this scene");
            return;
        }

        // 2) Real per-clip durations -> page length, and where each line is heard (timed sounds).
        long pageDurationUs = 0;
        long[] clipDurationsUs = new long[clipsInOrder.size()];
        for (int c = 0; c < clipsInOrder.size(); c++)
        {
            clipDurationsUs[c] = pageBakeRepository.getDurationUs(clipsInOrder.get(c));
            pageDurationUs += clipDurationsUs[c];
        }
        AnchorClock clock = anchorClock(scene, lines, clipDurationsUs, pageDurationUs);

        // 3+4) Ambience render + single-pass bake, SERIALIZED across the job pool:
        // MediaCodec decoder/encoder instances are a scarce device resource, and the
        // lock also keeps the soundscape-resolution self-heal race-free.
        final String musicRelPath = MediaStorageRepository.musicSubDir(audiobookName);
        File bakedFile = new File(folder, AudioFileNames.bakedPageFileName(pageFile.getName()));
        final String[] bakeError = new String[1];
        final String mixingCaption = application.getString(R.string.scene_caption_mixing);
        // Said before the lock: another scene's bake may hold it for a while.
        reportStatus(sceneId, listener, Phase.MIXING,
                jobProgress(Phase.MIXING, 0, generatedSounds), mixingCaption, false);
        synchronized (bakeLock)
        {
            // Asked with the lock in hand: voicing the scene took minutes, and the wait for
            // the lock can be another scene's whole bake. A project deleted meanwhile is not
            // rendered or baked.
            if (stoppedForDeletedProject(projectId, sceneId, listener))
            {
                return;
            }
            File ambienceWav = null;
            if (sounds != null)
            {
                try
                {
                    ambienceWav = renderAmbienceForScene(projectId, scene, pageDurationUs, clock, sounds,
                            lines, clipsInOrder);
                }
                catch (PremiumFailureException e)
                {
                    // An ElevenLabs sound the layers point at was forgotten ("Regenerate ElevenLabs
                    // sounds") while the scene was voiced: no page rather than one without it, and
                    // the next round buys it again (ONE_OFF: nothing is paused).
                    onPremiumFailure(projectId, sceneId, e.failure);
                    fireError(listener, PremiumFailureText.sceneError(application, e.failure));
                    return;
                }
            }

            List<File> inputs = PageBakeRepository.excludeOutputFile(clipsInOrder, pageFile);
            inputs = PageBakeRepository.excludeOutputFile(inputs, bakedFile);
            final CountDownLatch bakeDone = new CountDownLatch(1);
            pageBakeRepository.bakePage(inputs, ambienceWav, bakedFile, new MixingProcessListener()
            {
                @Override
                public void onProgress(double progress)
                {
                    // Sounds and synthesis filled the bar up to here; the bake fills the rest.
                    reportStatus(sceneId, listener, Phase.MIXING,
                            jobProgress(Phase.MIXING, progress, generatedSounds), mixingCaption, false);
                }

                @Override
                public void onEnd()
                {
                    bakeDone.countDown();
                }

                @Override
                public void onError(String message)
                {
                    bakeError[0] = message;
                    bakeDone.countDown();
                }
            });
            // bakePage is SYNCHRONOUS by contract (exactly one of onEnd/onError fired on
            // this thread before it returns); the latch is belt-and-braces documentation.
            awaitQuietly(bakeDone, MAX_JOB_TIMEOUT_SECONDS);
            deleteRenderWorkDir(sceneId);
        }
        if (bakeError[0] != null)
        {
            fireError(listener, bakeError[0]);
            return;
        }
        // Deleted while the page was baked: the bake output is not published (it is removed
        // when the job ends).
        if (stoppedForDeletedProject(projectId, sceneId, listener))
        {
            return;
        }
        publishCopy(bakedFile, pageFile);
        // The scene has its page: an error stored by an earlier attempt is over. Written only when
        // there is one, so a publish does not re-emit the scene list for nothing.
        Scene published = database.sceneDao().getSceneByIdSync(sceneId);
        if (published != null && published.getLastError() != null)
        {
            database.sceneDao().setLastError(sceneId, null);
        }
        try
        {
            musicExport.moveFileToMusicDirectory(bakedFile, musicRelPath);
        }
        catch (IOException ex)
        {
            // Non-fatal: the in-app page (player + preview) is already published.
            Log.e(TAG, "Music-directory export failed: " + ex.getMessage());
        }
        // The job's last write is done. A project deleted between the check above and here
        // has had its files removed already, before these two were written: no page is
        // reported, and the job removes them itself as it ends.
        if (stoppedForDeletedProject(projectId, sceneId, listener))
        {
            return;
        }
        reportStatus(sceneId, listener, Phase.MIXING, 1.0, mixingCaption, false);
        fireEnd(listener, pageFile);
    }

    /**
     * A premium job ended without a page because of {@code f} (called on the job thread, before
     * the listener hears the error). The scene stores the error in words
     * ({@link PremiumFailureText#sceneError}), replacing an earlier one; an account-level failure
     * also pauses the provider for the automatic path ({@link PremiumKeys#setPaused}, the reason
     * in words). The pause is written FIRST: the scene row's update re-emits the scene list, and
     * the banner it refreshes must already see the pause. A one-off failure pauses nothing.
     */
    void onPremiumFailure(int projectId, int sceneId, PremiumFailure f)
    {
        if (f.isAccountLevel())
        {
            PremiumKeys.setPaused(application, f.provider, PremiumFailureText.reason(application, f));
        }
        database.sceneDao().setLastError(sceneId, PremiumFailureText.sceneError(application, f));
    }

    /** The scene's lines as they are stored right now, in reading order. */
    private List<CharacterLine> linesOf(int projectId, Scene scene)
    {
        return database.characterLineDao()
                .getLinesInRangeSync(projectId, scene.getStartOffset(), scene.getEndOffset());
    }

    // ------------------------------------------------------------------
    // Sounds (the job's source: packs or on-device generation)
    // ------------------------------------------------------------------

    /**
     * The job's sound step: settles the source ({@link #resolveUseGeneration}, or ElevenLabs), has
     * {@link SceneSoundSource} generate or buy what is missing and write the scene's layers, and
     * shows it all as the job's SOUNDS phase. Blocks for as long as generation or buying takes or
     * waits, and for all that time keeps every job's synthesis-stall clock quiet
     * ({@link #soundJobs}). Null when the soundscape is off.
     *
     * @throws PremiumFailureException the source is ElevenLabs and its key is not validated
     *                                  ({@code KEY_MISSING}, nothing sent), or a sound could not be
     *                                  bought: the job bakes no page
     * @throws InterruptedException     the job thread was interrupted while ElevenLabs sounds were bought
     */
    @Nullable
    private SceneSoundSource.Plan prepareSounds(int projectId, Scene scene,
                                                @Nullable SceneAudioListener listener)
            throws PremiumFailureException, InterruptedException
    {
        if (!SoundscapePreferences.isEnabled(application))
        {
            return null;
        }
        boolean elevenLabs = SoundscapePreferences.SOURCE_ELEVENLABS.equals(
                SoundscapePreferences.getSoundSource(application));
        if (elevenLabs && !PremiumKeys.isReady(application, PremiumKeys.Provider.ELEVENLABS))
        {
            throw new PremiumFailureException(PremiumFailure.keyMissing(PremiumKeys.Provider.ELEVENLABS));
        }
        boolean useGeneration = !elevenLabs && resolveUseGeneration(true,
                SoundscapePreferences.prefersGeneration(application),
                SoundGenSupport.isDeviceSupported(application),
                soundGenModelRepository.isInstalled());
        soundJobs.incrementAndGet();
        try
        {
            try
            {
                // The packs' catalog must be there for a pack resolution (and for the fall-back).
                ambienceLibraryRepository.ensureSeeded();
            }
            catch (RuntimeException e)
            {
                Log.w(TAG, "could not seed the pre-made packs: " + e.getMessage());
            }
            SceneSoundSource.Progress progress = (within, caption, waiting) -> {
                touchSynthesis();
                reportStatus(scene.getId(), listener, Phase.SOUNDS,
                        jobProgress(Phase.SOUNDS, within), caption, waiting);
            };
            return elevenLabs
                    ? sceneSoundSource.prepareElevenLabs(projectId, scene, progress)
                    : sceneSoundSource.prepare(projectId, scene, useGeneration, progress);
        }
        finally
        {
            soundJobs.decrementAndGet();
            // Other jobs' lines may have stood still for the whole batch (a voice engine
            // that left memory for the generator): their stall clock starts again here.
            touchSynthesis();
        }
    }

    /**
     * A scene job other than {@code sceneId}'s still has work to do ({@link #anotherJobBusy}, over
     * the {@link #pending} set). The sound generator asks as that scene's batch starts, and takes
     * fewer threads beside one. Any thread; no I/O.
     */
    private boolean anotherJobRunning(int sceneId)
    {
        synchronized (pending)
        {
            return anotherJobBusy(pending, sceneId);
        }
    }

    /**
     * Pure: a job other than {@code sceneId}'s is queued or running. The owner's rule: "A scene is
     * busy if there's still work to be done on it, and the work is queued." So every other job
     * counts from the moment it is queued until it ends, done or failed: one no thread has picked
     * up yet, one in its sound step (waiting for the generator or not), one making voices, one
     * mixing. What a job's {@link SceneStatus} says is deliberately not asked: on the phone a
     * batch that started right after another scene's batch read that scene as still in its sound
     * step, took all the threads, and the scene then made its voices beside it.
     *
     * @param queuedOrRunning the scene ids of the jobs that have not ended ({@link #pending})
     */
    static boolean anotherJobBusy(Collection<Integer> queuedOrRunning, int sceneId)
    {
        for (int job : queuedOrRunning)
        {
            if (job != sceneId)
            {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Synthesis (content-addressed clips + POV voice redirect)
    // ------------------------------------------------------------------

    /**
     * Synthesize every line whose content-keyed clip is missing, then return the
     * EXISTING clips in line order (a line whose synthesis FAILED is skipped, matching
     * the old glob-what-exists behavior). Blocks the job thread until all callbacks
     * land. Returns {@code null} when the scene is INCOMPLETE rather than failed -
     * synthesis stalled ({@link #SYNTHESIS_STALL_TIMEOUT_SECONDS} without progress) or
     * an utterance was dropped before finishing - so the caller must not bake.
     *
     * <p>{@code lang} is the SPEECH language (the active translation target when
     * translation is on, else the book language) and {@code translations} the matching
     * per-line spoken-text overlay (null = speak the original line). Both feed the
     * content-addressed clip key, so a language flip re-keys exactly the right clips.
     * Emotion is NEVER translated — it's a model instruction, passed verbatim.</p>
     *
     * <p>{@code generatedSounds} only places this VOICES phase on the job's progress bar
     * ({@link #jobProgress}).</p>
     *
     * <p><b>Premium modes are all or nothing:</b> the skip-a-failed-line rule never applies. A
     * failure recorded in {@code jobFailure}, a stall, or any line still without a non-empty
     * clip returns {@code null} with the failure in {@code jobFailure} (a ONE_OFF with code 0
     * when nothing else was recorded), so the caller bakes nothing and names the provider.</p>
     */
    private List<File> synthesizeMissingClips(Scene scene, List<CharacterLine> lines,
                                              List<StoryCharacter> roster, VoiceMode mode,
                                              String lang,
                                              @Nullable Map<Integer, String> translations,
                                              String audiobookName, File folder,
                                              boolean generatedSounds,
                                              @Nullable SceneAudioListener listener,
                                              JobFailure jobFailure)
    {
        List<File> clips = synthesizeMissingClipsOnce(scene, lines, roster, mode, lang,
                translations, audiobookName, folder, generatedSounds, listener, jobFailure);
        if (!VoicePreferences.isPremium(mode))
        {
            return clips;
        }
        // A premium page is all or nothing: a recorded failure, a stall, or ANY line whose clip
        // is missing or empty (an engine that said "done" without a file) means no page, never
        // "bake from what exists". The failure names the provider.
        if (jobFailure.get() != null)
        {
            return null;
        }
        if (clips == null || clips.size() != lines.size())
        {
            Log.e(TAG, "scene " + scene.getId() + ": " + mode + " left "
                    + (clips == null ? "lines outstanding" : (lines.size() - clips.size()) + " line(s) without a clip")
                    + " - not baking");
            jobFailure.record(PremiumFailure.oneOff(providerOf(mode), 0));
            return null;
        }
        return clips;
    }

    /** {@link #synthesizeMissingClips} before the premium all-or-nothing check. */
    private List<File> synthesizeMissingClipsOnce(Scene scene, List<CharacterLine> lines,
                                                  List<StoryCharacter> roster, VoiceMode mode,
                                                  String lang,
                                                  @Nullable Map<Integer, String> translations,
                                                  String audiobookName, File folder,
                                                  boolean generatedSounds,
                                                  @Nullable SceneAudioListener listener,
                                                  JobFailure jobFailure)
    {
        Map<String, StoryCharacter> byName = rosterByName(roster);

        // Resolve every line's voice + spoken text + clip name up front (also the bake
        // input order).
        List<String> clipNames = new ArrayList<>(lines.size());
        List<String> voices = new ArrayList<>(lines.size());
        List<SpokenInput> inputs = new ArrayList<>(lines.size());
        List<CharacterLine> toSynthesize = new ArrayList<>();
        List<Integer> synthIndices = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++)
        {
            CharacterLine line = lines.get(i);
            String voice = resolveVoice(line, scene, byName, mode);
            String spokenText = resolveSpokenText(line, translations);
            SpokenInput input = renderFor(mode, line, spokenText, translations != null);
            String clipName = AudioFileNames.clipFileName(
                    clipModeKey(mode), voice, lang, input.text, input.instructions);
            clipNames.add(clipName);
            voices.add(voice);
            inputs.add(input);
            File clip = new File(folder, clipName);
            if (!(clip.isFile() && clip.length() > 0))
            {
                toSynthesize.add(line);
                synthIndices.add(i);
            }
        }

        if (!toSynthesize.isEmpty())
        {
            // The TARGET locale filters the on-device voices when translating.
            if (mode == VoiceMode.ON_DEVICE && !awaitTtsInit(lang))
            {
                Log.e(TAG, "on-device TTS failed to initialize — nothing synthesized");
                return existingClips(folder, clipNames);
            }
            if (mode == VoiceMode.LOCAL_NEURAL && !localTtsRepository.awaitEngineLoaded())
            {
                // No bake: a page missing every new line would never be revisited.
                Log.e(TAG, "Supertonic model failed to load — not baking");
                return null;
            }
            if (mode == VoiceMode.KITTEN && !kittenTtsRepository.awaitEngineLoaded())
            {
                // Same as LOCAL_NEURAL: no bake rather than a page missing every new line.
                Log.e(TAG, "Kitten model failed to load — not baking");
                return null;
            }
            if (mode == VoiceMode.BG_NEURAL && !bgTtsRepository.awaitEngineLoaded())
            {
                // Same as LOCAL_NEURAL: no bake rather than a page missing every new line.
                Log.e(TAG, "Bulgarian model failed to load — not baking");
                return null;
            }
            if (VoicePreferences.isPremium(mode)
                    && !PremiumKeys.isReady(application, providerOf(mode)))
            {
                // No validated key: nothing is sent, and there is no fallback to another engine.
                // Only asked when a line needs voicing: a scene whose clips are all cached
                // bakes without a key.
                Log.e(TAG, mode + " has no validated key — nothing sent, not baking");
                jobFailure.record(PremiumFailure.keyMissing(providerOf(mode)));
                return null;
            }
            if (mode == VoiceMode.KITTEN)
            {
                scheduleKittenRelease();
            }
            if (mode == VoiceMode.BG_NEURAL)
            {
                scheduleBgRelease();
            }
            final CountDownLatch allLines = new CountDownLatch(toSynthesize.size());
            final AtomicInteger done = new AtomicInteger(0);
            final AtomicBoolean interrupted = new AtomicBoolean(false);
            final int total = toSynthesize.size();
            // The VOICES phase: the bar counts the lines to synthesize, the caption every
            // line of the scene (the ones whose clip was there count as done).
            final int sceneLines = lines.size();
            final java.util.function.BiConsumer<Integer, Integer> reportVoices = (piecesDone, piecesTotal) -> {
                int linesDone = done.get();
                reportStatus(scene.getId(), listener, Phase.VOICES,
                        jobProgress(Phase.VOICES,
                                2 * synthesisProgress(linesDone, piecesDone, piecesTotal, total),
                                generatedSounds),
                        application.getString(R.string.scene_caption_voices,
                                sceneLines - total + linesDone, sceneLines), false);
            };
            reportVoices.accept(0, 1);
            for (int j = 0; j < toSynthesize.size(); j++)
            {
                int lineIndex = synthIndices.get(j);
                String clipName = clipNames.get(lineIndex);
                String voice = voices.get(lineIndex);
                SpokenInput input = inputs.get(lineIndex);
                Runnable advance = () -> {
                    touchSynthesis();
                    done.incrementAndGet();
                    reportVoices.accept(0, 1);
                    allLines.countDown();
                };
                if (mode == VoiceMode.ON_DEVICE)
                {
                    synthesizeOnDevice(input.text, voice, audiobookName, clipName, advance,
                            interrupted);
                }
                else if (mode == VoiceMode.LOCAL_NEURAL)
                {
                    synthesizeLocal(input.text, voice, lang, new File(folder, clipName), advance);
                }
                else if (mode == VoiceMode.BG_NEURAL)
                {
                    synthesizeBg(input.text, voice, lang, new File(folder, clipName), advance);
                }
                else if (mode == VoiceMode.KITTEN)
                {
                    // Kitten lines run one at a time on the engine thread, so the line in flight
                    // is the (done+1)-th: its finished share moves the bar between lines.
                    synthesizeKitten(input.text, voice, lang, new File(folder, clipName), advance,
                            reportVoices);
                }
                else if (mode == VoiceMode.SONIOX || mode == VoiceMode.ELEVENLABS)
                {
                    // Premium: the provider's own budget, no fallback; a failure is the job's.
                    dispatchPremiumWithBudget(mode, input, voice, lang, folder, clipName,
                            1, advance, jobFailure);
                }
                else
                {
                    // OPENAI.
                    dispatchOpenAiWithBudget(input, voice, folder, clipName,
                            1, advance);
                }
            }
            // Everything is queued: that is activity too, so a job that starts waiting on
            // an idle engine isn't judged by a stale clock.
            touchSynthesis();
            if (!awaitWhileSynthesisProgresses(allLines))
            {
                Log.e(TAG, "synthesis stalled for " + SYNTHESIS_STALL_TIMEOUT_SECONDS
                        + "s with " + allLines.getCount() + " line(s) outstanding - not baking");
                return null;
            }
            if (interrupted.get())
            {
                Log.e(TAG, "scene " + scene.getId() + ": utterance(s) dropped before "
                        + "finishing - not baking");
                return null;
            }
        }
        return existingClips(folder, clipNames);
    }

    /** The clips that exist non-empty, in line order (existence == validity). */
    private static List<File> existingClips(File folder, List<String> clipNames)
    {
        List<File> clips = new ArrayList<>();
        for (String name : clipNames)
        {
            File clip = new File(folder, name);
            if (clip.isFile() && clip.length() > 0)
            {
                clips.add(clip);
            }
        }
        return clips;
    }

    /**
     * The voice a line is spoken with. Narrator lines in a first-person scene REDIRECT
     * to the scene's POV character's voice (dynamic — never copied); an unresolvable
     * POV name falls back to the Narrator's own voice. Every catalog engine (Supertonic, Kitten,
     * Soniox, ElevenLabs) uses the stored voice only when it is one of its own, else a stable
     * name-hashed gender-pool voice; OpenAI mode validates the stored voice against the OpenAI
     * pool exactly like the old path. Shared with the clip sweep ({@link LineClipSweeper}).
     */
    static String resolveVoice(CharacterLine line, Scene scene,
                               Map<String, StoryCharacter> byName, VoiceMode mode)
    {
        String speaker = line.getCharacterName();
        StoryCharacter character = null;
        if (NARRATOR.equals(speaker))
        {
            String pov = scene.getPovCharacterName();
            if (pov != null && !pov.trim().isEmpty())
            {
                character = byName.get(pov.trim());
            }
        }
        if (character == null && speaker != null)
        {
            character = byName.get(speaker);
        }
        String stored = character != null ? character.getVoice() : null;
        if (mode == VoiceMode.ON_DEVICE)
        {
            return stored != null && !stored.isEmpty() ? stored : "en-us-x-tpd-network";
        }
        if (mode == VoiceMode.LOCAL_NEURAL)
        {
            // A voice stored under another engine (OpenAI/Android) maps to a stable,
            // gender-appropriate Supertonic preset instead of one shared default.
            if (SupertonicVoices.isSupertonicVoice(stored))
            {
                return stored.trim();
            }
            String name = character != null ? character.getName() : speaker;
            String gender = character != null ? character.getGender() : null;
            return SupertonicVoices.defaultVoiceFor(name, gender, NARRATOR.equals(name));
        }
        if (mode == VoiceMode.KITTEN)
        {
            // Same contract as LOCAL_NEURAL, over the Kitten catalog.
            if (KittenVoices.isKittenVoice(stored))
            {
                return stored.trim();
            }
            String name = character != null ? character.getName() : speaker;
            String gender = character != null ? character.getGender() : null;
            return KittenVoices.defaultVoiceFor(name, gender, NARRATOR.equals(name));
        }
        if (mode == VoiceMode.BG_NEURAL)
        {
            // Same contract, over the Bulgarian catalog.
            if (BgTtsVoices.isBgVoice(stored))
            {
                return stored.trim();
            }
            String name = character != null ? character.getName() : speaker;
            String gender = character != null ? character.getGender() : null;
            return BgTtsVoices.defaultVoiceFor(name, gender, NARRATOR.equals(name));
        }
        if (mode == VoiceMode.SONIOX)
        {
            // Same contract again, over the Soniox catalog: never another engine's voice.
            if (SonioxVoices.isSonioxVoice(stored))
            {
                return stored.trim();
            }
            String name = character != null ? character.getName() : speaker;
            String gender = character != null ? character.getGender() : null;
            return SonioxVoices.defaultVoiceFor(name, gender, NARRATOR.equals(name));
        }
        if (mode == VoiceMode.ELEVENLABS)
        {
            if (ElevenLabsVoices.isElevenLabsVoice(stored))
            {
                return stored.trim();
            }
            String name = character != null ? character.getName() : speaker;
            String gender = character != null ? character.getGender() : null;
            return ElevenLabsVoices.defaultVoiceFor(name, gender, NARRATOR.equals(name));
        }
        // OPENAI.
        return VoicePreferences.isOpenAiVoice(stored) ? stored
                : VoicePreferences.defaultOpenAiVoice();
    }

    /**
     * What went wrong with a premium job's requests: the first account-level failure if there
     * is one (it decides what the scene says and stops the job's sending), else the first
     * failure. Written from the job thread, the retry thread and the provider's network thread.
     */
    static final class JobFailure
    {
        @Nullable
        private PremiumFailure failure;

        /** Keeps the first account-level failure, else the first failure. */
        synchronized void record(PremiumFailure f)
        {
            if (f == null)
            {
                return;
            }
            if (failure == null || (!failure.isAccountLevel() && f.isAccountLevel()))
            {
                failure = f;
            }
        }

        @Nullable
        synchronized PremiumFailure get()
        {
            return failure;
        }

        /** An account-level failure is recorded: no line of this job may be sent any more. */
        synchronized boolean hasAccountLevel()
        {
            return failure != null && failure.isAccountLevel();
        }
    }

    /** What an engine actually receives for a line: the clip key hashes exactly this. */
    static final class SpokenInput
    {
        final String text;
        @Nullable
        final String instructions;

        SpokenInput(String text, @Nullable String instructions)
        {
            this.text = text;
            this.instructions = instructions;
        }
    }

    /**
     * Renders the engine-specific input. Clip names at BOTH sites (synthesis + GC live
     * set) are keyed on this, so the two must never diverge. {@code translated} = the
     * spoken text comes from the translation overlay.
     */
    static SpokenInput renderFor(VoiceMode mode, CharacterLine line, String spokenText,
                                 boolean translated)
    {
        switch (mode)
        {
            case OPENAI:
                return new SpokenInput(spokenText, translated ? line.getEmotion()
                        : PerformanceTags.openAiInstructions(line.getEmotion(),
                                line.getPerformance()));
            case KITTEN:
                // [mood] prefix + inline performance markup; a translation gets the mood only.
                return new SpokenInput(PerformanceTags.kittenText(line.getMood(),
                        line.getPerformance(), spokenText, translated), null);
            case SONIOX:
                // The provider's own mood and event tags (English, in any language); a
                // translation gets the mood tag only; narration has neither.
                return new SpokenInput(PerformanceTags.sonioxText(line.getMood(),
                        line.getPerformance(), spokenText, translated), null);
            case ELEVENLABS:
                return new SpokenInput(PerformanceTags.elevenLabsText(line.getMood(),
                        line.getPerformance(), spokenText, translated), null);
            default:
                // ON_DEVICE / LOCAL_NEURAL / BG_NEURAL speak plain text.
                return new SpokenInput(spokenText, null);
        }
    }

    /**
     * The text a line is SPOKEN with — the one choke point of amendment D: the active
     * language's translation when a map is supplied, else the original line. A non-null
     * map with a missing entry returns null so the caller can abort rather than bake a
     * mixed-language page (impossible by construction after the all-or-nothing gate,
     * guarded anyway).
     */
    @Nullable
    private static String resolveSpokenText(CharacterLine line,
                                            @Nullable Map<Integer, String> translations)
    {
        if (translations == null)
        {
            return line.getLine();
        }
        return translations.get(line.getId());
    }

    static Map<String, StoryCharacter> rosterByName(List<StoryCharacter> roster)
    {
        Map<String, StoryCharacter> byName = new HashMap<>();
        if (roster != null)
        {
            for (StoryCharacter c : roster)
            {
                if (c != null && c.getName() != null)
                {
                    byName.put(c.getName(), c);
                }
            }
        }
        return byName;
    }

    /**
     * Acquire one slot of the global TTS budget (blocks the calling job/retry thread),
     * then dispatch. Every attempt holds exactly one permit from dispatch until its
     * terminal callback; retries release the permit while they wait out the backoff.
     */
    private void dispatchOpenAiWithBudget(SpokenInput input, String voice,
                                          File folder, String clipName, int attempt,
                                          Runnable advance)
    {
        try
        {
            // BOUNDED acquire: if the budget never frees (leaked permits, wedged
            // requests) the line fails instead of blocking a job thread forever —
            // a stuck thread would pin the scene id in the running set for good.
            if (!ttsPermits.tryAcquire(PER_LINE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            {
                Log.e(TAG, "TTS budget unavailable for " + clipName + " — line skipped");
                advance.run();
                return;
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            advance.run();
            return;
        }
        touchSynthesis();
        try
        {
            synthesizeOpenAi(input, voice, folder, clipName, attempt, advance);
        }
        catch (RuntimeException e)
        {
            // A synchronous dispatch failure must not leak the permit or the latch.
            Log.e(TAG, "TTS dispatch failed for " + clipName + ": " + e.getMessage());
            ttsPermits.release();
            advance.run();
        }
    }

    private void synthesizeOpenAi(SpokenInput input, String voice,
                                  File folder, String clipName, int attempt, Runnable advance)
    {
        // input.instructions is the model INSTRUCTION rendered by renderFor (never
        // translated; null for Narrator lines).
        gptApiRepository.getSpeech(input.text, voice, input.instructions,
                "tts_" + clipName, new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                try
                {
                    // Rate-limited (429) or transient server failure (5xx): back off and
                    // retry this line, releasing the permit for the wait so other lines
                    // keep flowing. Retry-After is honored when the server sends it.
                    if ((response.code() == 429 || response.code() >= 500)
                            && attempt < MAX_TTS_ATTEMPTS)
                    {
                        long delaySeconds = retryAfterSeconds(response, attempt);
                        Log.w(TAG, "TTS " + response.code() + " for " + clipName
                                + " — retrying in " + delaySeconds + "s (attempt "
                                + (attempt + 1) + "/" + MAX_TTS_ATTEMPTS + ")");
                        response.close();
                        ttsPermits.release();
                        touchSynthesis();
                        retryScheduler.schedule(
                                () -> dispatchOpenAiWithBudget(input, voice,
                                        folder, clipName, attempt + 1, advance),
                                delaySeconds, TimeUnit.SECONDS);
                        return; // advance runs when the retry chain terminates
                    }
                    // A 4xx/5xx body is error JSON, not audio — writing it would poison
                    // the content-addressed cache (existence == validity).
                    if (!response.isSuccessful())
                    {
                        Log.e(TAG, "TTS request for " + clipName + " failed with HTTP "
                                + response.code() + " (attempt " + attempt + ")");
                        response.close();
                        ttsPermits.release();
                        advance.run();
                        return;
                    }
                    File clip = new File(folder, clipName);
                    try (InputStream in = response.body().byteStream();
                         FileOutputStream out = new FileOutputStream(clip))
                    {
                        byte[] buffer = new byte[8192];
                        int read;
                        while ((read = in.read(buffer)) != -1)
                        {
                            out.write(buffer, 0, read);
                        }
                    }
                    catch (IOException io)
                    {
                        // Never leave a partial body behind (cache poisoning).
                        //noinspection ResultOfMethodCallIgnored
                        new File(folder, clipName).delete();
                        Log.e(TAG, "clip write failed for " + clipName + ": " + io.getMessage());
                    }
                    response.close();
                    ttsPermits.release();
                    advance.run();
                }
                catch (RuntimeException unexpected)
                {
                    // Belt-and-braces: a permit or the latch must never leak.
                    response.close();
                    ttsPermits.release();
                    advance.run();
                    throw unexpected;
                }
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                // Connection-level failure: OkHttp already retried the connection
                // (retryOnConnectionFailure). Terminal for this line.
                Log.e(TAG, "TTS request error for " + clipName + ": " + e.getMessage());
                ttsPermits.release();
                advance.run();
            }
        });
    }

    /**
     * Voices one line with a premium cloud engine on that provider's own budget
     * ({@link #premiumPermits}: {@link #PREMIUM_CONCURRENCY} in flight). Every attempt holds one
     * permit from dispatch to its callback; a retry gives it back while it waits. {@code advance}
     * runs exactly once per line, however the line ends: a clip, or a failure recorded in
     * {@code jobFailure} (the job then bakes nothing). Once an account-level failure is
     * recorded, a line not yet sent is never sent: it advances with no request.
     */
    private void dispatchPremiumWithBudget(VoiceMode mode, SpokenInput in, String voice, String lang,
                                           File folder, String clipName, int attempt,
                                           Runnable advance, JobFailure jobFailure)
    {
        final PremiumKeys.Provider provider = providerOf(mode);
        final PremiumVoiceEngine engine = premiumEngines.get(mode);
        final java.util.concurrent.Semaphore permits = premiumPermits.get(mode);
        if (jobFailure.hasAccountLevel())
        {
            advance.run();
            return;
        }
        if (engine == null || permits == null)
        {
            Log.e(TAG, "no " + mode + " engine — " + clipName + " not voiced");
            jobFailure.record(PremiumFailure.oneOff(provider, 0));
            advance.run();
            return;
        }
        try
        {
            // BOUNDED, like the OpenAI budget: a budget that never frees fails the line (and so
            // the scene) instead of pinning a job thread for good.
            if (!permits.tryAcquire(PER_LINE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            {
                Log.e(TAG, mode + " budget unavailable for " + clipName + " — the scene fails");
                jobFailure.record(PremiumFailure.oneOff(provider, 0));
                advance.run();
                return;
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            jobFailure.record(PremiumFailure.oneOff(provider, 0));
            advance.run();
            return;
        }
        // The wait for the permit may have outlasted another line's account-level failure.
        if (jobFailure.hasAccountLevel())
        {
            permits.release();
            advance.run();
            return;
        }
        touchSynthesis();
        // One terminal outcome per attempt, whichever thread reports it (the engine may answer
        // on this very thread, or throw after it answered): the permit and the line are settled once.
        final AtomicBoolean settled = new AtomicBoolean(false);
        try
        {
            engine.synthesize(in.text, voice, lang, new File(folder, clipName), new CloudTtsListener()
            {
                @Override
                public void onDone(File clip)
                {
                    if (!settled.compareAndSet(false, true))
                    {
                        return;
                    }
                    permits.release();
                    advance.run();
                }

                @Override
                public void onProgress()
                {
                    // A split line's piece arrived or is retried: the line is still working, so
                    // the stall watch must not give up on it (as Kitten's per-piece touch).
                    touchSynthesis();
                }

                @Override
                public void onFailed(PremiumFailure failure)
                {
                    if (!settled.compareAndSet(false, true))
                    {
                        return;
                    }
                    boolean retry = failure.kind == PremiumFailure.Kind.RETRYABLE
                            && attempt < PREMIUM_MAX_ATTEMPTS && !jobFailure.hasAccountLevel();
                    if (!retry)
                    {
                        // Recorded BEFORE the permit goes back: a job thread waiting for this
                        // permit must see an account-level failure the moment it gets it, or it
                        // sends its line to a rejected or empty account.
                        jobFailure.record(failure);
                    }
                    permits.release();
                    if (retry)
                    {
                        long delay = premiumRetryDelaySeconds(failure, attempt);
                        Log.w(TAG, mode + " HTTP " + failure.httpCode + " for " + clipName
                                + " — retrying in " + delay + "s (attempt " + (attempt + 1) + "/"
                                + PREMIUM_MAX_ATTEMPTS + ")");
                        touchSynthesis();
                        retryScheduler.schedule(() -> dispatchPremiumWithBudget(mode, in, voice, lang,
                                        folder, clipName, attempt + 1, advance, jobFailure),
                                delay, TimeUnit.SECONDS);
                        return; // advance runs when the retry chain ends
                    }
                    Log.e(TAG, mode + " failed for " + clipName + ": " + failure.kind
                            + " (HTTP " + failure.httpCode + ", attempt " + attempt + ")");
                    advance.run();
                }
            });
        }
        catch (RuntimeException e)
        {
            // A synchronous dispatch failure must not leak the permit or the line.
            Log.e(TAG, mode + " dispatch failed for " + clipName + ": " + e.getClass().getSimpleName());
            if (settled.compareAndSet(false, true))
            {
                jobFailure.record(PremiumFailure.oneOff(provider, 0));
                permits.release();
                advance.run();
            }
        }
    }

    /**
     * Pure: how long a premium RETRYABLE failure waits before {@code attempt + 1}. The server's
     * {@code Retry-After} wins (already clamped 1..60 s); else 2·2^(attempt-1) s, capped at 30 s.
     */
    static long premiumRetryDelaySeconds(PremiumFailure f, int attempt)
    {
        if (f.retryAfterSeconds > 0)
        {
            return f.retryAfterSeconds;
        }
        return Math.min(2L << (Math.max(1, attempt) - 1), 30);
    }

    /** The premium provider a premium voice mode runs on. */
    static PremiumKeys.Provider providerOf(VoiceMode mode)
    {
        if (mode == VoiceMode.SONIOX)
        {
            return PremiumKeys.Provider.SONIOX;
        }
        if (mode == VoiceMode.ELEVENLABS)
        {
            return PremiumKeys.Provider.ELEVENLABS;
        }
        throw new IllegalArgumentException(mode + " is not a premium voice mode");
    }

    /** Server-suggested wait (Retry-After seconds) or exponential fallback (2·2^attempt s). */
    private static long retryAfterSeconds(Response response, int attempt)
    {
        String header = response.header("Retry-After");
        if (header != null)
        {
            try
            {
                long parsed = Long.parseLong(header.trim());
                return Math.max(1, Math.min(parsed, 60));
            }
            catch (NumberFormatException ignored)
            {
                // HTTP-date form (rare) — fall through to the exponential default.
            }
        }
        return Math.min(2L << (attempt - 1), 30); // 2s, 4s, 8s, ... capped at 30s
    }

    private void synthesizeOnDevice(String spokenText, String voice, String audiobookName,
                                    String clipName, Runnable advance, AtomicBoolean interrupted)
    {
        ttsRepository.speakCharacterLine(spokenText, voice, audiobookName, clipName,
                new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
                // A line starting is progress: its own stall clock starts now, not at
                // queue time.
                touchSynthesis();
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                advance.run();
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.e(TAG, "on-device TTS error for " + clipName + ": " + s);
                advance.run();
            }

            @Override
            public void OnUtteranceStopped(String s)
            {
                Log.w(TAG, "on-device TTS dropped " + clipName + " before finishing");
                interrupted.set(true);
                advance.run();
            }
        });
    }

    private void synthesizeLocal(String spokenText, String voice, String lang, File clip,
                                 Runnable advance)
    {
        localTtsRepository.synthesizeToFile(spokenText, voice, lang, clip, new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
                // Lines queue behind other jobs' lines on the one engine thread: starting
                // is progress, so the stall clock measures from here, not from queue time.
                touchSynthesis();
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                advance.run();
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.e(TAG, "Supertonic TTS error for " + s);
                advance.run();
            }
        });
    }

    /**
     * Synthesis progress on a 0..0.5 scale (twice it is the 0..1 done of the VOICES phase
     * that {@link #jobProgress} places on the job's bar): {@code linesDone} finished lines
     * plus the finished share of the line in flight, so a multi-piece Kitten line moves
     * the bar piece by piece. Pure, JVM-tested.
     */
    static double synthesisProgress(int linesDone, int piecesDone, int piecesTotal, int totalLines)
    {
        if (totalLines <= 0)
        {
            return 0;
        }
        double partial = piecesTotal > 0 ? Math.min(1.0, (double) piecesDone / piecesTotal) : 0;
        return Math.min(0.5, 0.5 * (linesDone + partial) / totalLines);
    }

    private void synthesizeBg(String spokenText, String voice, String lang, File clip, Runnable advance)
    {
        bgTtsRepository.synthesizeToFile(spokenText, voice, lang, clip, new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
                // One engine thread for all jobs: starting is progress (see synthesizeLocal).
                touchSynthesis();
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                advance.run();
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.e(TAG, "Bulgarian TTS error for " + s);
                advance.run();
            }
        });
    }

    private void synthesizeKitten(String spokenText, String voice, String lang, File clip,
                                  Runnable advance,
                                  java.util.function.BiConsumer<Integer, Integer> pieceProgress)
    {
        kittenTtsRepository.synthesizeToFile(spokenText, voice, lang, clip, new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
                // One engine thread for all jobs: starting is progress (see synthesizeLocal).
                touchSynthesis();
            }

            @Override
            public void OnUtteranceProgress(String s, int piecesDone, int piecesTotal)
            {
                // A long line is several ~1-min pieces: each finished piece is progress, so a
                // multi-minute utterance never trips the stall timeout and the scene's bar moves.
                touchSynthesis();
                pieceProgress.accept(piecesDone, piecesTotal);
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                advance.run();
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.e(TAG, "Kitten TTS error for " + s);
                advance.run();
            }
        });
    }

    /**
     * The voice mode a job actually runs in (see {@link #resolveEffectiveMode}). Readiness is
     * probed only for the preferred engine.
     */
    private VoiceMode effectiveMode(VoiceMode preferred, String speechLang)
    {
        VoiceMode mode = probeEffectiveMode(preferred, speechLang);
        if (mode != preferred)
        {
            Log.w(TAG, preferred + " → " + mode + " for " + speechLang + (mode == VoiceMode.BG_NEURAL
                    ? " (\"Use a dedicated Bulgarian voice model\" is on and its model is installed)"
                    : " (unsupported device, model missing or language unsupported)"));
        }
        return mode;
    }

    /** {@link #effectiveMode} without the log line: also asked for OTHER projects by the clip sweep. */
    private VoiceMode probeEffectiveMode(VoiceMode preferred, String speechLang)
    {
        boolean localReady = preferred == VoiceMode.LOCAL_NEURAL && localTtsRepository.isReady(speechLang);
        boolean kittenReady = preferred == VoiceMode.KITTEN && kittenTtsRepository.isReady(speechLang);
        boolean bgReady = VoicePreferences.prefersBulgarianModel(application, preferred, speechLang)
                && bgTtsRepository.isReady(speechLang);
        return resolveEffectiveMode(preferred, localReady, kittenReady, bgReady);
    }

    /**
     * Pure: LOCAL_NEURAL without {@code localReady} (Supertonic model missing / language not
     * one of its 31) and KITTEN without {@code kittenReady} (device unsupported / model
     * missing / non-English) fall back to the Android engine for the whole job.
     */
    static VoiceMode resolveEffectiveMode(VoiceMode preferred, boolean localReady, boolean kittenReady)
    {
        return resolveEffectiveMode(preferred, localReady, kittenReady, false);
    }

    /**
     * Pure: as {@link #resolveEffectiveMode(VoiceMode, boolean, boolean)}, but first an on-device MODEL
     * choice (LOCAL_NEURAL or KITTEN) becomes BG_NEURAL when {@code bgReady}: the switch "Use a
     * dedicated Bulgarian voice model" is on and the speech is Bulgarian
     * ({@link VoicePreferences#prefersBulgarianModel}), and the Bulgarian model is installed on a
     * supported device. Without it the old rules apply (Supertonic speaks Bulgarian too; Kitten falls
     * back to the Android engine). {@code bgReady} for any other preferred mode is ignored.
     */
    static VoiceMode resolveEffectiveMode(VoiceMode preferred, boolean localReady, boolean kittenReady,
                                          boolean bgReady)
    {
        if (bgReady && (preferred == VoiceMode.LOCAL_NEURAL || preferred == VoiceMode.KITTEN))
        {
            return VoiceMode.BG_NEURAL;
        }
        if (preferred == VoiceMode.LOCAL_NEURAL && !localReady)
        {
            return VoiceMode.ON_DEVICE;
        }
        if (preferred == VoiceMode.KITTEN && !kittenReady)
        {
            return VoiceMode.ON_DEVICE;
        }
        return preferred;
    }

    /**
     * Pure: the modes whose clips {@link #gcOrphanClips} keeps live — the job's effective mode
     * PLUS the user's preferred one. A job that fell back (model missing / re-downloading,
     * unsupported language for this run) must never evict the preferred engine's clips.
     */
    static Set<VoiceMode> gcLiveModes(VoiceMode preferred, VoiceMode effective)
    {
        return gcLiveModes(preferred, effective, null, false);
    }

    /**
     * Pure: {@link #gcLiveModes(VoiceMode, VoiceMode)}, plus BG_NEURAL whenever the Bulgarian model is
     * the preferred engine's voice for {@code speechLang} ({@link VoicePreferences#prefersBulgarianModel},
     * with the stored switch as {@code bgEnabled}): a job that fell back while that model is missing or
     * re-downloading must not evict its clips. With the switch off its clips are orphans like any other.
     */
    static Set<VoiceMode> gcLiveModes(VoiceMode preferred, VoiceMode effective, @Nullable String speechLang,
                                      boolean bgEnabled)
    {
        Set<VoiceMode> modes = EnumSet.of(effective);
        modes.add(preferred);
        if (VoicePreferences.prefersBulgarianModel(preferred, speechLang, bgEnabled))
        {
            modes.add(VoiceMode.BG_NEURAL);
        }
        return modes;
    }

    /**
     * The voice-mode component of a clip's content key. LOCAL_NEURAL / KITTEN also carry the model
     * identity and sampling settings (bundle/decoder, steps/threads, seed) so changing any of them re-keys local clips. MUST be used
     * by BOTH the synthesis path and {@link #gcOrphanClips}'s live set — a mismatch makes the
     * GC delete freshly synthesized clips.
     */
    static String clipModeKey(VoiceMode mode)
    {
        switch (mode)
        {
            case LOCAL_NEURAL:
                return mode.name() + "/" + LocalTtsRepository.CLIP_KEY;
            case KITTEN:
                return mode.name() + "/" + KittenTtsRepository.CLIP_KEY;
            case BG_NEURAL:
                return mode.name() + "/" + BgTtsRepository.CLIP_KEY;
            case SONIOX:
                return mode.name() + "/" + SonioxTtsRepository.CLIP_KEY;
            case ELEVENLABS:
                return mode.name() + "/" + ElevenLabsTtsRepository.CLIP_KEY;
            default:
                // ON_DEVICE, OPENAI.
                return mode.name();
        }
    }

    /** Blocks until the shared TTS engine is ready for {@code lang}; false on failure. */
    private boolean awaitTtsInit(String lang)
    {
        final CountDownLatch ready = new CountDownLatch(1);
        final boolean[] ok = new boolean[1];
        ttsRepository.initTTS(lang, new TtsInitListener()
        {
            @Override
            public void OnInitSuccess()
            {
                ok[0] = true;
                ready.countDown();
            }

            @Override
            public void OnInitFailure()
            {
                ready.countDown();
            }
        });
        return awaitQuietly(ready, 30) && ok[0];
    }

    // ------------------------------------------------------------------
    // Translation (Phase 6, amendment D) — one blocking call per scene
    // ------------------------------------------------------------------

    /**
     * Translate one scene's lines into {@code targetLang} and persist the overlay —
     * BLOCKING on the job thread (the call is a gpt-6.2-sol reasoning completion, awaited
     * up to {@link #TRANSLATION_TIMEOUT_SECONDS}). ALL-OR-NOTHING per the
     * {@link SceneTranslationParser} contract: an HTTP failure, timeout, or incomplete
     * parse persists NOTHING and returns an error for the caller to abort the job with.
     * On success the {@link LineTranslation} rows land first, then the scene's new
     * glossary renderings merge into the carried-forward glossary (first rendering wins).
     *
     * @return null on success, else a human-readable failure reason
     */
    @Nullable
    private String translateSceneBlocking(int projectId, Scene scene,
                                          List<CharacterLine> lines,
                                          ProjectWithMetadata metadata, String targetLang)
    {
        List<TranslationLine> inputs = new ArrayList<>(lines.size());
        Set<Integer> expectedIds = new HashSet<>();
        for (CharacterLine line : lines)
        {
            inputs.add(new TranslationLine(line.getId(), line.getCharacterName(), line.getLine()));
            expectedIds.add(line.getId());
        }
        String bookContext = buildBookContext(metadata);
        String glossaryJson = translationRepository.getGlossaryJsonSync(projectId, targetLang);

        final CountDownLatch done = new CountDownLatch(1);
        final String[] content = new String[1];
        final String[] error = new String[1];
        gptApiRepository.translateScene(targetLang, bookContext, scene.getDescription(),
                glossaryJson, inputs, new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                try
                {
                    if (!response.isSuccessful())
                    {
                        error[0] = "HTTP " + response.code();
                    }
                    else
                    {
                        content[0] = extractAssistantContent(response);
                        if (content[0] == null)
                        {
                            error[0] = "unusable completion response";
                        }
                    }
                }
                finally
                {
                    response.close();
                    done.countDown();
                }
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                error[0] = "request error: " + e.getMessage();
                done.countDown();
            }
        });
        if (!awaitQuietly(done, TRANSLATION_TIMEOUT_SECONDS))
        {
            return "timed out after " + TRANSLATION_TIMEOUT_SECONDS + "s";
        }
        if (error[0] != null)
        {
            return error[0];
        }

        SceneTranslationParser.Result result =
                SceneTranslationParser.parse(content[0], expectedIds);
        if (!result.complete)
        {
            // Reject the WHOLE scene — never persist a subset (parser contract).
            Log.e(TAG, "scene " + scene.getId() + " translation incomplete: " + result.problems);
            return "incomplete translation (" + result.problems.size() + " problem(s))";
        }
        List<LineTranslation> rows = new ArrayList<>(result.translationsById.size());
        for (Map.Entry<Integer, String> entry : result.translationsById.entrySet())
        {
            rows.add(new LineTranslation(entry.getKey(), targetLang, entry.getValue()));
        }
        translationRepository.persistSceneTranslationsSync(rows);
        if (!result.glossaryAdditions.isEmpty())
        {
            translationRepository.mergeGlossarySync(projectId, targetLang,
                    result.glossaryAdditions);
        }
        return null;
    }

    /** One-line book context for the translation prompt: title/author (+ genre when known). */
    private static String buildBookContext(ProjectWithMetadata metadata)
    {
        String title = metadata.audiobookData.getBookTitle();
        String author = metadata.audiobookData.getAuthor();
        String genre = metadata.audiobookData.getGenre();
        StringBuilder context = new StringBuilder();
        if (title != null && !title.trim().isEmpty())
        {
            context.append(title.trim());
        }
        if (author != null && !author.trim().isEmpty())
        {
            context.append(context.length() > 0 ? " by " : "by ").append(author.trim());
        }
        if (genre != null && !genre.trim().isEmpty())
        {
            context.append(context.length() > 0 ? " " : "").append("(genre: ")
                    .append(genre.trim()).append(")");
        }
        return context.toString();
    }

    /**
     * The assistant message content of a chat completion {@link Response}, or null when
     * it is unusable — same rules as {@code ProcessTextFileViewModel#extractAssistantContent}:
     * missing/unparsable body, an error payload, no choices, a length-truncated
     * finish_reason (unrepairable structured output), or a missing message.
     */
    @Nullable
    private static String extractAssistantContent(Response response)
    {
        try
        {
            if (response == null || response.body() == null)
            {
                return null;
            }
            String jsonBody = response.body().string();
            GptChatResponse gptResponse = new Gson().fromJson(jsonBody, GptChatResponse.class);

            if (gptResponse == null || gptResponse.hasError()
                    || gptResponse.getChoices() == null || gptResponse.getChoices().isEmpty())
            {
                return null;
            }
            if ("length".equals(gptResponse.getChoices().get(0).getFinish_reason()))
            {
                return null;
            }
            if (gptResponse.getChoices().get(0).getMessage() == null)
            {
                return null;
            }
            return gptResponse.getChoices().get(0).getMessage().getContent();
        }
        catch (Exception e)
        {
            Log.d(TAG, "extractAssistantContent error: " + e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Orphan GC
    // ------------------------------------------------------------------

    /**
     * The orphan sweep of the audiobook folder, on the job thread before each scene job
     * ({@link LineClipSweeper#sweep}): a clip goes only when NO project produces it any more,
     * because every project imported under the same audiobook name keeps its clips in this
     * folder. {@code jobModes} are this job's own project's: its effective AND the user's
     * preferred mode ({@link #gcLiveModes}), exactly as the job captured them. Every other
     * project gets the same rule for ITS speech language (a job of that project would fall back
     * for a language its engine cannot speak), so its clips are kept as its own jobs keep them.
     */
    private void gcOrphanClips(int projectId, File folder, Set<VoiceMode> jobModes,
                               VoiceMode preferredMode, @Nullable String activeLang)
    {
        LineClipSweeper.sweep(database, folder, projectId, (id, bookLang) -> id == projectId
                ? jobModes
                : gcLiveModes(preferredMode,
                        probeEffectiveMode(preferredMode, activeLang != null ? activeLang : bookLang),
                        activeLang != null ? activeLang : bookLang,
                        VoicePreferences.isBgModelEnabled(application)));
    }

    /** The scene whose span contains {@code startByte} (the line-membership tie-break). */
    @Nullable
    static Scene sceneContaining(List<Scene> scenes, long startByte)
    {
        if (scenes != null)
        {
            for (Scene s : scenes)
            {
                if (s.getStartOffset() <= startByte && startByte < s.getEndOffset())
                {
                    return s;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Ambience (single scene == whole page, closed edges)
    // ------------------------------------------------------------------

    /**
     * Where each byte of the scene is heard on its page: the voiced lines' byte spans with their clips'
     * measured durations when every line has its clip (clip {@code i} is line {@code i}, see
     * {@link #existingClips}), else the scene spread evenly over the page. Times the scene's timed sounds.
     */
    static AnchorClock anchorClock(Scene scene, List<CharacterLine> lines, long[] clipDurationsUs,
                                   long pageDurationUs)
    {
        if (lines != null && lines.size() == clipDurationsUs.length && !lines.isEmpty())
        {
            long[] starts = new long[lines.size()], ends = new long[lines.size()];
            for (int i = 0; i < lines.size(); i++)
            {
                starts[i] = lines.get(i).getStartOffset();
                ends[i] = lines.get(i).getEndOffset();
            }
            AnchorClock byLine = AnchorClock.fromLines(starts, ends, clipDurationsUs);
            if (byLine != null)
            {
                return byLine;
            }
        }
        return AnchorClock.proportional(scene.getStartOffset(), scene.getEndOffset(), pageDurationUs);
    }

    /**
     * {@code clock} with the sentence cuts of the voiced lines that a timed layer points INSIDE of heard where
     * that line's clip pauses ({@link PauseFinder}). Only those clips are decoded, under {@code bakeLock} (the
     * caller holds it: decoders are scarce). A line that cannot be read or decoded stays interpolated; nothing
     * here fails the render.
     */
    private AnchorClock pauseSnapped(int projectId, Scene scene, AnchorClock clock, List<CharacterLine> lines,
                                     List<File> clips, List<SoundscapeInputBuilder.LayerSpec> layers)
    {
        if (clock == null || lines == null || clips == null || lines.size() != clips.size()
                || clock.lineCount() != lines.size())
        {
            return clock;   // the proportional clock: no clip is one line
        }
        List<Long> anchors = new ArrayList<>();
        for (SoundscapeInputBuilder.LayerSpec layer : layers)
        {
            CueTiming t = layer.getTiming();
            if (t == null) { continue; }
            for (long[] at : t.getAt()) { anchors.add(at[1]); }
            if (t.getFrom() != null) { anchors.add(t.getFrom()[0]); }
            if (t.getUntil() != null) { anchors.add(t.getUntil()[1]); }
        }
        if (anchors.isEmpty())
        {
            return clock;
        }
        List<Long> bytes = new ArrayList<>(), times = new ArrayList<>();
        int decoded = 0;
        for (int i = 0; i < lines.size(); i++)
        {
            long start = lines.get(i).getStartOffset(), end = lines.get(i).getEndOffset();
            boolean inside = false;
            for (long a : anchors)
            {
                inside |= a > start + AnchorClock.SNAP_TOLERANCE_BYTES && a < end - AnchorClock.SNAP_TOLERANCE_BYTES;
            }
            if (!inside) { continue; }
            try
            {
                String text = bookSourceRepository.readSpan(projectId, start, end);
                if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length != end - start) { continue; }
                long[] cuts = com.nimbusbg.audiobookcanvas.data.extraction.ChainUnits.sentenceCutBytes(text);
                if (cuts.length == 0) { continue; }
                PcmSupport.Pcm pcm = PcmSupport.decode(clips.get(i));
                if (pcm == null) { continue; }
                decoded++;
                long dur = (i + 1 < lines.size() ? clock.lineStartUs(i + 1) : clock.getTotalUs()) - clock.lineStartUs(i);
                long[][] snaps = PauseFinder.lineSnaps(start, end, clock.lineStartUs(i), dur, cuts,
                        PauseFinder.innerPauses(pcm.samples, pcm.channelCount, pcm.sampleRate));
                for (int k = 0; k < snaps[0].length; k++)
                {
                    bytes.add(snaps[0][k]);
                    times.add(snaps[1][k]);
                }
            }
            catch (Exception e)
            {
                Log.w(TAG, "scene " + scene.getId() + ": line " + i + " stays interpolated: " + e.getMessage());
            }
        }
        if (decoded > 0)
        {
            Log.i(TAG, "scene " + scene.getId() + ": " + bytes.size() + " sentence end(s) in " + decoded
                    + " clip(s) placed at their pauses");
        }
        long[] b = new long[bytes.size()], t = new long[times.size()];
        for (int k = 0; k < b.length; k++)
        {
            b[k] = bytes.get(k);
            t[k] = times.get(k);
        }
        return clock.withSnaps(b, t);
    }

    /**
     * This scene's resolved layers composed into one page-length ambience WAV. The
     * window mapping is trivially exact: the page IS the scene, so we feed the builder
     * one "line" spanning the whole scene with the whole page's duration — the scene's
     * byte span maps to [0, pageDurationUs] and both edges are CLOSED, which makes
     * {@link BedSegmentPlanner} fade the beds in and out at the page boundaries.
     *
     * <p>A failed render is a page without ambience (ambience is optional), with one exception: an
     * ElevenLabs plan whose sound was forgotten since the sound step
     * ({@link SceneSoundSource#writeElevenLabsLayers}) throws, so the job bakes no page.</p>
     *
     * @throws PremiumFailureException {@code ONE_OFF} for ElevenLabs: a sound the layers point at is gone
     */
    @Nullable
    private File renderAmbienceForScene(int projectId, Scene scene, long pageDurationUs, AnchorClock clock,
                                        SceneSoundSource.Plan sounds, List<CharacterLine> lines,
                                        List<File> clips) throws PremiumFailureException
    {
        if (pageDurationUs <= 0)
        {
            return null;
        }
        if (!sounds.elevenLabs)
        {
            return renderAmbience(projectId, scene, pageDurationUs, clock, sounds, null, lines, clips);
        }
        // ElevenLabs: the sounds' lock is held from the checked layer write to the end of the
        // render, so "Regenerate ElevenLabs sounds" cannot delete a sound between them. Taken AFTER
        // bakeLock (the caller holds it), never before: a purchase holds this lock and never the
        // bake lock, so the two cannot wait for each other.
        ElevenLabsSoundRepository.holdSounds();
        try
        {
            List<SceneLayer> written;
            try
            {
                // Throws a ONE_OFF failure when a sound the layers would point at is gone; outside
                // the render's catch-all on purpose, which would turn it into a page without it.
                written = sceneSoundSource.writeElevenLabsLayers(projectId, scene, sounds.outcome);
            }
            catch (RuntimeException e)
            {
                Log.w(TAG, "scene " + scene.getId() + ": could not write its ElevenLabs layers"
                        + " - page bakes without ambience: " + e.getMessage());
                return null;
            }
            return renderAmbience(projectId, scene, pageDurationUs, clock, sounds, written, lines, clips);
        }
        finally
        {
            ElevenLabsSoundRepository.releaseSounds();
        }
    }

    /**
     * {@link #renderAmbienceForScene}'s render. {@code written}: the layers the caller has just
     * written (ElevenLabs), else null (they are written or read here).
     */
    @Nullable
    private File renderAmbience(int projectId, Scene scene, long pageDurationUs, AnchorClock clock,
                                SceneSoundSource.Plan sounds, @Nullable List<SceneLayer> written,
                                List<CharacterLine> lines, List<File> clips)
    {
        try
        {
            ambienceLibraryRepository.ensureSeeded();

            List<SceneLayer> rows;
            if (written != null)
            {
                rows = written;
            }
            else if (sounds.useGeneration)
            {
                // The job wrote these layers before its voices, minutes ago, and a project-wide
                // PACK resolution may have replaced them since (the end of extraction, another
                // job's self-heal below). So they are written again and rendered as written,
                // not as read back. No self-heal here: no rows means no sound could be made for
                // this scene, and the heal would hand it (and every other scene of the book,
                // generated layers included) pack layers.
                rows = sceneSoundSource.writeLayersForSource(projectId, scene, true, sounds.outcome);
            }
            else
            {
                rows = database.sceneLayerDao().getLayersForScene(scene.getId());
                if ((rows == null || rows.isEmpty())
                        && !database.ambienceAssetDao().getOwnedBundledAssets().isEmpty())
                {
                    // Self-heal (same as the old per-block path): resolve once, re-read.
                    soundscapeResolutionRepository.resolveProjectSoundscapeSync(projectId);
                    rows = database.sceneLayerDao().getLayersForScene(scene.getId());
                }
            }
            if (rows == null || rows.isEmpty())
            {
                Log.w(TAG, "scene " + scene.getId() + " has no resolved layers — page bakes without ambience");
                return null;
            }

            Map<Integer, AmbienceAsset> assetsById = new HashMap<>();
            for (AmbienceAsset asset : database.ambienceAssetDao().getBundled())
            {
                assetsById.put(asset.getId(), asset);
            }
            for (AmbienceAsset asset : database.ambienceAssetDao().getForProject(projectId))
            {
                assetsById.put(asset.getId(), asset);
            }

            boolean oneShotsEnabled = SoundscapePreferences.areOneShotsEnabled(application);
            int userBedVolume = SoundscapePreferences.getBedVolume(application);
            int userOneShotVolume = SoundscapePreferences.getOneShotVolume(application);

            List<SoundscapeInputBuilder.LayerSpec> layers = new ArrayList<>();
            for (SceneLayer row : rows)
            {
                boolean isOneShot = "ONESHOT".equals(row.getRole());
                if (isOneShot && !oneShotsEnabled)
                {
                    continue;
                }
                AmbienceAsset asset = assetsById.get(row.getAssetId());
                File assetFile = asset != null
                        ? ambienceLibraryRepository.resolveBundledFile(asset) : null;
                if (assetFile == null)
                {
                    Log.w(TAG, "layer of asset " + row.getAssetId() + " unresolvable — skipped");
                    continue;
                }
                int volume = scaleVolume(row.getVolume(),
                        isOneShot ? userOneShotVolume : userBedVolume,
                        isOneShot ? SoundscapePreferences.DEFAULT_ONESHOT_VOLUME
                                  : SoundscapePreferences.DEFAULT_BED_VOLUME);
                layers.add(new SoundscapeInputBuilder.LayerSpec(
                        assetFile.getAbsolutePath(), row.getRole(), volume,
                        row.getOneshotFrequencyPerMin(), row.getSeed(),
                        CueTiming.fromJson(row.getTimingJson())));
            }

            // A sound timed at a sentence INSIDE a voiced line plays in the pause after it, not at a time
            // guessed from the text.
            clock = pauseSnapped(projectId, scene, clock, lines, clips, layers);

            String sceneText = bookSourceRepository.readSpan(
                    projectId, scene.getStartOffset(), scene.getEndOffset());
            List<SoundscapeInputBuilder.SceneSpec> specs = new ArrayList<>();
            specs.add(new SoundscapeInputBuilder.SceneSpec(
                    scene.getStartOffset(), scene.getEndOffset(), layers));
            List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                    scene.getStartOffset(), new String[]{sceneText},
                    new long[]{pageDurationUs}, specs, clock);

            List<SoundscapeInput> oneshots = new ArrayList<>();
            List<BedSegmentPlanner.BedWindow> bedWindows = new ArrayList<>();
            for (SoundscapeInputBuilder.SceneWindow window : windows)
            {
                oneshots.addAll(window.getOneshots());
                for (SoundscapeInputBuilder.LayerSpec bed : window.getBedLayers())
                {
                    // a layered bed plays from / until the sentence that says so, faded there
                    bedWindows.add(SoundscapeInputBuilder.bedWindowFor(bed, window, clock));
                }
            }
            List<BedSegmentPlanner.BedSegment> segments =
                    BedSegmentPlanner.plan(bedWindows, pageDurationUs);

            File workDir = renderWorkDirFor(scene.getId());
            deleteRenderWorkDir(scene.getId());
            return ambienceRenderRepository.renderAmbienceTrack(
                    segments, oneshots, pageDurationUs, workDir);
        }
        catch (Exception e)
        {
            // Ambience is optional by contract — a narration-only page beats no page.
            Log.w(TAG, "ambience render failed for scene " + scene.getId()
                    + " — page bakes without ambience: " + e.getMessage());
            return null;
        }
    }

    private static int scaleVolume(int layerVolume, int userVolume, int referenceDefault)
    {
        if (referenceDefault <= 0)
        {
            return SoundscapePreferences.clampVolume(layerVolume);
        }
        return SoundscapePreferences.clampVolume(
                (int) Math.round(layerVolume * (double) userVolume / referenceDefault));
    }

    private File renderWorkDirFor(int sceneId)
    {
        return new File(application.getCacheDir(),
                "soundscape" + File.separator + "scene_" + sceneId);
    }

    private void deleteRenderWorkDir(int sceneId)
    {
        File dir = renderWorkDirFor(sceneId);
        File[] files = dir.listFiles();
        if (files != null)
        {
            for (File f : files)
            {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private static void publishCopy(File from, File to)
    {
        try
        {
            java.nio.file.Files.copy(from.toPath(), to.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        catch (IOException e)
        {
            Log.w(TAG, "publishCopy failed — page keeps its previous audio: " + e.getMessage());
        }
    }

    private void touchSynthesis()
    {
        lastSynthesisActivity.set(SystemClock.elapsedRealtime());
    }

    /**
     * Waits for every line for as long as synthesis keeps making progress somewhere;
     * false once {@link #SYNTHESIS_STALL_TIMEOUT_SECONDS} pass with no activity.
     */
    private boolean awaitWhileSynthesisProgresses(CountDownLatch allLines)
    {
        final long stallMillis = TimeUnit.SECONDS.toMillis(SYNTHESIS_STALL_TIMEOUT_SECONDS);
        while (true)
        {
            try
            {
                if (allLines.await(5, TimeUnit.SECONDS))
                {
                    return true;
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return false;
            }
            int soundJobsNow = soundJobs.get();
            if (soundJobsNow > 0)
            {
                // The clock starts again when the last of them is through.
                touchSynthesis();
            }
            long quiet = SystemClock.elapsedRealtime() - lastSynthesisActivity.get();
            if (synthesisStalled(quiet, stallMillis, soundJobsNow))
            {
                return false;
            }
        }
    }

    /**
     * Pure: synthesis counts as stalled after {@code stallMillis} without any line activity,
     * unless a job is in its sound step ({@code soundJobs} > 0): generating, or waiting for
     * the generator, which can stay silent for minutes and holds the voice engines up.
     */
    static boolean synthesisStalled(long quietMillis, long stallMillis, int soundJobs)
    {
        return soundJobs <= 0 && quietMillis > stallMillis;
    }

    private static boolean awaitQuietly(CountDownLatch latch, long seconds)
    {
        try
        {
            return latch.await(seconds, TimeUnit.SECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void fireProgress(@Nullable SceneAudioListener listener, double fraction)
    {
        if (listener != null)
        {
            listener.onProgress(Math.max(0, Math.min(1, fraction)));
        }
    }

    private static void fireEnd(@Nullable SceneAudioListener listener, File pageFile)
    {
        if (listener != null)
        {
            listener.onEnd(pageFile);
        }
    }

    private static void fireError(@Nullable SceneAudioListener listener, String message)
    {
        if (listener != null)
        {
            listener.onError(message);
        }
    }
}
