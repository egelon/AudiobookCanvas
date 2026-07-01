package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeInputBuilder;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.data.repository.AmbienceLibraryRepository;
import com.nimbusbg.audiobookcanvas.data.repository.AudioMixingRepository;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeInput;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Response;
import zeroonezero.android.audio_mixer.AudioMixer;

public class CharacterLinesViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final TtsRepository ttsRepository;
    private final MediaStorageRepository mediaStorageRepository;
    private final AudioMixingRepository audioMixingRepository;
    private final AmbienceLibraryRepository ambienceLibraryRepository;
    private final AudiobookProjectDatabase database;
    private GptApiRepository gptApiRepository;

    private int currentTextblockId;
    private LiveData<TextBlockWithData> currentTextBlockWithData;
    private LiveData<List<StoryCharacter>> allCharacters;
    private LiveData<ProjectWithMetadata> projectMetadata;
    
    private MutableLiveData<Boolean> ttsInitStatus = new MutableLiveData<>();
    private MutableLiveData<Boolean> wavFilesStitched = new MutableLiveData<>();
    
    private MutableLiveData<Integer> processedUtterances;
    // Lines may be synthesized in parallel (OpenAI requests fire concurrently), so
    // the running tally is tracked atomically and posted to processedUtterances.
    private final AtomicInteger processedCount = new AtomicInteger(0);

    private AudioMixer audioMixer;
    private int numCharacterLines;
    // One-shot guards: the fragment launches these stages from observers on
    // ViewModel-scoped LiveData, which re-deliver their last value to the new
    // view after rotation. Without these flags a rotation would restart the
    // (long-running) stitch / background-music mixing against the same files.
    private boolean combineVoicesStarted;
    private boolean backgroundMusicStarted;
    
    public CharacterLinesViewModel(@NonNull Application application, int textblockId, int projectId)
    {
        super(application);
        databaseRepository = new AudiobookRepository(application);
        ttsRepository = new TtsRepository(application);
        mediaStorageRepository = new MediaStorageRepository(application);
        audioMixingRepository = new AudioMixingRepository(application);
        ambienceLibraryRepository = new AmbienceLibraryRepository(application);
        database = AudiobookProjectDatabase.getInstance(application);
        gptApiRepository = new GptApiRepository(application);
        ttsInitStatus.postValue(false);
        wavFilesStitched.postValue(false);
        currentTextblockId = textblockId;
        currentTextBlockWithData = databaseRepository.getTextBlockWithDataByTextBlockId(currentTextblockId);
        allCharacters = databaseRepository.getAllCharactersByProjectId(projectId);
        projectMetadata = databaseRepository.getProjectWithMetadataById(projectId);
        
    
        processedUtterances = new MutableLiveData<Integer>(0);
        numCharacterLines = 0;
        
        
    }
    
    public void setNumCharacterLines(int numCharacterLines)
    {
        this.numCharacterLines = numCharacterLines;
    }
    
    
    
    public LiveData<Boolean> getTtsInitStatus()
    {
        Log.d("CharacterLinesViewModel", "getTtsInitStatus");
        // Check if ttsInitStatus is null OR its value is false
        if (ttsInitStatus.getValue() == null || !ttsInitStatus.getValue()) {
            Log.d("CharacterLinesViewModel", "Not initialised - waiting for TTS");
            waitForTTS();
        }
        return ttsInitStatus;
    }
    
    public MutableLiveData<Boolean> getWavFilesStitched()
    {
        Log.d("CharacterLinesViewModel", "wavFilesStitched");
        // Check if ttsInitStatus is null OR its value is false
        return wavFilesStitched;
    }
    
    private void waitForTTS()
    {
        String isoLanguageCode = projectMetadata.getValue().audiobookData.getLanguage();
        ttsRepository.initTTS(isoLanguageCode, new TtsInitListener()
        {
            @Override
            public void OnInitSuccess()
            {
                Log.d("CharacterLinesViewModel", "Post value TTS initialised");
                ttsInitStatus.postValue(true); // Update LiveData
            }
            
            @Override
            public void OnInitFailure()
            {
                Log.d("CharacterLinesViewModel", "Failed to initialise TTS");
                ttsInitStatus.postValue(false); // Handle failure
            }
        });
    }
    
    
    
    public LiveData<List<StoryCharacter>> getAllCharacters()
    {
        return allCharacters;
    }
    
    public LiveData<TextBlockWithData> getTextBlockWithData()
    {
        return currentTextBlockWithData;
    }
    
    public LiveData<ProjectWithMetadata> getProjectMetadata()
    {
        return projectMetadata;
    }
    
    private String getVoiceByCharacterName(String charName)
    {
        for(StoryCharacter character : allCharacters.getValue())
        {
            if(charName.equals(character.getName()))
            {
                return character.getVoice();
            }
        }
        return "en-us-x-tpd-network";
    }
    
    public static float mapIntToFloatRange(int currentVal, int maxVal) {
        if (currentVal < 0 || currentVal > maxVal) {
            throw new IllegalArgumentException("currentVal must be within the range of 0 to maxVal.");
        }
        if (maxVal == 0) {
            throw new IllegalArgumentException("maxVal must not be 0.");
        }
        
        return (float) currentVal / maxVal;
    }
    
    public MutableLiveData<Integer> getProcessedUtterances()
    {
        return processedUtterances;
    }
    
    public int getNumCharacterLines()
    {
        return numCharacterLines;
    }

    /**
     * The stitched per-block audio file in app external storage (the merged voices,
     * before background music is mixed in and moved to the Music directory). This is
     * the reliably-present file to preview with the Play button — same path that
     * {@link #addBackgroundMusic} reads as its source.
     *
     * @return the audio File, or null if the block / project metadata isn't loaded yet
     */
    public File getGeneratedAudioFile()
    {
        TextBlockWithData data = currentTextBlockWithData.getValue();
        ProjectWithMetadata metadata = projectMetadata.getValue();
        if (data == null || metadata == null)
        {
            return null;
        }
        String audiobookName = metadata.project.getOutput_audiobook_path();
        String generatedAudioPath = data.textBlock.getGeneratedAudioPath();
        File tmpFolder = mediaStorageRepository.makeFolderInAppStorage(audiobookName);
        return mediaStorageRepository.getAudioFile(tmpFolder.getAbsolutePath(), generatedAudioPath);
    }
    
    public void recordAllCharacterLines(MixingProcessListener processingListener)
    {
        wavFilesStitched.postValue(false);
        // Starting a fresh generation run; re-arm the one-shot mixing guards.
        combineVoicesStarted = false;
        backgroundMusicStarted = false;

        processedCount.set(0);
        processedUtterances.postValue(0);

        List<CharacterLine> characterLines = currentTextBlockWithData.getValue().characterLines;
        String audiobookName = projectMetadata.getValue().project.getOutput_audiobook_path();

        VoiceMode mode = VoicePreferences.getVoiceMode(getApplication());

        for (CharacterLine line : characterLines)
        {
            if (mode == VoiceMode.ON_DEVICE)
            {
                recordCharacterLine(audiobookName, line, new TtsUtteranceListener()
                {
                    @Override
                    public void OnUtteranceStart(String s)
                    {
                        Log.d("CharacterLinesViewModel", "OnUtteranceStart: " + s);
                    }

                    @Override
                    public void OnUtteranceDone(String s)
                    {
                        processedUtterances.postValue(processedCount.incrementAndGet());
                        Log.d("CharacterLinesViewModel", "OnUtteranceDone: " + s);
                    }

                    @Override
                    public void OnUtteranceError(String s)
                    {
                        processedUtterances.postValue(processedCount.incrementAndGet());
                        Log.e("CharacterLinesViewModel", "OnUtteranceError: " + s);
                    }
                });
            }
            else
            {
                recordOpenAiVoiceCharacterLine(audiobookName, line, new ApiResponseListener()
                {
                    @Override
                    public void OnResponse(@NonNull Call call, @NonNull Response response) throws IOException
                    {
                        processedUtterances.postValue(processedCount.incrementAndGet());
                    }

                    @Override
                    public void OnError(@NonNull Call call, @NonNull IOException e)
                    {
                        processedUtterances.postValue(processedCount.incrementAndGet());
                    }
                });
            }
        }
    }
    
    public void combineVoices(MixingProcessListener processingListener)
    {
        // Guard against the fragment re-invoking this after a rotation re-delivers
        // the processedUtterances value to the recreated observer.
        if (combineVoicesStarted)
        {
            return;
        }
        combineVoicesStarted = true;
        String audiobookName = projectMetadata.getValue().project.getOutput_audiobook_path();
        int currentTextBlockId = currentTextBlockWithData.getValue().textBlock.getId();
        String generatedAudioPath = currentTextBlockWithData.getValue().textBlock.getGeneratedAudioPath();
    
        // Create the temporary folder if it doesn't exist
        File tmpFolder = mediaStorageRepository.makeFolderInAppStorage(audiobookName);
    
        // List to store the matching WAV files
        List<File> matchingFiles = mediaStorageRepository.getMatchingFilesForId(tmpFolder, currentTextBlockId, ".mp3");
    
        //create the stitched output file
        File outputFile = mediaStorageRepository.createChild(tmpFolder.getAbsolutePath(), generatedAudioPath);
    
        Log.d("CharacterLinesViewModel", "stitchAudioFiles");
        stitchAudioFiles(audiobookName, matchingFiles, outputFile, processingListener);
        
    }
    
    private void stitchAudioFiles(String audiobookName, List<File> matchingFiles, File outputFile, MixingProcessListener processingListener)
    {
        audioMixingRepository.stitchAudioFiles(audiobookName, matchingFiles, outputFile, new AudioMixer.ProcessingListener()
        {
            @Override
            public void onProgress(double progress)
            {
                processingListener.onProgress(progress);
            }
    
            @Override
            public void onEnd()
            {
                processingListener.onEnd();
                mediaStorageRepository.deleteFiles(matchingFiles);
                wavFilesStitched.postValue(true);
                audioMixingRepository.Release();
            }
        });
    }
    
    private static File appendToFileFilename(File originalFile, String stringToAppend)
    {
        if (originalFile == null || !originalFile.exists()) {
            throw new IllegalArgumentException("The file does not exist.");
        }
        
        String filePath = originalFile.getAbsolutePath();
        String parentDir = originalFile.getParent();
        String filename = originalFile.getName();
        
        int dotIndex = filename.lastIndexOf('.');
        if (dotIndex == -1) {
            // No extension found
            return new File(parentDir, filename + stringToAppend);
        }
        
        // Split the filename into base name and extension
        String baseName = filename.substring(0, dotIndex);
        String extension = filename.substring(dotIndex); // Includes the dot
        
        // Construct the new filename
        String newFilename = baseName + stringToAppend + extension;
        
        return new File(parentDir, newFilename);
    }
    
    /**
     * Bake the layered soundscape (task 16) for the current block under the stitched
     * narration, then move the result to the Music directory. Replaces the old hardcoded
     * single-track {@code R.raw.enchanted_duel} mix. Gated by
     * {@link SoundscapePreferences#isEnabled}: when soundscape is OFF the stitched
     * narration is exported as-is (no ambience). All DB reads + the mixer call run off the
     * main thread on {@code databaseWriteExecutor}.
     */
    public void addBackgroundMusic(MixingProcessListener processingListener)
    {
        // Guard against the fragment re-invoking this after a rotation re-delivers
        // the wavFilesStitched value to the recreated observer.
        if (backgroundMusicStarted)
        {
            return;
        }
        backgroundMusicStarted = true;

        final TextBlock block = currentTextBlockWithData.getValue().textBlock;
        String generatedAudioPath = block.getGeneratedAudioPath();
        final String audiobookName = projectMetadata.getValue().project.getOutput_audiobook_path();
        final String musicRelPath = "AudiobookCanvas" + File.separator + audiobookName;

        // Create the temporary folder if it doesn't exist
        File tmpFolder = mediaStorageRepository.makeFolderInAppStorage(audiobookName);
        final File mergedAudioFile = mediaStorageRepository.getAudioFile(tmpFolder.getAbsolutePath(), generatedAudioPath);

        // Soundscape disabled -> export the stitched narration as the final page, no mixing.
        if (!SoundscapePreferences.isEnabled(getApplication()))
        {
            AudiobookProjectDatabase.databaseWriteExecutor.execute(
                    () -> moveToMusicDirectory(mergedAudioFile, musicRelPath));
            return;
        }

        File pageWithAudio = null;
        try
        {
            pageWithAudio = appendToFileFilename(mergedAudioFile, "_bgAudio");
        }
        catch (IllegalArgumentException e)
        {
            Log.e("CharacterLinesViewModel", "finalPageWithAudio: " + e.getMessage());
            return;
        }
        final File finalPageWithAudio = pageWithAudio;

        AudiobookProjectDatabase.databaseWriteExecutor.execute(() ->
        {
            List<SoundscapeInput> inputs = buildSoundscapeInputs(block, mergedAudioFile);
            audioMixingRepository.mixSoundscape(mergedAudioFile, finalPageWithAudio, inputs, new AudioMixer.ProcessingListener()
            {
                @Override
                public void onProgress(double progress)
                {
                    //processingListener.onProgress(progress);
                }

                @Override
                public void onEnd()
                {
                    moveToMusicDirectory(finalPageWithAudio, musicRelPath);
                    //audioMixingRepository.Release();
                }
            });
        });
    }

    /**
     * Assemble the soundscape inputs for a block (runs on a background executor). Loads the
     * scenes overlapping the block (task 07 DAO), selects each scene's layers from the
     * ambience catalog (task 13 {@link SoundscapeSelector}), resolves asset file paths, and
     * delegates to the pure {@link SoundscapeInputBuilder} (timeline task 15 + scheduler
     * task 14). Per-line durations are approximated from the stitched page duration because
     * the per-line clips are deleted after stitching.
     */
    private List<SoundscapeInput> buildSoundscapeInputs(TextBlock block, File mergedAudioFile)
    {
        int projectId = block.getProjectId();

        // The bundled CC0 catalog is seeded lazily on first bake — without this the
        // ambienceAsset table is empty and no layers are ever selected. Synchronous +
        // idempotent; we're already on the DB executor thread here.
        ambienceLibraryRepository.ensureSeeded();

        List<Scene> scenes = database.sceneDao()
                .getScenesOverlapping(projectId, block.getStartOffset(), block.getEndOffset());

        List<AmbienceAsset> catalog = new ArrayList<>(database.ambienceAssetDao().getBundled());
        catalog.addAll(database.ambienceAssetDao().getForProject(projectId));
        Map<Integer, AmbienceAsset> assetsById = new HashMap<>();
        for (AmbienceAsset asset : catalog)
        {
            assetsById.put(asset.getId(), asset);
        }

        boolean oneShotsEnabled = SoundscapePreferences.areOneShotsEnabled(getApplication());
        int bedVolume = SoundscapePreferences.getBedVolume(getApplication());
        int oneShotVolume = SoundscapePreferences.getOneShotVolume(getApplication());

        List<SoundscapeInputBuilder.SceneSpec> sceneSpecs = new ArrayList<>();
        for (Scene scene : scenes)
        {
            SoundscapeSelector.SceneMood mood = new SoundscapeSelector.SceneMood(
                    scene.getValence(), scene.getArousal(), scene.getIntensityLevel(),
                    scene.getDescription(), scene.getPrimaryAtmosphere(), scene.getSecondaryAtmosphere());

            List<SoundscapeSelector.SceneLayerSpec> specs = SoundscapeSelector.selectLayers(mood, catalog);
            List<SoundscapeInputBuilder.LayerSpec> layers = new ArrayList<>();
            for (SoundscapeSelector.SceneLayerSpec spec : specs)
            {
                boolean isOneShot = "ONESHOT".equals(spec.getRole());
                if (isOneShot && !oneShotsEnabled)
                {
                    continue;
                }
                AmbienceAsset asset = assetsById.get(spec.getAssetId());
                if (asset == null)
                {
                    continue;
                }
                // Bundled assets are shipped as assets/-relative paths; the mixer needs a
                // real File, so extract/resolve to an absolute path here. Skip if it can't
                // be resolved (e.g. a missing/un-curated asset).
                File assetFile = ambienceLibraryRepository.resolveBundledFile(asset);
                if (assetFile == null)
                {
                    continue;
                }
                int volume = isOneShot ? oneShotVolume : bedVolume;
                // Deterministic per (block, scene, asset) so a re-bake is reproducible.
                long seed = ((long) block.getId() * 1_000_003L)
                        + ((long) scene.getId() * 31L) + spec.getAssetId();
                layers.add(new SoundscapeInputBuilder.LayerSpec(
                        assetFile.getAbsolutePath(), spec.getRole(), volume,
                        spec.getOneshotFrequencyPerMin(), seed));
            }
            sceneSpecs.add(new SoundscapeInputBuilder.SceneSpec(
                    scene.getStartOffset(), scene.getEndOffset(), layers));
        }

        String[] rawLines = block.getText() == null ? new String[0] : block.getText().split("\n", -1);
        long totalUs = audioMixingRepository.getDurationUs(mergedAudioFile);
        long[] durations = SoundscapeInputBuilder.proportionalDurationsUs(rawLines, totalUs);
        return SoundscapeInputBuilder.build(block.getStartOffset(), rawLines, durations, sceneSpecs);
    }

    private void moveToMusicDirectory(File file, String relativePath)
    {
        try
        {
            mediaStorageRepository.moveFileToMusicDirectory(file, relativePath);
        }
        catch (IOException ex)
        {
            Log.e("CharacterLinesViewModel", "Problem moving file to Music directory: " + ex.getMessage());
        }
    }


    
    public void recordCharacterLine(String folderName, CharacterLine characterLine, TtsUtteranceListener listener)
    {
        TextBlock currentTextBlock = currentTextBlockWithData.getValue().textBlock;
        String characterVoice = getVoiceByCharacterName(characterLine.getCharacterName());
        
        ttsRepository.speakCharacterLine(characterLine.getLine(), characterVoice, folderName, currentTextBlock.getLineAudioPath(characterLine.getStartIndex()), new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
                listener.OnUtteranceStart(s);
            }
    
            @Override
            public void OnUtteranceDone(String s)
            {
                listener.OnUtteranceDone(s);
            }
    
            @Override
            public void OnUtteranceError(String s)
            {
                listener.OnUtteranceError(s);
            }
        });
    }
    
    private void recordOpenAiVoiceCharacterLine(String folderName, CharacterLine characterLine, ApiResponseListener listener)
    {
        TextBlock currentTextBlock = currentTextBlockWithData.getValue().textBlock;

        String stored = getVoiceByCharacterName(characterLine.getCharacterName());
        String voice = VoicePreferences.isOpenAiVoice(stored) ? stored : VoicePreferences.defaultOpenAiVoice();

        String fileName = currentTextBlock.getLineAudioPath(characterLine.getStartIndex());

        gptApiRepository.getSpeech(characterLine.getLine(), voice, "tts_" + fileName, new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                try
                {
                    File exportFolder = new File(getApplication().getExternalFilesDir(null), folderName);
                    if (!exportFolder.exists() && !exportFolder.mkdirs())
                    {
                        Log.v("TTS_REPOSITORY", "Couldn't find or create export folder " + exportFolder);
                    }
                    File sampleAudioFile = new File(exportFolder, fileName);

                    InputStream is = response.body().byteStream();
                    FileOutputStream fos = new FileOutputStream(sampleAudioFile);
                    int read = 0;
                    byte[] buffer = new byte[1024];
                    while ((read = is.read(buffer)) > 0)
                    {
                        fos.write(buffer, 0, read);
                    }
                    fos.close();
                    is.close();

                    listener.OnResponse(call, response);
                }
                catch (IOException e)
                {
                    Log.e("Error", e.getMessage());
                }
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                Log.e("Error", e.getMessage());
                listener.OnError(call, e);
            }
        });
    }
    
    public void updateCharacter(String selectedCharacter, int itemIndex, int textblockId)
    {
        databaseRepository.updateCharacter(selectedCharacter, itemIndex, textblockId);
    }
    
    public void setCurrentTextblockDone()
    {
        databaseRepository.setTextBlockStateById(currentTextblockId, BlockState.REVIEWED);
    }
}
