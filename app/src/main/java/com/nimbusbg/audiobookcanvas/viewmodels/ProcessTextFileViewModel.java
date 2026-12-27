package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.content.Intent;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.repository.BgTtsRepository;
import com.nimbusbg.audiobookcanvas.data.repository.CloudLlmRepository;
import com.nimbusbg.audiobookcanvas.data.repository.ModelActivity;
import com.nimbusbg.audiobookcanvas.util.BatteryReserve;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.CastUpdateListener;
import com.nimbusbg.audiobookcanvas.data.listeners.FileOperationListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.RosterListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.listeners.VoiceNameProvider;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.data.analysis.LlmSceneAnalyzer;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;
import com.nimbusbg.audiobookcanvas.data.analysis.ChunkExtractionParser;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BookSourceRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.ProcessingStateRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator;
import com.nimbusbg.audiobookcanvas.data.repository.SceneRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenModelRepository;
import com.nimbusbg.audiobookcanvas.util.GenerationPreferences;
import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeResolutionRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TextFileRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;
import com.nimbusbg.audiobookcanvas.services.ProcessingController;
import com.nimbusbg.audiobookcanvas.services.ProcessingService;

import androidx.core.content.ContextCompat;
import com.nimbusbg.audiobookcanvas.util.CastChangeEvent;
import com.nimbusbg.audiobookcanvas.util.ChunkingPreferences;
import com.nimbusbg.audiobookcanvas.util.ParagraphBreaks;
import com.nimbusbg.audiobookcanvas.util.RetryBackoff;
import com.nimbusbg.audiobookcanvas.util.ProcessingServiceStop;
import com.nimbusbg.audiobookcanvas.util.RunGeneration;
import com.nimbusbg.audiobookcanvas.util.SoundGenPolicy;
import com.nimbusbg.audiobookcanvas.util.SoundGenSupport;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.SpanResolver;
import com.nimbusbg.audiobookcanvas.util.ElevenLabsVoices;
import com.nimbusbg.audiobookcanvas.util.BgTtsVoices;
import com.nimbusbg.audiobookcanvas.util.KittenVoices;
import com.nimbusbg.audiobookcanvas.util.SonioxVoices;
import com.nimbusbg.audiobookcanvas.util.SupertonicVoices;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Response;


/**
 * Drives per-project text processing as a STRICTLY SEQUENTIAL, one-chunk-at-a-time pipeline.
 * For each TextBlock in ascending-id order it makes ONE unified extraction call
 * ({@code extractChunk}) that returns {@code book_profile}, {@code cast},
 * {@code scene_breakdown} and {@code ner_block} together, then fans the parsed result out to
 * persistence: apply the reconciled cast ({@code applyCastUpdate}), attribute the block's lines
 * via NER with minting disabled ({@code persistNerResult(..., false)}), and persist scenes with
 * open-scene carry-forward. Cast and scenes are best-effort; NER is essential. The genre reasoning
 * and open scene are carried across chunks in-memory and written through to
 * {@code ProjectProcessingState} on every successful chunk so a run can resume.
 *
 * <p>There is no parallelism and no sweep/reconciliation barrier any more.</p>
 */
