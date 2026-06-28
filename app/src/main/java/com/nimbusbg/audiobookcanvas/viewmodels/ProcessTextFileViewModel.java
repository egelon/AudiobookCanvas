package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.net.Uri;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.FileOperationListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.RosterFrozenListener;
import com.nimbusbg.audiobookcanvas.data.listeners.RosterListener;
import com.nimbusbg.audiobookcanvas.data.listeners.SweepPersistedListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.listeners.VoiceNameProvider;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TextFileRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Response;


public class ProcessTextFileViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final TextFileRepository fileRepository;
    private final GptApiRepository gptApiRepository;
    private final TtsRepository ttsRepository;
    private static final int MAX_CONTEXT_LINES = 3;
    private static final int MAX_CONTEXT_CHARS = 400;
    private ArrayList<String> textChunks;
    private boolean isProcessingStarted;
    private boolean isErrorRetryStarted;
    private ArrayList<String> voices;
    private ArrayList<TextBlockWithData> textBlocks;
    private final int projectId;
    private int pass1SweepsInitiated = 0;
    private int pass1SweepsCompleted = 0;
    private final MutableLiveData<Boolean> buildingCastStatus = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> pass1Complete = new MutableLiveData<>(false);
    // Set true when Pass 1 finishes and we navigate to reconciliation; consumed once on return.
    private volatile boolean awaitingReconciliation = false;

    private LiveData<ProjectWithTextBlocks> currentProjectWithTextBlocks;
    private MutableLiveData<Boolean> ttsInitStatus = new MutableLiveData<>();
    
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

    public LiveData<Boolean> getBuildingCastStatus()
    {
        return buildingCastStatus;
    }

    public LiveData<Boolean> getPass1Complete()
    {
        return pass1Complete;
    }

    /** Fragment calls this after it has navigated to reconciliation, so the replayed
     *  LiveData value can't re-trigger navigation when the view is recreated on return. */
    public void clearPass1Complete()
    {
        pass1Complete.postValue(false);
    }

    /** Called by the Fragment in onResume. Starts Pass 2 exactly once, and only if a
     *  reconciliation round just resolved by freezing the roster (approve/auto). If the
     *  user rejected (cast wiped, still unfrozen) this is a no-op. */
    public void startPass2IfFrozen()
    {
        if (!awaitingReconciliation) { return; }
        awaitingReconciliation = false; // consume synchronously: re-entrant onResume calls bail out
        databaseRepository.isRosterFrozen(projectId, new RosterFrozenListener()
        {
            @Override
            public void onRosterFrozen(boolean frozen)
            {
                if (frozen) { fetchCharactersForUnprocessedTextBlocks(); }
                // not frozen => rejected => cast wiped => do nothing
            }
        });
    }

    // U2 single entry point. roster_frozen == 0 -> Pass 1 (sweep+freeze) then Pass 2.
    // roster_frozen == 1 (resume) -> straight to the existing Pass-2 attribute loop.
    public void startProcessing()
    {
        isProcessingStarted = true;
        databaseRepository.isRosterFrozen(projectId, new RosterFrozenListener()
        {
            @Override
            public void onRosterFrozen(boolean frozen)
            {
                if (frozen)
                {
                    fetchCharactersForUnprocessedTextBlocks();   // Pass 2 (unchanged)
                }
                else
                {
                    performPass1SweepForUnprocessedBlocks();     // Pass 1
                }
            }
        });
    }

    private void performPass1SweepForUnprocessedBlocks()
    {
        List<TextBlock> toSweep = new ArrayList<>();
        ProjectWithTextBlocks data = currentProjectWithTextBlocks.getValue();
        if (data != null && data.textBlocks != null)
        {
            for (TextBlock b : data.textBlocks)
            {
                if (b.getState() == BlockState.NOT_REQUESTED)
                {
                    toSweep.add(b);
                }
            }
        }

        synchronized (this)
        {
            pass1SweepsCompleted = 0;
            pass1SweepsInitiated = toSweep.size();
        }

        if (toSweep.isEmpty())
        {
            // Nothing to sweep -> signal completion so the Fragment can navigate to reconciliation.
            signalPass1Complete();
            return;
        }

        buildingCastStatus.postValue(true);
        for (TextBlock b : toSweep)
        {
            performPass1Sweep(b, "SWEEP_" + b.getId());
        }
    }

    private void performPass1Sweep(TextBlock textBlock, String tag)
    {
        gptApiRepository.sweepMentions(textBlock.getText(), tag, new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response)
            {
                OnSweepResponse(response, textBlock);
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                Log.d("ProcessTextFileViewModel", "Pass1 sweep error for block "
                        + textBlock.getId() + ": " + e.getMessage());
                onPass1SweepDone();   // count errors as done so the barrier never deadlocks
            }
        });
    }

    private void OnSweepResponse(Response response, TextBlock textBlock)
    {
        Gson gson = new Gson();
        try
        {
            String jsonBody = response.body().string();
            Log.d("ProcessTextFileViewModel", "OnSweepResponse received response: " + jsonBody);
            GptChatResponse gptResponse = gson.fromJson(jsonBody, GptChatResponse.class);

            if (gptResponse == null || gptResponse.hasError()
                    || gptResponse.getChoices() == null || gptResponse.getChoices().isEmpty())
            {
                onPass1SweepDone();
                return;
            }
            if ("length".equals(gptResponse.getChoices().get(0).getFinish_reason()))
            {
                onPass1SweepDone();
                return;
            }

            String content = gptResponse.getChoices().get(0).getMessage().getContent();
            GptCompletion sweep = gson.fromJson(content, GptCompletion.class);
            databaseRepository.runRosterSweep(
                    textBlock.getProjectId(),
                    sweep,
                    () -> ttsRepository.getRandomVoiceName(),
                    this::onPass1SweepDone);   // counted done only AFTER persistence
        }
        catch (Exception e)
        {
            Log.d("ProcessTextFileViewModel", "OnSweepResponse parse/IO error for block "
                    + textBlock.getId() + ": " + e.getMessage());
            onPass1SweepDone();
        }
    }

    private synchronized void onPass1SweepDone()
    {
        pass1SweepsCompleted++;
        if (pass1SweepsCompleted >= pass1SweepsInitiated)
        {
            if (!isProcessingStarted)
            {
                // User pressed Stop during Pass 1: do not freeze, do not start Pass 2.
                buildingCastStatus.postValue(false);
                return;
            }
            signalPass1Complete();
        }
    }

    private void signalPass1Complete()
    {
        buildingCastStatus.postValue(false);
        if (!isProcessingStarted)
        {
            // User pressed Stop during Pass 1: do not advance to reconciliation.
            return;
        }
        awaitingReconciliation = true;
        pass1Complete.postValue(true); // Fragment observes -> navigates to ReconciliationFragment
    }

    public void fetchCharactersForUnprocessedTextBlocks()
    {
        isProcessingStarted = true;
        for(TextBlock textBlock : currentProjectWithTextBlocks.getValue().textBlocks)
        {
            if(textBlock.getState() == BlockState.NOT_REQUESTED)
            {
                performNamedEntityRecognition(textBlock, "TAG_" + String.valueOf(textBlock.getId()));
            }
        }
    }
    
    public void retryErrorTextBlocks()
    {
        isErrorRetryStarted = true;
        for(TextBlock textBlock : currentProjectWithTextBlocks.getValue().textBlocks)
        {
            if(textBlock.getState() == BlockState.ERROR)
            {
                performNamedEntityRecognition(textBlock, "TAG_" + String.valueOf(textBlock.getId()));
            }
        }
    }
    
    public void stopCharacterRequests()
    {
        isProcessingStarted = false;
        isErrorRetryStarted = false;
        buildingCastStatus.postValue(false);
        for (TextBlock textBlock : currentProjectWithTextBlocks.getValue().textBlocks)
        {
            if (textBlock.getState() == BlockState.WAITING_RESPONSE)
            {
                setTextBlockStateById(textBlock.getId(), BlockState.NOT_REQUESTED);
            }
        }
        
        Log.d("ProcessTextFileViewModel", "stopRequests");
        gptApiRepository.stopQueuedRequests();
    }
    
    public void performNamedEntityRecognition(TextBlock textBlock, String tag)
    {
        setTextBlockStateById(textBlock.getId(), BlockState.WAITING_RESPONSE);
        final String precedingContext = buildPrecedingContext(textBlock);
        databaseRepository.buildRosterForProject(textBlock.getProjectId(), new RosterListener()
        {
            @Override
            public void onRoster(String roster)
            {
                gptApiRepository.getCompletion(textBlock.getText(), roster, precedingContext, tag, new ApiResponseListener()
                {
                    @Override
                    public void OnResponse(@NonNull Call call, @NonNull Response response)
                    {
                        Log.d("ProcessTextFileViewModel", "OnResponse received for request: " + call.request().body().toString());
                        OnCompletionResponse(response, textBlock);
                    }

                    @Override
                    public void OnError(@NonNull Call call, @NonNull IOException e)
                    {
                        OnCompletionError(e.getMessage(), textBlock);
                    }
                });
            }
        });
    }

    // Returns the trailing up-to-MAX_CONTEXT_LINES non-empty lines of the immediately-preceding
    // block (in document/processing order), capped at MAX_CONTEXT_CHARS. This is READ-ONLY context
    // for cross-block speaker attribution; it is never persisted or duplicated into block text.
    // Returns null when there is no predecessor (e.g. the first block).
    private String buildPrecedingContext(TextBlock textBlock)
    {
        ProjectWithTextBlocks projectWithBlocks = currentProjectWithTextBlocks.getValue();
        if (projectWithBlocks == null || projectWithBlocks.textBlocks == null)
        {
            return null;
        }
        List<TextBlock> blocks = projectWithBlocks.textBlocks;
        int currentIndex = blocks.indexOf(textBlock);
        if (currentIndex <= 0)
        {
            return null;
        }
        String previousText = blocks.get(currentIndex - 1).getText();
        return extractTrailingContext(previousText);
    }

    // Extracts the last MAX_CONTEXT_LINES non-empty newline-delimited lines (preserving order),
    // total length capped at MAX_CONTEXT_CHARS.
    private String extractTrailingContext(String text)
    {
        if (text == null || text.trim().isEmpty())
        {
            return null;
        }
        String[] allLines = text.split("\n");
        ArrayList<String> trailing = new ArrayList<>();
        for (int i = allLines.length - 1; i >= 0 && trailing.size() < MAX_CONTEXT_LINES; i--)
        {
            String line = allLines[i].trim();
            if (!line.isEmpty())
            {
                trailing.add(0, line); // prepend to preserve original order
            }
        }
        if (trailing.isEmpty())
        {
            return null;
        }
        StringBuilder context = new StringBuilder();
        for (String line : trailing)
        {
            if (context.length() > 0)
            {
                context.append("\n");
            }
            context.append(line);
        }
        String result = context.toString();
        if (result.length() > MAX_CONTEXT_CHARS)
        {
            // Keep the END (closest to the boundary) when over the cap.
            result = result.substring(result.length() - MAX_CONTEXT_CHARS);
        }
        return result;
    }


    private void OnCompletionResponse(Response response, TextBlock textBlock)
    {
        Gson gson = new Gson();
        try {
            String jsonBody = response.body().string();
            Log.d("ProcessTextFileViewModel", "OnCompletionResponse received response: " + jsonBody);
    
            try
            {
                GptChatResponse gptResponse = gson.fromJson(jsonBody, GptChatResponse.class);
            
                if(gptResponse.hasError())
                {
                    Log.d("gptResponse", "error: " + gptResponse.getError().getMessage());
                    Log.d("gptResponse", "error type: " + gptResponse.getError().getType());
                    setTextBlockStateById(textBlock.getId(), BlockState.ERROR);
                }
                else
                {
                    String finishReason = null;
                    if (gptResponse.getChoices() != null && !gptResponse.getChoices().isEmpty())
                    {
                        finishReason = gptResponse.getChoices().get(0).getFinish_reason();
                    }
                    if ("length".equals(finishReason))
                    {
                        // Length-truncated structured output is unrepairable: do NOT persist partial lines.
                        Log.d("ProcessTextFileViewModel", "NER response truncated (finish_reason=length) for block "
                                + textBlock.getId() + " - marking ERROR.");
                        setTextBlockStateById(textBlock.getId(), BlockState.ERROR);
                    }
                    else
                    {
                        storeCharactersForTextBlock(gptResponse, textBlock, new InsertedMultipleItemsListener()
                        {
                            @Override
                            public void onInsert(List<Long> itemIds)
                            {
                                Log.d("ProcessTextFileViewModel", "OnCompletionResponse - inserted " + String.valueOf(itemIds.size()) + " lines for text block ID: " + String.valueOf(textBlock.getId()));
                                setTextBlockStateById(textBlock.getId(), BlockState.NOT_REVIEWED);
                            }
                        });
                    }
                }
            }
            catch (com.google.gson.JsonSyntaxException ex)
            {
                Log.d("ProcessTextFileViewModel", "OnCompletionResponse Problem parsing response: " + ex);
                setTextBlockStateById(textBlock.getId(), BlockState.ERROR);
            }
        }
        catch (IOException e)
        {
            // Handle the exception.
            Log.d("ProcessTextFileViewModel", "OnCompletionResponse exception: " + e.getMessage());
            setTextBlockStateById(textBlock.getId(), BlockState.ERROR);
        }
    }
    
    private void OnCompletionError(String error,  TextBlock textBlock)
    {
        Log.d("ProcessTextFileViewModel", "OnCompletionError exception: " + error);
        if (error.equals("Canceled"))
        {
            setTextBlockStateById(textBlock.getId(), BlockState.NOT_REQUESTED);
        }
        else
        {
            setTextBlockStateById(textBlock.getId(), BlockState.ERROR);
        }
    }
    
    public void setTextBlockStateById(int textBlock_Id, BlockState state)
    {
        databaseRepository.setTextBlockStateById(textBlock_Id, state);
    }
    
    
    
    public void storeCharactersForTextBlock(GptChatResponse apiResponse, TextBlock textBlock, InsertedMultipleItemsListener onInsertListener) {
        Gson gson = new Gson();
        String responseContent = apiResponse.getChoices().get(0).getMessage().getContent();
        try {
            GptCompletion completion = gson.fromJson(responseContent, GptCompletion.class);
            databaseRepository.persistNerResult(
                    textBlock.getProjectId(),
                    textBlock.getId(),
                    completion,
                    () -> ttsRepository.getRandomVoiceName(),
                    true,
                    onInsertListener);
        } catch (com.google.gson.JsonSyntaxException ex) {
            Log.d("ProcessTextFileViewModel", "storeCharactersForTextBlock couldn't parse completion json: " + ex);
            setTextBlockStateById(textBlock.getId(), BlockState.ERROR);
        }
    }

    public void destroyTTS()
    {
        ttsInitStatus.postValue(false);
        ttsRepository.destroyTTS();
    }

    @Override
    protected void onCleared()
    {
        super.onCleared();
        // The nav-graph-scoped ViewModel is cleared only on genuine teardown
        // (never on rotation). Release any in-flight GPT requests here instead of
        // from the fragment's onDestroyView, which fires on every rotation.
        gptApiRepository.stopQueuedRequests();
    }

}

