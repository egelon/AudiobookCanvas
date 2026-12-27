package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.DeletedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.DocumentExtractionListener;
import com.nimbusbg.audiobookcanvas.data.listeners.FileOperationListener;
import com.nimbusbg.audiobookcanvas.data.listeners.FileSampleListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.GptLanguageIdentification;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BookSourceRepository;
import com.nimbusbg.audiobookcanvas.data.repository.DocumentImportRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TextFileRepository;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Response;

public class TextChunkingViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final TextFileRepository fileRepository;
    private final DocumentImportRepository documentImportRepository;
    private final BookSourceRepository bookSourceRepository;
    // Written on the extraction executor thread, read on the OkHttp callback
    // thread (in OnLanguageResponse); volatile guarantees visibility across the
    // hand-off, matching the isCancelled convention used elsewhere.
    private volatile String extractedText;
    private LiveData<ProjectWithTextBlocks> currentProjectWithTextBlocks;
    private int projID;
    private Uri fileUri;
    private boolean areTextBlocksInserted;
    // Guards a one-time kickoff of the language detection + chunking pipeline.
    // The ViewModel survives configuration changes, so this prevents the work
    // from restarting (and duplicating DB rows / GPT calls) when the fragment
    // view is recreated on rotation.
    private boolean chunkingStarted;
    // One-shot guard so the chunk -> processing navigation only happens once,
    // even though the Room LiveData re-delivers its cached value after rotation.
    private boolean navigatedToProcessing;
    private final GptApiRepository gptApiRepository;
    // Emits a user-facing message when extraction fails (DRM, scanned/empty, unsupported),
    // so the chunking screen can show it instead of spinning forever.
    private final MutableLiveData<String> extractionError = new MutableLiveData<>();

    public boolean areTextBlocksInserted()
    {
        return areTextBlocksInserted;
    }

    public LiveData<String> getExtractionError()
    {
        return extractionError;
    }

    public boolean hasNavigatedToProcessing()
    {
        return navigatedToProcessing;
    }

    public void setNavigatedToProcessing(boolean navigated)
    {
        this.navigatedToProcessing = navigated;
    }
    
    public TextChunkingViewModel(@NonNull Application application, int proj_id, String textFileUri)
    {
        super(application);
        
        databaseRepository = new AudiobookRepository(application);
        fileRepository = new TextFileRepository(application);
        documentImportRepository = new DocumentImportRepository(application);
        bookSourceRepository = new BookSourceRepository(application);

        projID = proj_id;
        fileUri = Uri.parse(textFileUri);
        areTextBlocksInserted = false;
        chunkingStarted = false;
        navigatedToProcessing = false;
        gptApiRepository = new GptApiRepository(application);
    }
    
    public void setDialogueStartEndChar(char start, char end)
    {
        fileRepository.setDialogueStartChar(start);
        fileRepository.setDialogueEndChar(end);
    }
    
    public void getTextFileLanguage()
    {
        if (chunkingStarted)
        {
            return;
        }
        chunkingStarted = true;

        documentImportRepository.extractText(fileUri, new DocumentExtractionListener()
        {
            @Override
            public void OnTextExtracted(String text)
            {
                extractedText = text;
                fileRepository.getTextStartSample(extractedText, new FileSampleListener()
                {
                    @Override
                    public void OnSampleLoaded(String sample)
                    {
                        // Free cloud / on-device models: a short sample is plenty to name the language and
                        // keeps the on-device model's prompt reading to seconds instead of a minute.
                        String langSample = com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.usesChain(getApplication())
                                && sample != null && sample.length() > 2000 ? sample.substring(0, 2000) : sample;
                        gptApiRepository.getTextLanguage(langSample, "langSample", new ApiResponseListener()
                        {
                            @Override
                            public void OnResponse(@NonNull Call call, @NonNull Response response)
                            {
                                OnLanguageResponse(response);
                            }

                            @Override
                            public void OnError(@NonNull Call call, @NonNull IOException e)
                            {
                                OnLanguageError(e.getMessage());
                            }
                        });
                    }
                });
            }

            @Override
            public void OnDrmProtected()
            {
                chunkingStarted = false;
                Log.d("TextChunkingViewModel", "Selected file is DRM-protected and cannot be imported");
                extractionError.postValue("This file is DRM-protected and can't be imported. Try a DRM-free file.");
            }

            @Override
            public void OnExtractionError(Exception e)
            {
                chunkingStarted = false;
                Log.d("TextChunkingViewModel", "Text extraction failed: " + e.getMessage());
                extractionError.postValue(e.getMessage() != null
                        ? e.getMessage()
                        : "This file could not be imported.");
            }
        });
    }
    
    private void OnLanguageResponse(Response response)
    {
        Gson gson = new Gson();
        try {
            String jsonBody = response.body().string();
            Log.d("TextChunkingViewModel", "OnCompletionResponse received response: " + jsonBody);
            
            try
            {
                GptChatResponse gptResponse = gson.fromJson(jsonBody, GptChatResponse.class);
                
                if(gptResponse.hasError())
                {
                    Log.d("gptResponse", "error: " + gptResponse.getError().getMessage());
                    Log.d("gptResponse", "error type: " + gptResponse.getError().getType());
                    OnLanguageError(gptResponse.getError().getMessage());
                }
                else
                {
                   //and here we parse the response and get the language
                    String responseContent = gptResponse.getChoices().get(0).getMessage().getContent();
                    try {
                        GptLanguageIdentification languageIdentification = gson.fromJson(responseContent, GptLanguageIdentification.class);
                        setDialogueStartEndChar(languageIdentification.getDialogue_start(), languageIdentification.getDialogue_end());
                        databaseRepository.storeProjectLanguageByProjectId(projID, languageIdentification.getLanguage());
    
                        fileRepository.GetSanitisedChunks(extractedText, new FileOperationListener()
                        {
                            @Override
                            public void OnFileLoaded(String data)
                            {
                                Log.d("TextChunkingFragment", "OnFileLoaded");
                            }
        
                            @Override
                            public void OnFileChunked(ArrayList<String> chunks, ArrayList<String> paragraphStarts)
                            {
                                // Source-of-truth cutover (Task 05): write the immutable
                                // per-project source file (the byte-exact concatenation of
                                // the emitted chunk strings) FIRST, then insert the blocks.
                                // insertTextBlocks stamps each block's byte offsets from the
                                // same chunk partition, so readSpan(start,end) returns exactly
                                // the block text during processing. Inserting blocks inside the
                                // writeSource callback guarantees the BookSource row exists
                                // before the user can navigate to the processing screen.
                                String fullSource = BookSourceRepository.concatSource(chunks);
                                bookSourceRepository.writeSource(projID, fullSource, new InsertedItemListener()
                                {
                                    @Override
                                    public void onInsert(int sourceId)
                                    {
                                        databaseRepository.insertTextBlocks(projID, chunks, paragraphStarts, new InsertedItemListener()
                                        {
                                            @Override
                                            public void onInsert(int itemId)
                                            {
                                                areTextBlocksInserted = true;
                                            }
                                        });
                                    }
                                });
                            }
        
                            @Override
                            public void OnChunkingStopped()
                            {
                                Log.d("TextChunkingFragment", "textChunkingViewModel.chunkInputFile OnChunkingStopped");
                            }
                        });
                        
                        
                    } catch (com.google.gson.JsonSyntaxException ex) {
                        Log.d("ProcessTextFileViewModel", "storeCharactersForTextBlock couldn't parse completion json: " + ex);
                        OnLanguageError("unreadable language reply");
                    }
                }
            }
            catch (com.google.gson.JsonSyntaxException ex)
            {
                Log.d("TextChunkingViewModel", "OnCompletionResponse Problem parsing response: " + ex);
                OnLanguageError("unreadable reply");
            }
        }
        catch (IOException e)
        {
            // Handle the exception.
            Log.d("TextChunkingViewModel", "OnCompletionResponse exception: " + e.getMessage());
            OnLanguageError(e.getMessage());
        }
    }
    
    private void OnLanguageError(String error)
    {
        Log.d("TextChunkingViewModel", "OnCompletionError exception: " + error);
        // The pass failed/was canceled and produced no text blocks, so allow a
        // future getTextFileLanguage() call to retry it.
        chunkingStarted = false;
        if (!"Canceled".equals(error))
        {
            // Say why instead of spinning forever (the fragment shows extractionError); back + re-pick retries.
            extractionError.postValue("Could not detect the book's language: " + (error != null ? error : "unknown error")
                    + ". Go back and pick the file again to retry.");
        }
        if ("Canceled".equals(error))
        {
            Log.d("TextChunkingViewModel", "request was canceled");
        }
    }
    
    public LiveData<List<TextBlock>> getTextBlocksByProjectId(int prj_id)
    {
        return databaseRepository.getTextBlocksByProjectId(prj_id);
    }
    
    public void cleanupProject(DeletedItemListener listener)
    {
        if(!areTextBlocksInserted)
        {
            fileRepository.StopChunking();
            databaseRepository.deleteProjectWithMetadataById(projID, listener);
        }
    }
    
    @Override
    protected void onCleared() {
        super.onCleared();
        cleanupProject(() -> {
            Log.d("TextChunkingViewModel", "onCleared");
        });
    }
}