public class ProcessTextFileViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final TextFileRepository fileRepository;
    private final GptApiRepository gptApiRepository;
    private final TtsRepository ttsRepository;
    private final BookSourceRepository bookSourceRepository;
    private final SceneRepository sceneRepository;
    private final ProcessingStateRepository processingStateRepository;
    // Phase 4 soundscape: once extraction of all chunks completes, bind each scene's stored
    // sound_cues to owned-bundle assets (persisting SceneLayer rows). Seeding + the owned-catalog
    // read happen inside the resolution repository.
    private final SoundscapeResolutionRepository soundscapeResolutionRepository;
    // Asked whether the sound-generation model is installed (the automatic-audio genre gate).
    private final SoundGenModelRepository soundGenModelRepository;

    // --- Scene analysis (Task 10) state ---
    // BookSource id for this project's immutable source (resolved by ensureSourceThenProcess);
    // -1 until known. Scenes are persisted against it.
    private int bookSourceId = -1;
    // The scene left open at the end of the previously-processed chunk, carried forward so a
    // scene spanning chunks becomes one Scene. Advanced ONLY when a chunk succeeds, so a chunk
    // retry re-uses the same carried-over open scene.
    private LlmSceneAnalyzer.OpenScene openScene = null;

    // In-memory mirror of the persisted carry-forward genre state (source of truth during a
    // run, written through to ProjectProcessingState on every successful chunk). Restored from
    // the DB in ensureSourceThenProcess on resume; reset in startProcessing for a fresh run.
    private String genreLabel = null;
    private double genreConfidence = 0;
    private String genreReasoning = "";
    // Upper bound on the carried-forward genre_reasoning. The prompt tells the model to EXTEND
    // the running reasoning each chunk, so it grows unboundedly across a long book; when it
    // exceeds this we keep only the most-recent tail (see applyBookProfile).
    private static final int MAX_GENRE_REASONING_CHARS = 4000;

    // In-memory mirror of the book-level narration POV (first_person/third_person/mixed).
    // Deliberately NOT part of ProjectProcessingState: AudiobookData.narration_pov is its
    // durable home, and after a process death the mirror simply refills from the next
    // chunk's book_profile. Folded in applyBookProfile; written through only on change.
    private String narrationPov = null;

    // Stable handler instance so the notification's Stop action can stop this driver
    // (registered with ProcessingController on start, cleared on teardown).
    private final Runnable stopHandler = this::stopCharacterRequests;

    private ArrayList<String> textChunks;
    private boolean isProcessingStarted;
    private boolean isErrorRetryStarted;
    private ArrayList<String> voices;
    private ArrayList<TextBlockWithData> textBlocks;
    private final int projectId;

    private LiveData<ProjectWithTextBlocks> currentProjectWithTextBlocks;
    private MutableLiveData<Boolean> ttsInitStatus = new MutableLiveData<>();

    // --- Sequential driver state ---
    private volatile boolean stopped = false;
    private int attemptsMade = 0;            // failures for the CURRENT chunk (reset on success)
    private int maxRetries = 0;              // read once per start from ChunkingPreferences
    private int totalChunks = 0;
    private long chunkStartMillis = 0L;      // SystemClock.elapsedRealtime() at chunk entry
    private long totalChunkMillis = 0L;      // accumulated time of successfully timed chunks
    private int timedChunks = 0;             // number of chunks contributing to the ETA average
    private final ScheduledExecutorService backoffExecutor =
            Executors.newSingleThreadScheduledExecutor();

    // Resolves a voice name for newly minted cast members / canonical characters.
    // Assigned in the constructor (after ttsRepository) to satisfy definite-assignment.
    private final VoiceNameProvider voiceNameProvider;
    // Monotonic counter so gender-matched OpenAI voices round-robin across characters
    // (distinct same-gender characters get distinct voices) instead of all picking the first.
    private final AtomicInteger openAiVoiceSeq = new AtomicInteger(0);

    // --- New progress / ETA / halt LiveData ---
    private final MutableLiveData<int[]> progress = new MutableLiveData<>();
    private final MutableLiveData<Long> etaMillis = new MutableLiveData<>();
    private final MutableLiveData<Integer> halted = new MutableLiveData<>();
    private final MutableLiveData<Integer> currentlyProcessing = new MutableLiveData<>();
    // Null unless automatic scene audio is waiting for the book's genre to settle; then
    // SoundGenPolicy.SETTLE_CHUNKS. Written only by postSoundsDeferred.
    private final MutableLiveData<Integer> soundsDeferredUntilChunk = new MutableLiveData<>();
    // Scene list for the review UI (Phase 3 scene flip); lazily bound to the DAO LiveData.
    private LiveData<List<Scene>> scenes;

    public TextToSpeech tts;

    public boolean isProcessingStarted()
    {
        return isProcessingStarted;
    }

    public boolean isErrorRetryStarted()
    {
        return isErrorRetryStarted;
    }

    public void setDialogueStartChar(char start)
    {
        fileRepository.setDialogueStartChar(start);
        gptApiRepository.setDialogueStartChar(start);
    }

    public void insertTextBlocks(int projID, InsertedItemListener listener)
    {
        databaseRepository.insertTextBlocks(projID, textChunks, null, listener);
    }

    public void setDialogueEndChar(char end)
    {
        fileRepository.setDialogueEndChar(end);
        gptApiRepository.setDialogueEndChar(end);
    }

    public ArrayList<String> getTextChunks()
    {
        return textChunks;
    }

    public int getNumberTextChunks()
    {
        return textChunks.size();
    }

    public void setTextChunks(ArrayList<String> textChunks)
    {
        this.textChunks = textChunks;
    }

    public ProcessTextFileViewModel(@NonNull Application application, int proj_id)
    {
        super(application);
        this.projectId = proj_id;

        databaseRepository = new AudiobookRepository(application);
        fileRepository = new TextFileRepository(application);
        gptApiRepository = new GptApiRepository(application);
        ttsRepository = new TtsRepository(application);
        bookSourceRepository = new BookSourceRepository(application);
        sceneRepository = new SceneRepository(application);
        processingStateRepository = new ProcessingStateRepository(application);
        soundscapeResolutionRepository = new SoundscapeResolutionRepository(application);
        soundGenModelRepository = new SoundGenModelRepository(application);
        // Auto-assign a gender-appropriate voice from the ACTIVE engine's catalog (OpenAI,
        // Supertonic, Kitten, Soniox or ElevenLabs, round-robin so same-gender characters
        // differ); the Android engine falls back to a random on-device voice.
        final BgTtsRepository bgTtsRepository = new BgTtsRepository(application);
        voiceNameProvider = (gender) ->
        {
            VoiceMode mode = VoicePreferences.getVoiceMode(application);
            // A Bulgarian book read by the Bulgarian model gets that model's voices (reads file sizes:
            // the provider runs on the database executor).
            String bookLang = chainLanguage();
            if (VoicePreferences.prefersBulgarianModel(application, mode, bookLang) && bgTtsRepository.isReady(bookLang))
            {
                return BgTtsVoices.voiceForGender(gender, openAiVoiceSeq.getAndIncrement());
            }
            if (mode == VoiceMode.OPENAI)
            {
                return VoicePreferences.openAiVoiceForGender(gender, openAiVoiceSeq.getAndIncrement());
            }
            if (mode == VoiceMode.LOCAL_NEURAL)
            {
                return SupertonicVoices.voiceForGender(gender, openAiVoiceSeq.getAndIncrement());
            }
            if (mode == VoiceMode.KITTEN)
            {
                return KittenVoices.voiceForGender(gender, openAiVoiceSeq.getAndIncrement());
            }
            if (mode == VoiceMode.SONIOX)
            {
                return SonioxVoices.voiceForGender(gender, openAiVoiceSeq.getAndIncrement());
            }
            if (mode == VoiceMode.ELEVENLABS)
            {
                return ElevenLabsVoices.voiceForGender(gender, openAiVoiceSeq.getAndIncrement());
            }
            // ON_DEVICE.
            return ttsRepository.getRandomVoiceName();
        };
        ttsInitStatus.postValue(false);
        currentProjectWithTextBlocks = databaseRepository.getProjectWithTextBlocksById(proj_id);
    }

    public LiveData<Boolean> getTtsInitStatus()
    {
        if(ttsInitStatus.getValue() == false)
        {
            waitForTTS();
        }
        return ttsInitStatus;
    }

    private void waitForTTS()
    {
        String languageISOCode = currentProjectWithTextBlocks.getValue().audiobookData.getLanguage();
        ttsRepository.initTTS(languageISOCode, new TtsInitListener()
        {
            @Override
            public void OnInitSuccess()
            {
                ttsInitStatus.postValue(true); // Update LiveData
            }

            @Override
            public void OnInitFailure()
            {
                ttsInitStatus.postValue(false); // Handle failure
            }
        });
    }

    public void chunkInputFile(String fileContents, FileOperationListener listener) {
        fileRepository.GetSanitisedChunks(fileContents, listener);
    }

    public LiveData<ProjectWithTextBlocks> getProjectWithTextBlocks()
    {
        return currentProjectWithTextBlocks;
    }

    /** Active (non-tombstoned) cast for this project — drives the "Cast so far" panel. */
    public LiveData<List<StoryCharacter>> getActiveCharacters()
    {
        return databaseRepository.getAllCharactersByProjectId(projectId);
    }

    /** TextBlocks with their attributed CharacterLines — drives the speaker-attributed preview. */
    public LiveData<List<TextBlockWithData>> getTextBlocksWithData()
    {
        return databaseRepository.getTextBlocksWithDataByProjectId(projectId);
    }

    // ----------------------------------------------------------------------------------------
    // New driver-facing LiveData
    // ----------------------------------------------------------------------------------------

    /** {@code new int[]{processedCount, totalChunks}}. */
    public LiveData<int[]> getProgress()
    {
        return progress;
    }

    /** Estimated remaining time in millis; null until at least one chunk has completed. */
    public LiveData<Long> getEtaMillis()
    {
        return etaMillis;
    }

    /**
     * The project's scenes ordered by {@code start_offset} — the rows of the Phase-3 review
     * list. Readiness is NOT part of this stream; the fragment derives it by combining this
     * with {@link #getTextBlocksWithData()} via {@code SceneReadiness.readySceneIds}.
     */
    public LiveData<List<Scene>> getScenes()
    {
        if (scenes == null)
        {
            scenes = sceneRepository.getScenesLive(projectId);
        }
        return scenes;
    }

    /**
     * What each job actively running on the shared audio chain is doing (progress, phase,
     * caption, whether it waits) — drives each scene row's pill, bar and caption.
     */
    public LiveData<java.util.Map<Integer, SceneAudioOrchestrator.SceneStatus>> getSceneStatus()
    {
        return SceneAudioOrchestrator.getInstance(getApplication()).getSceneStatus();
    }

    /**
     * The number the scene list shows for a scene whose audio job is running (in whichever
     * book it belongs to), or 0 — see {@link SceneAudioOrchestrator#sceneNumberOf}.
     */
    public int runningSceneNumber(int sceneId)
    {
        return SceneAudioOrchestrator.getInstance(getApplication()).sceneNumberOf(sceneId);
    }

    /** Index of the chunk that halted after exhausting retries, else null. */
    public LiveData<Integer> getHalted()
    {
        return halted;
    }

    /** Index of the chunk currently being processed, else null. */
    public LiveData<Integer> getCurrentlyProcessing()
    {
        return currentlyProcessing;
    }

    /**
     * Null when automatic scene audio is not waiting; else the number of chunks that must be
     * processed first ({@link SoundGenPolicy#SETTLE_CHUNKS}). In on-device sound-generation
     * mode the automatic audio of READY scenes starts only once the book's genre has
     * settled; this goes back to null when it has, when extraction ends, and when
     * generation mode or auto-generate is off. Compare it with {@link #getProgress()}.
     */
    public LiveData<Integer> getSoundsDeferredUntilChunk()
    {
        return soundsDeferredUntilChunk;
    }

    /** Clears a previously-reported halt (e.g. before resuming). */
    public void clearHalted()
    {
        halted.postValue(null);
    }

    // ----------------------------------------------------------------------------------------
    // Sequential driver
    // ----------------------------------------------------------------------------------------

    /** @return false when the battery reserve refused to start (a toast says why). */
    public boolean startProcessing()
    {
        if (refusedByBatteryReserve()) { return false; }
        isProcessingStarted = true;
        isErrorRetryStarted = false;

        ProjectWithTextBlocks data = currentProjectWithTextBlocks.getValue();
        if (data == null || data.textBlocks == null)
        {
            return true;   // as before: nothing loaded yet, the UI flips as it always did
        }

        final List<TextBlock> blocks = new ArrayList<>(data.textBlocks);
        Collections.sort(blocks, (a, b) -> Integer.compare(a.getId(), b.getId()));

        totalChunks = blocks.size();
        maxRetries = ChunkingPreferences.getMaxRetriesPerChunk(getApplication());

        // Resume-safe: first index whose state is NOT already processed.
        int startIndex = blocks.size();
        for (int j = 0; j < blocks.size(); j++)
        {
            BlockState s = blocks.get(j).getState();
            if (s != BlockState.NOT_REVIEWED && s != BlockState.REVIEWED)
            {
                startIndex = j;
                break;
            }
        }

        stopped = false;
        attemptsMade = 0;
        // Scene + genre carry-forward restart with each fresh processing run. On resume,
        // ensureSourceThenProcess overrides these from the persisted ProjectProcessingState.
        openScene = null;
        genreLabel = null;
        genreConfidence = 0;
        genreReasoning = "";
        narrationPov = null;
        halted.postValue(null);
        etaMillis.postValue(null);
        progress.postValue(new int[]{Math.min(startIndex, totalChunks), totalChunks});

        ensureSourceThenProcess(blocks, startIndex);
        return true;
    }

    /**
     * Back-fill trigger (Task 05). Pre-v6 projects (imported before the
     * source-of-truth cutover) have {@link TextBlock}s but no {@code BookSource},
     * so {@code readSpan} would fail. {@code backfillLegacyProject} is idempotent
     * and self-guarding: it reconstructs the immutable source from the existing
     * block {@code text} and stamps byte offsets the first time, and no-ops for
     * projects that already have a source (fresh imports). We always run it before
     * processing so reads work on first run AND on resume. Its callback fires on
     * the DB write executor, so the subsequent {@link #processChunk} (which now
     * does file I/O via {@code readSpan}) runs off the main thread.
     */
    private void ensureSourceThenProcess(final List<TextBlock> blocks, final int startIndex)
    {
        // Bring up the foreground service + wake lock BEFORE any long work, so the run
        // survives a screen lock / backgrounding (Doze would otherwise cut the radio/CPU).
        startProcessingService();
        bookSourceRepository.backfillLegacyProject(projectId, new InsertedItemListener()
        {
            @Override
            public void onInsert(int sourceId)
            {
                if (stopped) { return; }
                // Remember the BookSource id so scene drafts can be persisted against it.
                bookSourceId = sourceId;

                // Restore carry-forward state (open scene + genre mirror) so a resumed run
                // continues where it left off. Runs on the DB write executor, so the sync
                // read is safe. A fresh run finds no persisted state and keeps the defaults
                // reset in startProcessing.
                ProjectProcessingState st = processingStateRepository.getByProjectIdSync(projectId);
                if (st != null)
                {
                    genreLabel = st.getGenreLabel();
                    genreConfidence = st.getGenreConfidence();
                    genreReasoning = st.getGenreReasoning() == null ? "" : st.getGenreReasoning();
                    openScene = (st.getOpenSceneJson() == null || st.getOpenSceneJson().isEmpty())
                            ? null
                            : new Gson().fromJson(st.getOpenSceneJson(), LlmSceneAnalyzer.OpenScene.class);
                }
                // Say from the start whether automatic audio waits for the genre: the last
                // answer may be stale (settings changed while stopped) or missing (a new
                // ViewModel resuming a book), and the next one comes only when a chunk ends.
                postSoundsDeferred(false);

                processChunk(blocks, startIndex);
            }
        });
    }

    private void processChunk(final List<TextBlock> blocks, final int i)
    {
        if (stopped) { return; }

        if (i >= blocks.size())
        {
            // All chunks done. Run the FINAL scene-tiling pass over the whole book,
            // [0, byte_length) — mid-run passes only tiled up to the processed frontier —
            // and only then bind every scene's persisted sound_cues to owned-bundle assets
            // (deferred soundscape resolution). The resolution is chained AFTER the tiling
            // on the write executor so layers bind to the final tiled scene set. Safe here:
            // the last chunk's scene persist completed before this path runs (chunk
            // advancement is driven from persistScenesAndCarry's completion).
            progress.postValue(new int[]{totalChunks, totalChunks});
            etaMillis.postValue(null);
            currentlyProcessing.postValue(null);
            isProcessingStarted = false;
            isErrorRetryStarted = false;
            // The last chunk's model call returned before its persist led here. Free the on-device
            // analysis model now: nothing else would, and sound generation waits for it.
            CloudLlmRepository.releaseOnDeviceModel();
            // The service stop is NOT issued here: with auto-generate audio ON the scene
            // bakes outlive extraction, so resolveProjectSoundscape (the tail of the
            // tiling callback, after the last enqueue) decides when to stop.
            sceneRepository.tileProjectToSourceLength(projectId, this::resolveProjectSoundscape);
            return;
        }

        // Never re-process a chunk that already finished. The resume index only skips the
        // LEADING run of done blocks; this also skips any later already-done block (states
        // are the run-start snapshot), so non-contiguous completions are never redone.
        if (blocks.get(i).getState() == BlockState.NOT_REVIEWED
                || blocks.get(i).getState() == BlockState.REVIEWED)
        {
            progress.postValue(new int[]{i + 1, totalChunks});
            updateProcessingNotification(i + 1, Math.min(i + 2, totalChunks));
            processChunk(blocks, i + 1);
            return;
        }

        final TextBlock block = blocks.get(i);
        final String tag = "TAG_" + block.getId();

        // Source-of-truth cutover (Task 05): the block's text and the previous
        // block's read-only context (`prev`) now come from the immutable source
        // file via byte-offset spans, NOT from the cached TextBlock.text column.
        // For a freshly imported project these are byte-identical to the old
        // getText() values (the source file IS concatSource(chunks) and offsets
        // are byteSpans over the same partition), so behaviour is unchanged.
        // readSpan does file I/O and throws on a missing source; processChunk is
        // always invoked off the main thread (see ensureSourceThenProcess /
        // onChunkPersisted / backoffExecutor), so the synchronous read is safe.
        final String blockText;
        final String prev;
        try
        {
            blockText = bookSourceRepository.readSpan(
                    projectId, block.getStartOffset(), block.getEndOffset());
            long[] prevSpan = SpanResolver.prevSpanFor(blocks, i);
            prev = bookSourceRepository.readSpan(projectId, prevSpan[0], prevSpan[1]);
        }
        catch (IOException e)
        {
            failChunk(blocks, i, "readSpan failed: " + e.getMessage());
            return;
        }

        chunkStartMillis = SystemClock.elapsedRealtime();
        currentlyProcessing.postValue(i);
        // Live notification: bar at completed count (i), text "Processing chunk i+1 of M".
        updateProcessingNotification(i, i + 1);
        setTextBlockStateById(block.getId(), BlockState.WAITING_RESPONSE);

        // The chunk's lines drive scene byte-offset mapping (0-based within the chunk).
        final List<String> lines = Arrays.asList(blockText.split("\n", -1));

        // On-device model below its battery reserve and not charging: stop before this chunk.
        String low = BatteryReserve.blockReason(getApplication());
        if (low != null)
        {
            stopForBatteryReserve(low);
            return;
        }

        // A free cloud model (Settings -> Book analysis): the multi-pass chain replaces the single
        // gpt-6.2-sol call. It needs the roster WITH aliases, and returns the same production JSON, so
        // parsing and persistence below are shared.
        if (LlmProviderPreferences.usesChain(getApplication()))
        {
            databaseRepository.buildChainRoster(projectId, roster ->
            {
                if (stopped) { return; }
                CloudLlmRepository.extractChunk(getApplication(), blockText,
                        ParagraphBreaks.decode(block.getParagraphStarts()), chainLanguage(), roster,
                        buildCarryStateJson(), null, new CloudLlmRepository.ContentListener()
                {
                    @Override
                    public void onContent(String json)
                    {
                        if (stopped) { return; }
                        onExtractedContent(blocks, i, block, blockText, lines, tag, json);
                    }

                    @Override
                    public void onError(String message)
                    {
                        if (stopped) { return; }   // a stopped run's cancelled step is not a failure to retry
                        if (message != null && message.startsWith(BatteryReserve.ERROR_PREFIX))
                        {
                            stopForBatteryReserve(message.substring(BatteryReserve.ERROR_PREFIX.length()));
                            return;   // not a failure: no retry
                        }
                        failChunk(blocks, i, "extract error: " + message);
                    }
                });
                // Stop, or a teardown, can land between the check above and the call: both set
                // `stopped` first and end the run after. The call then began a run again, which
                // keeps the on-device model loaded for a chunk nobody listens to, with no end
                // anyone will report, and sound generation waits for that model for good. Ending
                // the run here closes the gap whichever of the two came first.
                if (stopped)
                {
                    CloudLlmRepository.cancelRunning();
                }
            });
            return;
        }

        // Step 1: current cast roster ("name | gender | age", Narrator excluded) — the
        // roster the unified extractor reconciles against.
        databaseRepository.buildCastUpdateRoster(projectId, new RosterListener()
        {
            @Override
            public void onRoster(String currentRoster)
            {
                if (stopped) { return; }

                // Step 2: ONE unified extraction call returning book_profile + cast +
                // scene_breakdown + ner_block at once. carryStateJson threads the open
                // scene and running genre reasoning forward.
                final String carryStateJson = buildCarryStateJson();
                // Arg order (review note): prev, blockText, roster, carryState.
                gptApiRepository.extractChunk(prev, blockText, currentRoster, carryStateJson, tag,
                        new ApiResponseListener()
                {
                    @Override
                    public void OnResponse(@NonNull Call call, @NonNull Response response)
                    {
                        if (stopped) { return; }

                        String content = extractAssistantContent(response);
                        if (content == null)
                        {
                            failChunk(blocks, i, "extract: empty/truncated response");
                            return;
                        }
                        // Second request: place the scenes' sounds at their sentences (the chain's
                        // timing pass). Always answers onContent: untimed content when it fails.
                        CloudLlmRepository.addSoundTiming(getApplication(), blockText, chainLanguage(), content,
                                new CloudLlmRepository.ContentListener()
                        {
                            @Override
                            public void onContent(String timed)
                            {
                                if (stopped) { return; }
                                onExtractedContent(blocks, i, block, blockText, lines, tag, timed);
                            }

                            @Override
                            public void onError(String message)
                            {
                                if (stopped) { return; }
                                onExtractedContent(blocks, i, block, blockText, lines, tag, content);
                            }
                        });
                    }

                    @Override
                    public void OnError(@NonNull Call call, @NonNull IOException e)
                    {
                        failChunk(blocks, i, "extract error: " + e.getMessage());
                    }
                });
            }
        });
    }

    /** One chunk's production JSON (gpt-6.2-sol's single call or the cloud chain): parse, then persist. */
    private void onExtractedContent(final List<TextBlock> blocks, final int i, final TextBlock block,
                                    final String blockText, final List<String> lines, final String tag,
                                    final String content)
    {
        ChunkExtractionParser.Parsed parsed =
                ChunkExtractionParser.parse(content, block.getStartOffset(), lines);

        // NER is the essential section: without it the chunk has no
        // attributed lines, so treat a missing/unparseable ner_block as a
        // chunk failure (retryable).
        if (parsed.getNerContent() == null)
        {
            failChunk(blocks, i,
                    "extract: missing/unparseable ner_block " + parsed.getFailedSections());
            return;
        }

        // book_profile is folded into the genre mirror ONLY when the chunk
        // succeeds (in persistExtraction's onInsert), not here — otherwise a
        // retried chunk (NER failed once) would fold on every attempt and,
        // because the prompt EXTENDs the running reasoning, compound it.
        persistExtraction(blocks, i, block, blockText, parsed, tag);
    }

    /** The book's language as a hint for the chain's speech/narration splitter (null when not known yet). */
    private String chainLanguage()
    {
        try
        {
            return currentProjectWithTextBlocks.getValue() != null
                    ? currentProjectWithTextBlocks.getValue().audiobookData.getLanguage() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * Ordered persist fan-out for one unified-extraction result (parse-partial: cast and
     * scenes are best-effort, NER is essential and was already validated by the caller).
     * Sequence: apply cast (if present) &rarr; persist NER (span-anchored against
     * {@code blockText}) &rarr; persist scenes + tile + advance the carried-over open scene
     * &rarr; save carry-state &rarr; advance via {@link #onChunkPersisted} (run as
     * {@link #persistScenesAndCarry}'s continuation so the next chunk never races the scene
     * writes). A small {@code afterCast} continuation lets the "cast present" and "cast
     * absent" paths converge on the same NER&rarr;scenes tail.
     */
    private void persistExtraction(final List<TextBlock> blocks, final int i, final TextBlock block,
                                   final String blockText, final ChunkExtractionParser.Parsed parsed,
                                   final String tag)
    {
        // Continuation after cast is (or isn't) applied: persist NER, then scenes + carry
        // state, then advance the chunk.
        final Runnable afterCast = () ->
        {
            if (stopped) { return; }

            GptCompletion completion;
            try
            {
                completion = new Gson().fromJson(parsed.getNerContent(), GptCompletion.class);
            }
            catch (Exception ex)
            {
                completion = null;
            }
            if (completion == null)
            {
                failChunk(blocks, i, "extract: ner_block did not deserialize");
                return;
            }

            // Persist with allowMint=false (cast minting is the extractor's job now).
            // blockStartOffset + blockText let the persist span-anchor every line to the
            // BookSource via LineSpanMapper (blockText IS the exact text the model saw).
            databaseRepository.persistNerResult(projectId, block.getId(),
                    block.getStartOffset(), blockText, completion,
                    voiceNameProvider, false, new InsertedMultipleItemsListener()
            {
                @Override
                public void onInsert(List<Long> itemIds)
                {
                    if (stopped) { return; }
                    // Fold book_profile into the genre/POV mirrors only now that NER
                    // succeeded, so they advance exactly once per successful chunk
                    // (symmetric with openScene, which also advances only on success).
                    applyBookProfile(parsed.getBookProfile());
                    persistScenesAndCarry(parsed, i, () -> onChunkPersisted(blocks, i, block));
                }
            });
        };

        CastUpdate cast = parsed.getCast();
        if (cast == null)
        {
            // No cast section this chunk — go straight to NER.
            afterCast.run();
            return;
        }

        databaseRepository.applyCastUpdate(projectId, cast, voiceNameProvider, new CastUpdateListener()
        {
            @Override
            public void onCastApplied(List<CastChangeEvent> events)
            {
                if (stopped) { return; }
                // The cast-change feed UI was removed (Phase 3); the events remain the
                // listener's contract but nothing displays them anymore.
                afterCast.run();
            }

            @Override
            public void onError(String message)
            {
                if (stopped) { return; }
                // Cast apply is best-effort — a collision/failure must not sink the chunk;
                // lines still attribute against the existing roster. Log and press on.
                Log.d("ProcessTextFileViewModel", "applyCastUpdate skipped: " + message);
                afterCast.run();
            }
        });
    }

    /**
     * Fold a chunk's {@code book_profile} into the in-memory genre mirror so the running genre
     * reasoning feeds forward to the next chunk. Called ONLY from the NER-success path (in
     * {@link #persistExtraction}'s {@code onInsert}) so the mirror advances exactly once per
     * successful chunk — never on a retried attempt, which would otherwise compound the
     * "EXTEND the running genre_reasoning" prompt. Best-effort: a null {@code bp} is a no-op.
     * The reasoning is capped at {@link #MAX_GENRE_REASONING_CHARS}, keeping only the most
     * recent tail, to bound its unbounded growth across a long book.
     */
    private void applyBookProfile(ChunkExtractionParser.BookProfile bp)
    {
        if (bp == null) { return; }
        if (bp.getGenre() != null) { genreLabel = bp.getGenre(); }
        genreConfidence = bp.getGenreConfidence();
        String r = bp.getGenreReasoning();
        if (r != null && !r.isEmpty())
        {
            genreReasoning = r.length() > MAX_GENRE_REASONING_CHARS
                    ? r.substring(r.length() - MAX_GENRE_REASONING_CHARS) : r;
        }
        // Narration POV mirrors the genre pattern: overwrite only when the model gave a
        // value, and write through to its durable home (AudiobookData.narration_pov) only
        // when the folded value actually CHANGES — not on every chunk.
        String pov = bp.getNarrationPov();
        if (pov != null)
        {
            if (!pov.equals(narrationPov))
            {
                databaseRepository.storeNarrationPovByProjectId(projectId, pov);
            }
            narrationPov = pov;
        }
    }

    /**
     * Persist the chunk's scenes, tile them up to the processed frontier, and advance the
     * carried-over open scene, then write the carry-forward state through to the DB and run
     * {@code done}. Adapts the deleted {@code persistLlmScenes} body: scene byte offsets were
     * already mapped to absolute by {@link ChunkExtractionParser#parse}, so here we only run
     * {@link LlmSceneAnalyzer#carryForward} to merge across the chunk boundary. Best-effort —
     * a scene failure is swallowed and the chunk still advances. {@link #openScene} advances
     * ONLY here (chunk succeeded), so a chunk retry re-uses the same carried-over open scene.
     *
     * <p><b>Threading.</b> When scenes are persisted, the mid-run tiling pass runs inside
     * {@code persistScenes}' listener — i.e. on the SAME databaseWriteExecutor task as the
     * insert (the executor is a multi-thread pool, so a separately submitted task COULD race
     * the insert; the listener cannot). {@code done} (chunk advancement) also runs there, so
     * the next chunk — and the end-of-extraction tiling — is strictly ordered after this
     * chunk's scene writes. Without scenes to persist, everything runs inline, which is the
     * write executor too (the caller is {@code persistNerResult}'s listener). Both paths end
     * in {@link #finishChunkScenes}.
     */
    private void persistScenesAndCarry(ChunkExtractionParser.Parsed parsed, int chunkIndex,
                                       Runnable done)
    {
        boolean persisting = false;
        try
        {
            LlmSceneAnalyzer.CarryResult cr =
                    LlmSceneAnalyzer.carryForward(openScene, parsed.getScenes());
            openScene = cr.openScene; // advance carry-forward only on a successful chunk
            if (bookSourceId >= 0 && cr.toPersist != null && !cr.toPersist.isEmpty())
            {
                // Tiling frontier: the furthest byte any just-persisted draft reaches. Chunks
                // are processed sequentially, so this is >= every previously persisted scene
                // end — satisfying tileScenesSync's frontier precondition. The still-open
                // carried scene is NOT persisted yet, so it never caps the frontier.
                long frontier = 0;
                for (SceneDraft d : cr.toPersist)
                {
                    if (d.getEndOffset() > frontier) { frontier = d.getEndOffset(); }
                }
                final long frontierEnd = frontier;
                sceneRepository.persistScenes(projectId, bookSourceId, cr.toPersist, "llm",
                        insertedIds ->
                {
                    try
                    {
                        sceneRepository.tileScenesSync(projectId, frontierEnd);
                    }
                    catch (Exception e)
                    {
                        Log.d("ProcessTextFileViewModel", "scene tiling skipped: " + e.getMessage());
                    }
                    finishChunkScenes(chunkIndex, done);
                });
                // Set only AFTER the enqueue succeeded: if persistScenes threw, the catch
                // below falls through to the inline advance instead of stalling the chunk.
                persisting = true;
            }
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "scene persist skipped: " + e.getMessage());
        }
        if (!persisting)
        {
            // No drafts persisted this chunk — skip the tiling call (nothing new to tile)
            // and advance inline.
            finishChunkScenes(chunkIndex, done);
        }
    }

    /**
     * The tail of every successfully processed chunk, on the write executor: store the
     * carry-forward state, queue automatic scene audio, advance. The state is stored FIRST
     * and synchronously, because the automatic-audio gate reads this chunk's index back
     * from it. A chunk that persisted no scene still runs the gate: it may be the chunk
     * that settles the genre for scenes that are already READY. Best-effort — a failure
     * here is logged and the chunk still advances.
     */
    private void finishChunkScenes(int chunkIndex, Runnable done)
    {
        try
        {
            saveCarryState(chunkIndex);
            autoEnqueueSceneAudio(false);
        }
        catch (RuntimeException e)
        {
            Log.w("ProcessTextFileViewModel", "chunk " + chunkIndex
                    + ": carry state / automatic audio skipped: " + e.getMessage());
        }
        if (done != null) { done.run(); }
    }

    /**
     * Serialize the in-memory carry-forward state (open scene + running genre) into the
     * {@code carry_state} JSON the unified extractor consumes on the next chunk.
     */
    private String buildCarryStateJson()
    {
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.add("open_scene", openScene == null
                ? com.google.gson.JsonNull.INSTANCE
                : new Gson().toJsonTree(openScene));
        o.addProperty("genre", genreLabel);
        o.addProperty("genre_confidence", genreConfidence);
        o.addProperty("genre_reasoning", genreReasoning);
        // Carried so the model sees its own prior POV determination and keeps per-scene
        // pov_character attributions consistent across chunks (context only — never
        // drives voice directly).
        o.addProperty("narration_pov", narrationPov);
        return o.toString();
    }

    /**
     * Store the carry-forward state (open scene + running genre + chunk cursor) from the
     * in-memory mirror. It writes those columns only
     * ({@link ProcessingStateRepository#saveCarryStateSync}): the row also holds the translation
     * glossary, which the scene jobs own and a whole-row write from here would wipe.
     * Synchronous: call it on the write executor.
     * {@code chunkIndex} is the just-completed chunk, persisted as
     * {@code last_processed_chunk_index}; its one reader is the genre-settled gate in
     * {@link #autoEnqueueSceneAudio}. Resume is driven by the {@link BlockState} scan in
     * {@link #startProcessing} (first block not yet {@code NOT_REVIEWED}/{@code REVIEWED}),
     * not by this cursor.
     */
    private void saveCarryState(int chunkIndex)
    {
        processingStateRepository.saveCarryStateSync(projectId,
                openScene == null ? null : new Gson().toJson(openScene),
                genreLabel, genreConfidence, genreReasoning, chunkIndex);
    }

    /**
     * Deferred soundscape resolution, kicked once all chunks are extracted: seed the owned sound
     * bundles and bind every scene's stored genre-neutral {@code sound_cues} to owned-bundle
     * assets, persisting the per-scene sceneLayer rows the bake will mix. The repository owns the
     * executor dispatch + failure handling (seeding, catalog read and layer writes are all DB
     * work); it is deterministic and free to re-run, so a single call at end-of-extraction suffices.
     */
    private void resolveProjectSoundscape()
    {
        soundscapeResolutionRepository.resolveProjectSoundscapeAsync(projectId);
        // With everything tiled and (asynchronously) resolved, sweep the whole book
        // for scenes still missing a page — catches any that raced mid-run enqueues, and
        // every scene a short book (under SoundGenPolicy.SETTLE_CHUNKS chunks) held back
        // for the genre: extraction is finished, so nothing is deferred any more.
        autoEnqueueSceneAudio(true);
        if (stopped)
        {
            return; // the stop path already stopped the service
        }
        // enqueueReadyScenes is synchronous, so every scene is already counted by the
        // orchestrator here — only now is it safe to ask "tell me when idle".
        stopServiceAfterQueuedAudio();
    }

    /**
     * The run is over without a Stop (finished, or halted on a failed chunk): stop the
     * service and its wake lock now, or, with auto-generate audio ON, once the scene audio
     * the run queued has finished ({@link ProcessingServiceStop#afterQueuedAudio}). Call it
     * only after the run's last {@code enqueueReadyScenes}.
     *
     * <p>The deferred stop captures only the Application, never this ViewModel (which may be
     * cleared overnight), and {@link #onCleared} leaves the service alone while it is
     * pending. A newer run invalidates it ({@link RunGeneration}).</p>
     */
    private void stopServiceAfterQueuedAudio()
    {
        final Application app = getApplication();
        final boolean autoGenerateAudio = GenerationPreferences.isAutoGenerateAudio(app);
        if (autoGenerateAudio)
        {
            // Before the stop is registered: onCleared must not pre-empt it in between.
            deferredStopPending = true;
        }
        ProcessingServiceStop.afterQueuedAudio(autoGenerateAudio,
                whenIdle -> SceneAudioOrchestrator.getInstance(app).runWhenIdle(whenIdle),
                () -> stopProcessingService(app));
    }

    /**
     * Auto-generate audio (Phase 4): when the setting is ON, queue every READY scene
     * on the shared per-scene job chain ({@code force=false} — already-baked pages are
     * skipped, duplicate enqueues dropped). Called on the write executor after each
     * processed chunk ({@code extractionFinished} false), and once more at
     * end-of-extraction (true). Scenes baked mid-run may resolve their ambience via the
     * orchestrator's self-heal pass before the end-of-extraction resolution has run.
     *
     * <p><b>Genre-settled deferral.</b> When the scene jobs would generate their sounds on
     * the phone, nothing is queued until the book's genre has settled
     * ({@link SoundGenPolicy#genreSettled}): the genre flavours every generated sound and a
     * generated sound is reused for the whole book. Nothing remembers the held-back scenes
     * — the first call after the genre settles queues every READY scene without a page.
     * {@link #getSoundsDeferredUntilChunk()} says whether this call deferred. Only this
     * automatic path waits; a manual Generate does not.
     */
    private void autoEnqueueSceneAudio(boolean extractionFinished)
    {
        boolean deferred = postSoundsDeferred(extractionFinished);
        if (deferred || !GenerationPreferences.isAutoGenerateAudio(getApplication()))
        {
            return;
        }
        SceneAudioOrchestrator.getInstance(getApplication()).enqueueReadyScenes(projectId);
    }

    /**
     * Posts {@link #getSoundsDeferredUntilChunk()} and returns it as a boolean: true only
     * when auto-generate is ON and its audio still waits for the genre. On the write
     * executor, like {@link #soundsWaitForGenre}.
     */
    private boolean postSoundsDeferred(boolean extractionFinished)
    {
        final Application app = getApplication();
        boolean deferred = GenerationPreferences.isAutoGenerateAudio(app)
                && soundsWaitForGenre(app, extractionFinished);
        soundsDeferredUntilChunk.postValue(deferred ? SoundGenPolicy.SETTLE_CHUNKS : null);
        return deferred;
    }

    /**
     * Whether automatic scene audio must still wait for the genre: the scene jobs' sounds
     * wait for it ({@link SceneAudioOrchestrator#soundsWaitForGenre}: on-phone generation
     * exactly when the jobs would generate, ElevenLabs sounds whenever the soundscape is on),
     * and fewer than {@link SoundGenPolicy#SETTLE_CHUNKS} chunks are processed. Reads the
     * stored chunk cursor, so it runs on the write executor (never the main thread).
     */
    private boolean soundsWaitForGenre(Application app, boolean extractionFinished)
    {
        boolean useGeneration = SceneAudioOrchestrator.soundsWaitForGenre(
                SoundscapePreferences.isEnabled(app),
                SoundscapePreferences.getSoundSource(app),
                SoundGenSupport.isDeviceSupported(app),
                soundGenModelRepository.isInstalled());
        int lastProcessedChunkIndex = -1; // none
        if (useGeneration && !extractionFinished)
        {
            // Only here does the answer depend on the cursor; the packs and a finished
            // extraction never wait, so they cost no read.
            ProjectProcessingState st = processingStateRepository.getByProjectIdSync(projectId);
            if (st != null)
            {
                lastProcessedChunkIndex = st.getLastProcessedChunkIndex();
            }
        }
        return SoundGenPolicy.defersAutomaticSounds(useGeneration, lastProcessedChunkIndex,
                extractionFinished);
    }

    private void onChunkPersisted(final List<TextBlock> blocks, final int i, final TextBlock block)
    {
        if (stopped) { return; }

        setTextBlockStateById(block.getId(), BlockState.NOT_REVIEWED);

        totalChunkMillis += SystemClock.elapsedRealtime() - chunkStartMillis;
        timedChunks++;

        final int processedCount = i + 1;
        attemptsMade = 0;
        progress.postValue(new int[]{processedCount, totalChunks});
        updateProcessingNotification(processedCount, Math.min(processedCount + 1, totalChunks));
        postEta(processedCount);

        processChunk(blocks, i + 1);
    }

    private void failChunk(final List<TextBlock> blocks, final int i, String msg)
    {
        if (stopped) { return; }

        attemptsMade++;
        Log.d("ProcessTextFileViewModel", "Chunk " + i + " attempt " + attemptsMade + " failed: " + msg);

        if (RetryBackoff.shouldRetry(attemptsMade, maxRetries))
        {
            long delay = RetryBackoff.delayMillis(attemptsMade);
            backoffExecutor.schedule(() -> processChunk(blocks, i), delay, TimeUnit.MILLISECONDS);
        }
        else
        {
            TextBlock block = blocks.get(i);
            setTextBlockStateById(block.getId(), BlockState.ERROR);
            halted.postValue(i);
            currentlyProcessing.postValue(null);
            isProcessingStarted = false;
            isErrorRetryStarted = false;
            // Halted: the run is over until the user retries. Free the on-device analysis model like a
            // finished run does (it reloads on a retry); sound generation waits for it to be gone.
            CloudLlmRepository.releaseOnDeviceModel();
            // The scene audio queued by the chunks that did finish goes on, and with on-device
            // analysis all of it STARTS here, at the release above. So the service and its wake
            // lock stay until that audio is done, exactly as after a finished run. Every enqueue
            // of this run is behind us: each one ran before its chunk's successor was asked for.
            stopServiceAfterQueuedAudio();
        }
    }

    private void postEta(int processedCount)
    {
        if (timedChunks > 0)
        {
            long avg = totalChunkMillis / timedChunks;
            int remaining = totalChunks - processedCount;
            if (remaining < 0) { remaining = 0; }
            etaMillis.postValue(avg * remaining);
        }
        else
        {
            etaMillis.postValue(null);
        }
    }

    /**
     * Extracts the assistant message content from an OpenAI chat Response using the same parsing
     * rules as the legacy {@code OnCompletionResponse}: returns null when the body is missing/parse
     * fails, the response carries an error, choices are empty, finish_reason is "length", or the
     * message is missing. A null return means the caller should treat the chunk as failed.
     */
    private String extractAssistantContent(Response response)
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
                // Length-truncated structured output is unrepairable.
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
            Log.d("ProcessTextFileViewModel", "extractAssistantContent error: " + e.getMessage());
            return null;
        }
    }

    /** Resume after a halt: clear the halt flag and re-drive from the first unprocessed/ERROR block. */
    public boolean retryErrorTextBlocks()
    {
        if (refusedByBatteryReserve()) { return false; }
        isErrorRetryStarted = true;
        isProcessingStarted = true;
        clearHalted();

        ProjectWithTextBlocks data = currentProjectWithTextBlocks.getValue();
        if (data == null || data.textBlocks == null)
        {
            return true;   // as before: nothing loaded yet
        }

        final List<TextBlock> blocks = new ArrayList<>(data.textBlocks);
        Collections.sort(blocks, (a, b) -> Integer.compare(a.getId(), b.getId()));

        totalChunks = blocks.size();
        maxRetries = ChunkingPreferences.getMaxRetriesPerChunk(getApplication());

        int startIndex = blocks.size();
        for (int j = 0; j < blocks.size(); j++)
        {
            BlockState s = blocks.get(j).getState();
            if (s != BlockState.NOT_REVIEWED && s != BlockState.REVIEWED)
            {
                startIndex = j;
                break;
            }
        }

        stopped = false;
        attemptsMade = 0;
        etaMillis.postValue(null);
        progress.postValue(new int[]{Math.min(startIndex, totalChunks), totalChunks});

        ensureSourceThenProcess(blocks, startIndex);
        return true;
    }

    /** Start / resume refused by the battery reserve: a toast explains it; nothing starts. */
    private boolean refusedByBatteryReserve()
    {
        String low = BatteryReserve.blockReason(getApplication());
        if (low == null) { return false; }
        toast(low);
        return true;
    }

    /** A run reached the battery reserve: stop exactly like the Stop button (frees the model), and say why. */
    private void stopForBatteryReserve(String reason)
    {
        Log.i("ProcessTextFileViewModel", "battery reserve: " + reason);
        stopCharacterRequests();
        ModelActivity.failed(CloudLlmRepository.displayName(getApplication()), BatteryReserve.ERROR_PREFIX + reason);
        toast(reason);
    }

    private void toast(String message)
    {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                android.widget.Toast.makeText(getApplication(), message, android.widget.Toast.LENGTH_LONG).show());
    }

    public void stopCharacterRequests()
    {
        stopped = true;
        isProcessingStarted = false;
        isErrorRetryStarted = false;

        Log.d("ProcessTextFileViewModel", "stopRequests");
        gptApiRepository.stopQueuedRequests();
        CloudLlmRepository.cancelRunning();   // an on-device step in flight stops too
        stopProcessingService();

        // Revert any in-flight block so the UI controls (Continue/Retry) settle correctly.
        ProjectWithTextBlocks data = currentProjectWithTextBlocks.getValue();
        if (data != null && data.textBlocks != null)
        {
            for (TextBlock textBlock : data.textBlocks)
            {
                if (textBlock.getState() == BlockState.WAITING_RESPONSE)
                {
                    setTextBlockStateById(textBlock.getId(), BlockState.NOT_REQUESTED);
                }
            }
        }

        currentlyProcessing.postValue(null);
    }

    public void setTextBlockStateById(int textBlock_Id, BlockState state)
    {
        databaseRepository.setTextBlockStateById(textBlock_Id, state);
    }

    public void destroyTTS()
    {
        ttsInitStatus.postValue(false);
        ttsRepository.destroyTTS();
    }

    // ----------------------------------------------------------------------------------------
    // Foreground processing service (keeps the run alive with the screen off)
    // ----------------------------------------------------------------------------------------

    /** True once an idle-triggered service stop is registered; onCleared must not pre-empt it. */
    private volatile boolean deferredStopPending;

    /** Start (or no-op if already running) the foreground service + wake lock for the run. */
    private void startProcessingService()
    {
        deferredStopPending = false;
        RunGeneration.next(); // invalidates any earlier run's deferred stop
        try
        {
            // Let the notification's Stop action reach this driver.
            ProcessingController.setStopHandler(stopHandler);
            ContextCompat.startForegroundService(
                    getApplication(), ProcessingService.startIntent(getApplication(), totalChunks));
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "startProcessingService failed: " + e.getMessage());
        }
    }

    /**
     * Refresh the ongoing notification: progress bar at {@code completed}/total, text
     * "Processing chunk {currentOneBased} of total". Safe no-op if the service isn't up.
     */
    private void updateProcessingNotification(int completed, int currentOneBased)
    {
        try
        {
            getApplication().startService(ProcessingService.updateIntent(
                    getApplication(), completed, totalChunks, currentOneBased));
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "updateProcessingNotification failed: " + e.getMessage());
        }
    }

    /**
     * Stop the foreground service and release the wake lock (run finished/halted/stopped).
     * Uses {@code stopService} (idiomatic, no background-start restriction); the service's
     * {@code onDestroy} releases the wake lock and the foreground notification is removed.
     * A no-op if the service isn't running.
     */
    private void stopProcessingService()
    {
        stopProcessingService(getApplication());
    }

    /** Static so an idle callback can run it after this ViewModel has been cleared. */
    private static void stopProcessingService(Application app)
    {
        try
        {
            app.stopService(new Intent(app, ProcessingService.class));
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "stopProcessingService failed: " + e.getMessage());
        }
    }

    @Override
    protected void onCleared()
    {
        super.onCleared();
        // The nav-graph-scoped ViewModel is cleared only on genuine teardown
        // (never on rotation). Release any in-flight GPT requests and the backoff
        // scheduler here instead of from the fragment's onDestroyView.
        stopped = true;
        gptApiRepository.stopQueuedRequests();
        backoffExecutor.shutdownNow();
        if (isProcessingStarted)
        {
            // Torn down mid-run: nobody will report this run's end any more. The on-device model is
            // freed after the step in flight returns (its result is ignored: stopped is set).
            isProcessingStarted = false;
            CloudLlmRepository.releaseOnDeviceModel();
        }
        if (!deferredStopPending)
        {
            stopProcessingService();
        }
        ProcessingController.clearStopHandler(stopHandler);
    }
}
