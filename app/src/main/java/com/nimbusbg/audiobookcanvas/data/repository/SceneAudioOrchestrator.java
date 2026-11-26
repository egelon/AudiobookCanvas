package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.analysis.BedSegmentPlanner;
import com.nimbusbg.audiobookcanvas.data.analysis.SceneTranslationParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeInputBuilder;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.TranslationLine;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.PerformanceTags;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.TranslationPreferences;
import com.nimbusbg.audiobookcanvas.util.KittenVoices;
import com.nimbusbg.audiobookcanvas.util.SupertonicVoices;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * <b>synthesize missing clips → render the scene's ambience → bake the page → publish</b>.
 *
 * <p>A process-wide singleton with a SMALL job pool ({@link #SCENE_JOB_PARALLELISM}):
 * several scenes' network-bound synthesis overlaps, while every ambience render + bake
 * serializes on one lock (MediaCodec is the scarce resource). OpenAI TTS concurrency is
 * globally bounded by a fair semaphore ({@link #MAX_CONCURRENT_TTS} in-flight requests
 * across ALL jobs) and 429/5xx responses retry with Retry-After/exponential backoff —
 * the rate-limit guard that makes parallel generation safe. Both drivers share this
 * queue — the processing pass (auto-generate on scene readiness,
 * {@code GenerationPreferences}) and the review screen's manual button — and the
 * pending-set dedup means a scene can never run twice concurrently. Running scenes'
 * 0..1 progress is observable via {@link #getSceneProgress} (the scene list's per-row
 * determinate progress bar).</p>
 *
 * <p><b>Clips are content-addressed</b> ({@link AudioFileNames#clipFileName}): the name
 * is a digest of voiceMode|voice|lang|text|instructions — text/instructions exactly as the
 * engine receives them ({@link #renderFor}) — so every stale-making change simply
 * stops matching and no coupled purge is needed. {@link #gcOrphanClips} sweeps the
 * audiobook folder before each job: content-keyed clips no current line produces,
 * ALL legacy {@code textBlock_*_Line_*.mp3} clips, and the obsolete {@code .voice_mode}
 * marker are deleted.</p>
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
    /** Generous wait for the per-scene translation completion (a gpt-5.4 reasoning call). */
    private static final long TRANSLATION_TIMEOUT_SECONDS = 240;
    /**
     * Every supported translation target — the GC live set keeps ALL of these
     * languages' clips warm (plus the original), so toggling translation or switching
     * language never loses warm clips ("switching back is free").
     */
    private static final String[] TRANSLATION_TARGET_LANGS = {
            TranslationPreferences.LANGUAGE_BULGARIAN,
            TranslationPreferences.LANGUAGE_FRENCH
    };

    private static volatile SceneAudioOrchestrator instance;

    private final Application application;
    private final AudiobookProjectDatabase database;
    private final MediaStorageRepository mediaStorageRepository;
    private final PageBakeRepository pageBakeRepository;
    private final AmbienceLibraryRepository ambienceLibraryRepository;
    private final AmbienceRenderRepository ambienceRenderRepository;
    private final SoundscapeResolutionRepository soundscapeResolutionRepository;
    private final BookSourceRepository bookSourceRepository;
    private final GptApiRepository gptApiRepository;
    private final TtsRepository ttsRepository;
    private final LocalTtsRepository localTtsRepository;
    private final KittenTtsRepository kittenTtsRepository;
    private final TranslationRepository translationRepository;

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
     * The global TTS budget: acquired (blocking, on a job thread) before every OpenAI
     * TTS dispatch and released when its terminal callback lands, so at most
     * {@link #MAX_CONCURRENT_TTS} requests are in flight process-wide — the rate-limit
     * guard for parallel scene generation.
     */
    private final java.util.concurrent.Semaphore ttsPermits =
            new java.util.concurrent.Semaphore(MAX_CONCURRENT_TTS, true);
    /** Last time any line started, finished, or was dispatched/retried (elapsedRealtime). */
    private final AtomicLong lastSynthesisActivity = new AtomicLong(SystemClock.elapsedRealtime());
    /** Serializes ambience render + page bake across the job pool. */
    private final Object bakeLock = new Object();
    /** Scene ids queued or running — a second enqueue of the same scene is a no-op. */
    private final Set<Integer> pending = new HashSet<>();
    /** Mirrors {@code pending}: jobStarted where an id is added, jobFinished where removed. */
    private final IdleNotifier idleNotifier = new IdleNotifier();
    /** A Kitten engine release is already waiting for the queue to go idle. */
    private final AtomicBoolean kittenReleaseScheduled = new AtomicBoolean(false);
    /**
     * Per-scene 0..1 progress of ACTIVELY-RUNNING jobs (not merely queued — with a
     * small job pool a queue entry can wait minutes, and an indicator that long reads
     * as stuck). Guarded by its own monitor; the LiveData below publishes snapshots
     * throttled to whole-percent steps so the scene list isn't re-bound per encode
     * chunk. What the scene rows' determinate progress bars show.
     */
    private final Map<Integer, Double> runningProgress = new HashMap<>();
    private final androidx.lifecycle.MutableLiveData<Map<Integer, Double>> sceneProgress =
            new androidx.lifecycle.MutableLiveData<>(new HashMap<>());

    /** Progress/result callbacks; every method may be called on the job thread. */
    public interface SceneAudioListener
    {
        void onProgress(double fraction);

        void onEnd(File pageFile);

        void onError(String message);
    }

    private SceneAudioOrchestrator(Application application)
    {
        this.application = application;
        this.database = AudiobookProjectDatabase.getInstance(application);
        this.mediaStorageRepository = new MediaStorageRepository(application);
        this.pageBakeRepository = new PageBakeRepository(application);
        this.ambienceLibraryRepository = new AmbienceLibraryRepository(application);
        this.ambienceRenderRepository = new AmbienceRenderRepository(application);
        this.soundscapeResolutionRepository = new SoundscapeResolutionRepository(application);
        this.bookSourceRepository = new BookSourceRepository(application);
        this.gptApiRepository = new GptApiRepository(application);
        this.ttsRepository = new TtsRepository(application);
        this.localTtsRepository = new LocalTtsRepository(application);
        this.kittenTtsRepository = new KittenTtsRepository(application);
        this.translationRepository = new TranslationRepository(application);
    }

    public static SceneAudioOrchestrator getInstance(Application application)
    {
        if (instance == null)
        {
            synchronized (SceneAudioOrchestrator.class)
            {
                if (instance == null)
                {
                    instance = new SceneAudioOrchestrator(application);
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
     */
    public void enqueueScene(int projectId, int sceneId, boolean force,
                             @Nullable SceneAudioListener listener)
    {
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
                synchronized (pending)
                {
                    pending.remove(sceneId);
                }
                idleNotifier.jobFinished();
            }
        });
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

    private void markRunning(int sceneId, boolean isRunning)
    {
        synchronized (runningProgress)
        {
            if (isRunning)
            {
                runningProgress.put(sceneId, 0.0);
            }
            else
            {
                runningProgress.remove(sceneId);
            }
            sceneProgress.postValue(new HashMap<>(runningProgress));
        }
    }

    /**
     * Publish one running scene's progress AND forward it to the job's own listener.
     * Publishes only when the whole-percent value changed (or on completion), so the
     * observing list re-binds at most ~100 times per scene.
     */
    private void reportProgress(int sceneId, @Nullable SceneAudioListener listener, double fraction)
    {
        double clamped = Math.max(0, Math.min(1, fraction));
        synchronized (runningProgress)
        {
            Double previous = runningProgress.get(sceneId);
            if (previous != null)
            {
                boolean percentChanged = (int) (previous * 100) != (int) (clamped * 100);
                if (percentChanged || clamped >= 1.0)
                {
                    runningProgress.put(sceneId, clamped);
                    sceneProgress.postValue(new HashMap<>(runningProgress));
                }
            }
        }
        fireProgress(listener, clamped);
    }

    /**
     * Per-scene 0..1 progress of the ACTIVELY-running jobs — drives the per-row
     * determinate progress bar on the scene list (queued-but-waiting scenes are
     * absent). Snapshot semantics: each emission is an immutable-by-convention copy.
     */
    public androidx.lifecycle.LiveData<Map<Integer, Double>> getSceneProgress()
    {
        return sceneProgress;
    }

    /**
     * Auto-generate entry point: queue every scene that is READY (all overlapping
     * chunks done, per {@code SceneReadiness}) with {@code force=false}, so scenes
     * whose page already exists are skipped almost for free. Callers gate on
     * {@code GenerationPreferences.isAutoGenerateAudio} and must already be on a
     * background thread (the readiness computation does sync DB reads).
     */
    public void enqueueReadyScenes(int projectId)
    {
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
            fireError(listener, "Scene or project not found");
            return;
        }
        String audiobookName = metadata.project.getOutput_audiobook_path();
        String bookLang = metadata.audiobookData.getLanguage();
        // Captured ONCE per job (null = translation off): drives the translation step,
        // the spoken text, the clip keys' lang component, and the page file's name.
        String activeLang = activeLang();
        VoiceMode preferredMode = VoicePreferences.getVoiceMode(application);
        VoiceMode mode = effectiveMode(preferredMode, activeLang != null ? activeLang : bookLang);

        List<CharacterLine> lines = database.characterLineDao()
                .getLinesInRangeSync(projectId, scene.getStartOffset(), scene.getEndOffset());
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
        List<Scene> allScenes = database.sceneDao().getScenesByProjectIdSync(projectId);

        // Sweep stale audio BEFORE reusing anything: orphaned content keys, all legacy
        // block-named clips, and the obsolete voice-mode marker. The preferred engine's
        // clips stay live too, so a temporary fallback never evicts them.
        gcOrphanClips(projectId, folder, gcLiveModes(preferredMode, mode), bookLang, roster,
                allScenes);

        // 1) Synthesize every line whose clip is missing (warm clips are free).
        List<File> clipsInOrder = synthesizeMissingClips(
                scene, lines, roster, mode, speechLang, translations,
                audiobookName, folder, listener);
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

        // 2) Real per-clip durations -> page length.
        long pageDurationUs = 0;
        for (File clip : clipsInOrder)
        {
            pageDurationUs += pageBakeRepository.getDurationUs(clip);
        }

        // 3+4) Ambience render + single-pass bake, SERIALIZED across the job pool:
        // MediaCodec decoder/encoder instances are a scarce device resource, and the
        // lock also keeps the soundscape-resolution self-heal race-free.
        final String musicRelPath = "AudiobookCanvas" + File.separator + audiobookName;
        File bakedFile = new File(folder, "baked_" + pageFile.getName());
        final String[] bakeError = new String[1];
        synchronized (bakeLock)
        {
            File ambienceWav = SoundscapePreferences.isEnabled(application)
                    ? renderAmbienceForScene(projectId, scene, pageDurationUs)
                    : null;

            List<File> inputs = PageBakeRepository.excludeOutputFile(clipsInOrder, pageFile);
            inputs = PageBakeRepository.excludeOutputFile(inputs, bakedFile);
            final CountDownLatch bakeDone = new CountDownLatch(1);
            pageBakeRepository.bakePage(inputs, ambienceWav, bakedFile, new MixingProcessListener()
            {
                @Override
                public void onProgress(double progress)
                {
                    // Synthesis filled 0..0.5; the bake fills the rest.
                    reportProgress(sceneId, listener, 0.5 + progress * 0.5);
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
        publishCopy(bakedFile, pageFile);
        try
        {
            mediaStorageRepository.moveFileToMusicDirectory(bakedFile, musicRelPath);
        }
        catch (IOException ex)
        {
            // Non-fatal: the in-app page (player + preview) is already published.
            Log.e(TAG, "Music-directory export failed: " + ex.getMessage());
        }
        reportProgress(sceneId, listener, 1.0);
        fireEnd(listener, pageFile);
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
     */
    private List<File> synthesizeMissingClips(Scene scene, List<CharacterLine> lines,
                                              List<StoryCharacter> roster, VoiceMode mode,
                                              String lang,
                                              @Nullable Map<Integer, String> translations,
                                              String audiobookName, File folder,
                                              @Nullable SceneAudioListener listener)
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
            if (mode == VoiceMode.KITTEN)
            {
                scheduleKittenRelease();
            }
            final CountDownLatch allLines = new CountDownLatch(toSynthesize.size());
            final AtomicInteger done = new AtomicInteger(0);
            final AtomicBoolean interrupted = new AtomicBoolean(false);
            final int total = toSynthesize.size();
            for (int j = 0; j < toSynthesize.size(); j++)
            {
                int lineIndex = synthIndices.get(j);
                String clipName = clipNames.get(lineIndex);
                String voice = voices.get(lineIndex);
                SpokenInput input = inputs.get(lineIndex);
                Runnable advance = () -> {
                    touchSynthesis();
                    reportProgress(scene.getId(), listener,
                            synthesisProgress(done.incrementAndGet(), 0, 1, total));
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
                else if (mode == VoiceMode.KITTEN)
                {
                    // Kitten lines run one at a time on the engine thread, so the line in flight
                    // is the (done+1)-th: its finished share moves the bar between lines.
                    synthesizeKitten(input.text, voice, lang, new File(folder, clipName), advance,
                            (piecesDone, piecesTotal) -> reportProgress(scene.getId(), listener,
                                    synthesisProgress(done.get(), piecesDone, piecesTotal, total)));
                }
                else
                {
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
     * POV name falls back to the Narrator's own voice. OpenAI mode validates the stored
     * voice against the OpenAI pool exactly like the old path.
     */
    private String resolveVoice(CharacterLine line, Scene scene,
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
        return VoicePreferences.isOpenAiVoice(stored) ? stored
                : VoicePreferences.defaultOpenAiVoice();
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
            default:
                // ON_DEVICE / LOCAL_NEURAL speak plain text.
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

    private static Map<String, StoryCharacter> rosterByName(List<StoryCharacter> roster)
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
     * A scene job's 0..0.5 synthesis progress (synthesis is the first half; the bake the
     * second): {@code linesDone} finished lines plus the finished share of the line in
     * flight, so a multi-piece Kitten line moves the bar piece by piece. Pure, JVM-tested.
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
        boolean localReady = preferred == VoiceMode.LOCAL_NEURAL && localTtsRepository.isReady(speechLang);
        boolean kittenReady = preferred == VoiceMode.KITTEN && kittenTtsRepository.isReady(speechLang);
        VoiceMode mode = resolveEffectiveMode(preferred, localReady, kittenReady);
        if (mode != preferred)
        {
            Log.w(TAG, preferred + " unavailable for " + speechLang + " (unsupported device, model "
                    + "missing or language unsupported) — using the Android TTS engine for this job");
        }
        return mode;
    }

    /**
     * Pure: LOCAL_NEURAL without {@code localReady} (Supertonic model missing / language not
     * one of its 31) and KITTEN without {@code kittenReady} (device unsupported / model
     * missing / non-English) fall back to the Android engine for the whole job.
     */
    static VoiceMode resolveEffectiveMode(VoiceMode preferred, boolean localReady, boolean kittenReady)
    {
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
        Set<VoiceMode> modes = EnumSet.of(effective);
        modes.add(preferred);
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
            default:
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
     * BLOCKING on the job thread (the call is a gpt-5.4 reasoning completion, awaited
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
     * Delete every audio file in the audiobook folder that no CURRENT line produces:
     * content-keyed clips whose key no line yields under {@code liveModes} (the job's
     * effective AND the user's preferred mode — {@link #gcLiveModes}) and their voices
     * (voice changes, speaker reassignments, text/direction edits, user mode flips all
     * land here; a temporary engine fallback does not), ALL legacy block-named clips, and the obsolete {@code .voice_mode} marker.
     * Scene pages are never touched. Runs on the job thread before each scene job —
     * the live set is PROJECT-wide, so one scene's sweep can't eat another's clips.
     *
     * <p><b>Every language stays warm:</b> per line the live set holds the
     * original-language key ({@code bookLang} + the line's own text) PLUS, for each
     * supported translation target, the translated key whenever a translation row
     * exists — so toggling translation or switching language never evicts the other
     * languages' clips ("switching back is free"). Voice resolution (incl. the
     * Narrator→POV redirect) is language-independent and shared across all keys.</p>
     */
    private void gcOrphanClips(int projectId, File folder, Set<VoiceMode> liveModes,
                               String bookLang, List<StoryCharacter> roster, List<Scene> allScenes)
    {
        File[] files = folder.listFiles();
        if (files == null || files.length == 0)
        {
            return;
        }
        List<CharacterLine> allLines = database.characterLineDao()
                .getLinesInRangeSync(projectId, 0, Long.MAX_VALUE);
        // One project-wide overlay load per supported target language (lineId → text).
        Map<String, Map<Integer, String>> translationsByLang = new HashMap<>();
        for (String targetLang : TRANSLATION_TARGET_LANGS)
        {
            translationsByLang.put(targetLang, translationRepository
                    .getTranslationsForRangeSync(projectId, 0, Long.MAX_VALUE, targetLang));
        }
        Map<String, StoryCharacter> byName = rosterByName(roster);
        Set<String> live = new HashSet<>();
        if (allLines != null)
        {
            for (CharacterLine line : allLines)
            {
                Scene owner = sceneContaining(allScenes, line.getStartOffset());
                Scene scene = owner != null ? owner : new Scene(projectId, 0, 0, 0);
                for (VoiceMode mode : liveModes)
                {
                    String voice = resolveVoice(line, scene, byName, mode);
                    SpokenInput orig = renderFor(mode, line, line.getLine(), false);
                    live.add(AudioFileNames.clipFileName(
                            clipModeKey(mode), voice, bookLang, orig.text, orig.instructions));
                    for (String targetLang : TRANSLATION_TARGET_LANGS)
                    {
                        String translated = translationsByLang.get(targetLang).get(line.getId());
                        if (translated != null)
                        {
                            SpokenInput tin = renderFor(mode, line, translated, true);
                            live.add(AudioFileNames.clipFileName(
                                    clipModeKey(mode), voice, targetLang, tin.text, tin.instructions));
                        }
                    }
                }
            }
        }
        int removed = 0;
        for (File f : files)
        {
            String name = f.getName();
            boolean orphanClip = AudioFileNames.isClipFileName(name) && !live.contains(name);
            boolean legacyClip = TextBlock.isLineAudioFileName(name);
            boolean staleMarker = VoicePreferences.CLIP_CACHE_MODE_MARKER.equals(name);
            if ((orphanClip || legacyClip || staleMarker) && f.delete())
            {
                removed++;
            }
        }
        if (removed > 0)
        {
            Log.d(TAG, "gcOrphanClips: removed " + removed + " stale file(s)");
        }
    }

    /** The scene whose span contains {@code startByte} (the line-membership tie-break). */
    @Nullable
    private static Scene sceneContaining(List<Scene> scenes, long startByte)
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
     * This scene's resolved layers composed into one page-length ambience WAV. The
     * window mapping is trivially exact: the page IS the scene, so we feed the builder
     * one "line" spanning the whole scene with the whole page's duration — the scene's
     * byte span maps to [0, pageDurationUs] and both edges are CLOSED, which makes
     * {@link BedSegmentPlanner} fade the beds in and out at the page boundaries.
     */
    @Nullable
    private File renderAmbienceForScene(int projectId, Scene scene, long pageDurationUs)
    {
        if (pageDurationUs <= 0)
        {
            return null;
        }
        try
        {
            ambienceLibraryRepository.ensureSeeded();

            List<SceneLayer> rows = database.sceneLayerDao().getLayersForScene(scene.getId());
            if ((rows == null || rows.isEmpty())
                    && !database.ambienceAssetDao().getOwnedBundledAssets().isEmpty())
            {
                // Self-heal (same as the old per-block path): resolve once, re-read.
                soundscapeResolutionRepository.resolveProjectSoundscapeSync(projectId);
                rows = database.sceneLayerDao().getLayersForScene(scene.getId());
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
                    Log.w(TAG, "layer " + row.getId() + " unresolvable — skipped");
                    continue;
                }
                int volume = scaleVolume(row.getVolume(),
                        isOneShot ? userOneShotVolume : userBedVolume,
                        isOneShot ? SoundscapePreferences.DEFAULT_ONESHOT_VOLUME
                                  : SoundscapePreferences.DEFAULT_BED_VOLUME);
                layers.add(new SoundscapeInputBuilder.LayerSpec(
                        assetFile.getAbsolutePath(), row.getRole(), volume,
                        row.getOneshotFrequencyPerMin(), row.getSeed()));
            }

            String sceneText = bookSourceRepository.readSpan(
                    projectId, scene.getStartOffset(), scene.getEndOffset());
            List<SoundscapeInputBuilder.SceneSpec> specs = new ArrayList<>();
            specs.add(new SoundscapeInputBuilder.SceneSpec(
                    scene.getStartOffset(), scene.getEndOffset(), layers));
            List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                    scene.getStartOffset(), new String[]{sceneText},
                    new long[]{pageDurationUs}, specs);

            List<SoundscapeInput> oneshots = new ArrayList<>();
            List<BedSegmentPlanner.BedWindow> bedWindows = new ArrayList<>();
            for (SoundscapeInputBuilder.SceneWindow window : windows)
            {
                oneshots.addAll(window.getOneshots());
                for (SoundscapeInputBuilder.LayerSpec bed : window.getBedLayers())
                {
                    bedWindows.add(new BedSegmentPlanner.BedWindow(
                            bed.getFilePath(), bed.getVolume(),
                            window.getStartUs(), window.getEndUs(),
                            window.isOpenAtStart(), window.isOpenAtEnd()));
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
            long quiet = SystemClock.elapsedRealtime() - lastSynthesisActivity.get();
            if (quiet > stallMillis)
            {
                return false;
            }
        }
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
