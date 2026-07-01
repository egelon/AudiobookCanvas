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
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.data.analysis.ChunkExtractionParser;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BookSourceRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.ProcessingStateRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SceneRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeResolutionRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TextFileRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;
import com.nimbusbg.audiobookcanvas.services.ProcessingController;
import com.nimbusbg.audiobookcanvas.services.ProcessingService;

import androidx.core.content.ContextCompat;
import com.nimbusbg.audiobookcanvas.util.CastChangeEvent;
import com.nimbusbg.audiobookcanvas.util.ChunkingPreferences;
import com.nimbusbg.audiobookcanvas.util.RetryBackoff;
import com.nimbusbg.audiobookcanvas.util.SpanResolver;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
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

    // --- New progress / ETA / feed / halt LiveData ---
    private final MutableLiveData<int[]> progress = new MutableLiveData<>();
    private final MutableLiveData<Long> etaMillis = new MutableLiveData<>();
    private final MutableLiveData<List<CastChangeEvent>> castFeed = new MutableLiveData<>();
    private final MutableLiveData<Integer> halted = new MutableLiveData<>();
    private final MutableLiveData<Integer> currentlyProcessing = new MutableLiveData<>();
    // Internal newest-first ring (capped at 20); a copy is posted on every change.
    private final LinkedList<CastChangeEvent> castFeedBuffer = new LinkedList<>();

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
        databaseRepository.insertTextBlocks(projID, textChunks, listener);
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
        // When synthesis runs through OpenAI (a BYO API key, HQ voices on), auto-assign a
        // gender-appropriate OpenAI voice; otherwise fall back to a random on-device voice.
        voiceNameProvider = (gender) ->
        {
            if (VoicePreferences.getVoiceMode(application) == VoiceMode.OPENAI)
            {
                return VoicePreferences.openAiVoiceForGender(gender, openAiVoiceSeq.getAndIncrement());
            }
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

    /** Newest-first cast-change feed, capped at 20 entries. */
    public LiveData<List<CastChangeEvent>> getCastFeed()
    {
        return castFeed;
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

    /** Clears a previously-reported halt (e.g. before resuming). */
    public void clearHalted()
    {
        halted.postValue(null);
    }

    // ----------------------------------------------------------------------------------------
    // Sequential driver
    // ----------------------------------------------------------------------------------------

    public void startProcessing()
    {
        isProcessingStarted = true;
        isErrorRetryStarted = false;

        ProjectWithTextBlocks data = currentProjectWithTextBlocks.getValue();
        if (data == null || data.textBlocks == null)
        {
            return;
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
        halted.postValue(null);
        etaMillis.postValue(null);
        progress.postValue(new int[]{Math.min(startIndex, totalChunks), totalChunks});

        ensureSourceThenProcess(blocks, startIndex);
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

                processChunk(blocks, startIndex);
            }
        });
    }

    private void processChunk(final List<TextBlock> blocks, final int i)
    {
        if (stopped) { return; }

        if (i >= blocks.size())
        {
            // All chunks done. Extraction is finished and every scene's sound_cues are
            // persisted, so bind them to owned-bundle assets now (deferred soundscape
            // resolution).
            progress.postValue(new int[]{totalChunks, totalChunks});
            currentlyProcessing.postValue(null);
            isProcessingStarted = false;
            isErrorRetryStarted = false;
            resolveProjectSoundscape();
            stopProcessingService();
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
                        persistExtraction(blocks, i, block, parsed, tag);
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

    /**
     * Ordered persist fan-out for one unified-extraction result (parse-partial: cast and
     * scenes are best-effort, NER is essential and was already validated by the caller).
     * Sequence: apply cast (if present) &rarr; persist NER &rarr; persist scenes + advance
     * the carried-over open scene &rarr; save carry-state &rarr; advance via
     * {@link #onChunkPersisted}. A small {@code afterCast} continuation lets the "cast
     * present" and "cast absent" paths converge on the same NER&rarr;scenes tail.
     */
    private void persistExtraction(final List<TextBlock> blocks, final int i, final TextBlock block,
                                   final ChunkExtractionParser.Parsed parsed, final String tag)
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
            databaseRepository.persistNerResult(projectId, block.getId(), completion,
                    voiceNameProvider, false, new InsertedMultipleItemsListener()
            {
                @Override
                public void onInsert(List<Long> itemIds)
                {
                    if (stopped) { return; }
                    // Fold book_profile into the genre mirror only now that NER succeeded,
                    // so the mirror advances exactly once per successful chunk (symmetric
                    // with openScene, which also advances only on success).
                    applyBookProfile(parsed.getBookProfile());
                    persistScenesAndCarry(parsed, i);
                    onChunkPersisted(blocks, i, block);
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
                pushCastEvents(events);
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
    }

    /**
     * Persist the chunk's scenes and advance the carried-over open scene, then write the
     * carry-forward state through to the DB. Adapts the deleted {@code persistLlmScenes}
     * body: scene byte offsets were already mapped to absolute by
     * {@link ChunkExtractionParser#parse}, so here we only run {@link LlmSceneAnalyzer#carryForward}
     * to merge across the chunk boundary. Best-effort — a scene failure is swallowed and the
     * chunk still advances. {@link #openScene} advances ONLY here (chunk succeeded), so a
     * chunk retry re-uses the same carried-over open scene.
     */
    private void persistScenesAndCarry(ChunkExtractionParser.Parsed parsed, int chunkIndex)
    {
        try
        {
            LlmSceneAnalyzer.CarryResult cr =
                    LlmSceneAnalyzer.carryForward(openScene, parsed.getScenes());
            if (bookSourceId >= 0 && cr.toPersist != null && !cr.toPersist.isEmpty())
            {
                sceneRepository.persistScenes(projectId, bookSourceId, cr.toPersist, "llm", null);
            }
            openScene = cr.openScene; // advance carry-forward only on a successful chunk
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "scene persist skipped: " + e.getMessage());
        }
        saveCarryState(chunkIndex);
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
        return o.toString();
    }

    /**
     * Full read-modify-write of the persisted carry-forward state from the in-memory mirror.
     * Builds the WHOLE {@link ProjectProcessingState} every time (never a fresh object with a
     * single field set) so the REPLACE-upsert in {@link ProcessingStateRepository#save} does
     * not wipe the untouched columns. {@code chunkIndex} is the just-completed chunk, persisted
     * as {@code last_processed_chunk_index} for informational/telemetry purposes only — nothing
     * reads it back. Resume is driven by the {@link BlockState} scan in {@link #startProcessing}
     * (first block not yet {@code NOT_REVIEWED}/{@code REVIEWED}), not by this cursor.
     */
    private void saveCarryState(int chunkIndex)
    {
        ProjectProcessingState st = new ProjectProcessingState(projectId);
        st.setOpenSceneJson(openScene == null ? null : new Gson().toJson(openScene));
        st.setGenreLabel(genreLabel);
        st.setGenreConfidence(genreConfidence);
        st.setGenreReasoning(genreReasoning);
        st.setLastProcessedChunkIndex(chunkIndex);
        st.setUpdatedAt(System.currentTimeMillis());
        processingStateRepository.save(st);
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
            stopProcessingService();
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

    private void pushCastEvents(List<CastChangeEvent> events)
    {
        if (events == null || events.isEmpty()) { return; }
        synchronized (castFeedBuffer)
        {
            for (CastChangeEvent e : events)
            {
                if (e == null) { continue; }
                castFeedBuffer.addFirst(e); // newest-first
                while (castFeedBuffer.size() > 20)
                {
                    castFeedBuffer.removeLast();
                }
            }
            castFeed.postValue(new ArrayList<>(castFeedBuffer));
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
    public void retryErrorTextBlocks()
    {
        isErrorRetryStarted = true;
        isProcessingStarted = true;
        clearHalted();

        ProjectWithTextBlocks data = currentProjectWithTextBlocks.getValue();
        if (data == null || data.textBlocks == null)
        {
            return;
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
    }

    public void stopCharacterRequests()
    {
        stopped = true;
        isProcessingStarted = false;
        isErrorRetryStarted = false;

        Log.d("ProcessTextFileViewModel", "stopRequests");
        gptApiRepository.stopQueuedRequests();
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

    /** Start (or no-op if already running) the foreground service + wake lock for the run. */
    private void startProcessingService()
    {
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
        try
        {
            getApplication().stopService(new Intent(getApplication(), ProcessingService.class));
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
        stopProcessingService();
        ProcessingController.clearStopHandler(stopHandler);
    }
}
