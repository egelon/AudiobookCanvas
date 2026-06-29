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
import com.nimbusbg.audiobookcanvas.data.analysis.OnDeviceSceneAnalyzer;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BookSourceRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SceneRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TextFileRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;
import com.nimbusbg.audiobookcanvas.services.ProcessingController;
import com.nimbusbg.audiobookcanvas.services.ProcessingService;

import androidx.core.content.ContextCompat;
import com.nimbusbg.audiobookcanvas.util.CastChangeEvent;
import com.nimbusbg.audiobookcanvas.util.ChunkingPreferences;
import com.nimbusbg.audiobookcanvas.util.RetryBackoff;
import com.nimbusbg.audiobookcanvas.util.SpanResolver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Response;


/**
 * Drives per-project text processing as a STRICTLY SEQUENTIAL, one-chunk-at-a-time pipeline.
 * For each TextBlock in ascending-id order it (1) updates the project cast in a context-aware
 * pass ({@code updateCast} + {@code applyCastUpdate}) and then (2) attributes the block's lines
 * via NER with minting disabled ({@code getCompletion} + {@code persistNerResult(..., false)}).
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

    // --- Scene analysis (Task 10) state ---
    // BookSource id for this project's immutable source (resolved by ensureSourceThenProcess);
    // -1 until known. Scenes are persisted against it.
    private int bookSourceId = -1;
    // The scene left open at the end of the previously-processed chunk, carried forward so a
    // scene spanning chunks becomes one Scene. Advanced ONLY when a chunk succeeds, so a chunk
    // retry re-uses the same carried-over open scene.
    private LlmSceneAnalyzer.OpenScene openScene = null;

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
        voiceNameProvider = () -> ttsRepository.getRandomVoiceName();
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
        // Scene carry-forward restarts with each fresh processing run.
        openScene = null;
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
                processChunk(blocks, startIndex);
            }
        });
    }

    private void processChunk(final List<TextBlock> blocks, final int i)
    {
        if (stopped) { return; }

        if (i >= blocks.size())
        {
            // All chunks done.
            progress.postValue(new int[]{totalChunks, totalChunks});
            currentlyProcessing.postValue(null);
            isProcessingStarted = false;
            isErrorRetryStarted = false;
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

        // Step 1: current cast roster ("name | gender | age", Narrator excluded).
        databaseRepository.buildCastUpdateRoster(projectId, new RosterListener()
        {
            @Override
            public void onRoster(String currentRoster)
            {
                if (stopped) { return; }

                // Step 2: context-aware cast update.
                gptApiRepository.updateCast(prev, blockText, currentRoster, tag, new ApiResponseListener()
                {
                    @Override
                    public void OnResponse(@NonNull Call call, @NonNull Response response)
                    {
                        if (stopped) { return; }

                        String content = extractAssistantContent(response);
                        if (content == null)
                        {
                            failChunk(blocks, i, "updateCast: empty/truncated response");
                            return;
                        }

                        CastUpdate castUpdate;
                        try
                        {
                            castUpdate = new Gson().fromJson(content, CastUpdate.class);
                        }
                        catch (Exception ex)
                        {
                            castUpdate = null;
                        }
                        if (castUpdate == null)
                        {
                            failChunk(blocks, i, "updateCast: unparseable CastUpdate");
                            return;
                        }

                        // Step 3: apply the cast update to the project.
                        databaseRepository.applyCastUpdate(projectId, castUpdate, voiceNameProvider, new CastUpdateListener()
                        {
                            @Override
                            public void onCastApplied(List<CastChangeEvent> events)
                            {
                                if (stopped) { return; }
                                pushCastEvents(events);

                                // Step 4: NER roster (existing format).
                                databaseRepository.buildRosterForProject(projectId, new RosterListener()
                                {
                                    @Override
                                    public void onRoster(String nerRoster)
                                    {
                                        if (stopped) { return; }

                                        // Step 5: attribute lines (no minting downstream).
                                        gptApiRepository.getCompletion(blockText, nerRoster, prev, tag, new ApiResponseListener()
                                        {
                                            @Override
                                            public void OnResponse(@NonNull Call call, @NonNull Response response)
                                            {
                                                if (stopped) { return; }

                                                String nerContent = extractAssistantContent(response);
                                                if (nerContent == null)
                                                {
                                                    failChunk(blocks, i, "NER: empty/truncated response");
                                                    return;
                                                }

                                                GptCompletion completion;
                                                try
                                                {
                                                    completion = new Gson().fromJson(nerContent, GptCompletion.class);
                                                }
                                                catch (Exception ex)
                                                {
                                                    completion = null;
                                                }
                                                if (completion == null)
                                                {
                                                    failChunk(blocks, i, "NER: unparseable completion");
                                                    return;
                                                }

                                                // Step 6: persist with allowMint=false.
                                                databaseRepository.persistNerResult(
                                                        projectId,
                                                        block.getId(),
                                                        completion,
                                                        voiceNameProvider,
                                                        false,
                                                        new InsertedMultipleItemsListener()
                                                        {
                                                            @Override
                                                            public void onInsert(List<Long> itemIds)
                                                            {
                                                                if (stopped) { return; }
                                                                // Scene detection is its OWN step now (a separate call,
                                                                // not folded into NER): with an OpenAI key it runs the
                                                                // LLM scene call; otherwise the offline on-device
                                                                // analyzer. It is best-effort and advances the chunk
                                                                // regardless of scene success.
                                                                runSceneDetection(blocks, i, block, blockText, prev, tag);
                                                            }
                                                        });
                                            }

                                            @Override
                                            public void OnError(@NonNull Call call, @NonNull IOException e)
                                            {
                                                failChunk(blocks, i, "NER error: " + e.getMessage());
                                            }
                                        });
                                    }
                                });
                            }

                            @Override
                            public void onError(String message)
                            {
                                failChunk(blocks, i, "applyCastUpdate error: " + message);
                            }
                        });
                    }

                    @Override
                    public void OnError(@NonNull Call call, @NonNull IOException e)
                    {
                        failChunk(blocks, i, "updateCast error: " + e.getMessage());
                    }
                });
            }
        });
    }

    /**
     * Scene detection as a DEDICATED step (separate from NER), chosen by API-key presence:
     * with an OpenAI key it runs the LLM scene call ({@link GptApiRepository#detectScenes});
     * otherwise it runs the offline {@link OnDeviceSceneAnalyzer}. Either way it is
     * best-effort — a scene failure is swallowed and the chunk still advances. Runs after
     * NER has persisted, before advancing to the next chunk, so the LLM carry-forward
     * ({@link #openScene}) stays correctly ordered and survives chunk retries.
     */
    private void runSceneDetection(final List<TextBlock> blocks, final int i, final TextBlock block,
                                   final String blockText, final String prev, final String tag)
    {
        if (stopped) { return; }

        if (gptApiRepository.hasApiKey())
        {
            String hint = (openScene != null && openScene.description != null) ? openScene.description : "";
            gptApiRepository.detectScenes(blockText, prev, hint, tag, new ApiResponseListener()
            {
                @Override
                public void OnResponse(@NonNull Call call, @NonNull Response response)
                {
                    if (stopped) { return; }
                    persistLlmScenes(block, blockText, extractAssistantContent(response));
                    onChunkPersisted(blocks, i, block);
                }

                @Override
                public void OnError(@NonNull Call call, @NonNull IOException e)
                {
                    if (stopped) { return; }
                    Log.d("ProcessTextFileViewModel", "scene detection failed (skipped): " + e.getMessage());
                    onChunkPersisted(blocks, i, block);
                }
            });
        }
        else
        {
            persistOnDeviceScenes(block, blockText);
            onChunkPersisted(blocks, i, block);
        }
    }

    /**
     * Parse the dedicated scene call's {@code scenes} array, map each scene's within-chunk
     * line range to ABSOLUTE byte offsets, merge any scene carried open across the previous
     * chunk boundary, and persist idempotently. {@link #openScene} advances ONLY here so a
     * chunk retry re-uses the same carried-over open scene. Best-effort: any failure (incl.
     * a null/truncated response) is swallowed.
     */
    private void persistLlmScenes(final TextBlock block, final String blockText, final String content)
    {
        if (content == null) { return; }
        try
        {
            List<String> lines = Arrays.asList(blockText.split("\n", -1));
            List<LlmSceneAnalyzer.ParsedScene> parsed =
                    LlmSceneAnalyzer.parseChunkScenes(content, block.getStartOffset(), lines);
            LlmSceneAnalyzer.CarryResult result = LlmSceneAnalyzer.carryForward(openScene, parsed);
            if (bookSourceId >= 0 && !result.toPersist.isEmpty())
            {
                sceneRepository.persistScenes(projectId, bookSourceId, result.toPersist, "llm", null);
            }
            openScene = result.openScene;
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "LLM scene parse skipped: " + e.getMessage());
        }
    }

    /**
     * Free-tier scene detection: the offline {@link OnDeviceSceneAnalyzer} over this chunk's
     * text. Its drafts are chunk-relative byte offsets, so they are shifted by the block's
     * {@code start_offset} to absolute project offsets before persisting. Best-effort.
     */
    private void persistOnDeviceScenes(final TextBlock block, final String blockText)
    {
        try
        {
            List<SceneDraft> rel = OnDeviceSceneAnalyzer.analyzeText(
                    blockText, OnDeviceSceneAnalyzer.defaultSettingDictionary());
            if (bookSourceId < 0 || rel == null || rel.isEmpty()) { return; }
            long base = block.getStartOffset();
            List<SceneDraft> abs = new ArrayList<>(rel.size());
            for (SceneDraft d : rel)
            {
                abs.add(new SceneDraft(base + d.getStartOffset(), base + d.getEndOffset(),
                        d.getValence(), d.getArousal(), d.getDescription()));
            }
            sceneRepository.persistScenes(projectId, bookSourceId, abs, "on_device", null);
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "on-device scene analysis skipped: " + e.getMessage());
        }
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
