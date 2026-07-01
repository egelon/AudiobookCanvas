package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.analysis.BedSegmentPlanner;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeInputBuilder;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.data.repository.AmbienceLibraryRepository;
import com.nimbusbg.audiobookcanvas.data.repository.AmbienceRenderRepository;
import com.nimbusbg.audiobookcanvas.data.repository.AudioMixingRepository;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeInput;
import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeResolutionRepository;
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
    private final AmbienceRenderRepository ambienceRenderRepository;
    private final SoundscapeResolutionRepository soundscapeResolutionRepository;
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
    // Real per-line clip timings captured in combineVoices BEFORE stitching deletes the
    // clips (Phase 5 scene-aligned baking). Null when unavailable/untrusted — the bake
    // then falls back to the proportional estimate. A single VOLATILE immutable holder
    // (not two parallel fields) so a re-triggered run racing an in-flight bake can never
    // tear the index/duration pair — the reader always sees a consistent capture or null.
    private volatile ClipCapture clipCapture;

    /** Immutable (indices, durations) pair captured for one stitch run. */
    private static final class ClipCapture
    {
        final int[] startIndices;
        final long[] durationsUs;

        ClipCapture(int[] startIndices, long[] durationsUs)
        {
            this.startIndices = startIndices;
            this.durationsUs = durationsUs;
        }
    }
    
    public CharacterLinesViewModel(@NonNull Application application, int textblockId, int projectId)
    {
        super(application);
        databaseRepository = new AudiobookRepository(application);
        ttsRepository = new TtsRepository(application);
        mediaStorageRepository = new MediaStorageRepository(application);
        audioMixingRepository = new AudioMixingRepository(application);
        ambienceLibraryRepository = new AmbienceLibraryRepository(application);
        ambienceRenderRepository = new AmbienceRenderRepository(application);
        soundscapeResolutionRepository = new SoundscapeResolutionRepository(application);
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

        // A stale copy of the output page can match the block-id glob on a re-bake. It must
        // never reach the mixer (constructing the mixer truncates the output file first, so
        // it would be read back as a zero-byte input) and never be deleted with the line
        // clips after a successful stitch — by then it IS the fresh output.
        List<File> inputFiles = AudioMixingRepository.excludeOutputFile(matchingFiles, outputFile);
        if (inputFiles.size() < matchingFiles.size())
        {
            Log.w("CharacterLinesViewModel", "combineVoices: dropped stale output page from inputs for block " + currentTextBlockId);
        }
        if (inputFiles.isEmpty())
        {
            // Nothing was synthesized (TTS error callbacks still advance the processed
            // counter, so this stage fires even when every request failed). Starting the
            // mixer with zero inputs would throw unchecked on the executor thread and
            // kill the app — stop here and surface the error instead.
            Log.e("CharacterLinesViewModel", "combineVoices: no line audio files for block " + currentTextBlockId + " — nothing to stitch");
            processingListener.onError("No synthesized line audio found for this block — regenerate the audio and try again.");
            return;
        }

        // Measure + stitch on a background thread: both parse every clip's headers (real
        // file I/O). The stitch itself reports back asynchronously either way.
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() ->
        {
            captureClipDurations(currentTextBlockId, inputFiles);
            Log.d("CharacterLinesViewModel", "stitchAudioFiles");
            stitchAudioFiles(audiobookName, inputFiles, outputFile, processingListener);
        });
    }

    /**
     * Capture each per-line clip's REAL duration before stitching deletes the files (Phase 5
     * scene-aligned timing — replaces the proportional estimate whenever available). The
     * capture is trusted only when EVERY input parses as this block's canonical line-clip
     * name ({@code textBlock_<id>_Line_<n>.mp3}) — belt-and-braces on top of the strict
     * matcher in {@code getMatchingFilesForId}: any foreign file would desynchronize
     * durations from the stitched audio, so the capture goes null and the bake falls back
     * to the proportional estimate instead.
     */
    private void captureClipDurations(int blockId, List<File> matchingFiles)
    {
        clipCapture = null;
        if (matchingFiles == null || matchingFiles.isEmpty())
        {
            return;
        }
        int[] indices = new int[matchingFiles.size()];
        long[] durations = new long[matchingFiles.size()];
        for (int i = 0; i < matchingFiles.size(); i++)
        {
            String name = matchingFiles.get(i).getName();
            // The naming scheme lives on TextBlock, next to its encoder getLineAudioPath.
            int lineIndex = TextBlock.parseLineAudioIndex(blockId, name);
            if (lineIndex < 0)
            {
                Log.w("CharacterLinesViewModel", "captureClipDurations: unexpected file '" + name
                        + "' — falling back to proportional durations");
                return;
            }
            indices[i] = lineIndex;
            durations[i] = audioMixingRepository.getDurationUs(matchingFiles.get(i));
        }
        clipCapture = new ClipCapture(indices, durations);
    }
    
    private void stitchAudioFiles(String audiobookName, List<File> matchingFiles, File outputFile, MixingProcessListener processingListener)
    {
        audioMixingRepository.stitchAudioFiles(audiobookName, matchingFiles, outputFile, new MixingProcessListener()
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
                // Release() joins the mixer's processing thread — and onEnd runs ON that
                // thread, so releasing inline would self-join and park the thread forever
                // (one leaked thread per stitched block). Hop to the executor instead.
                AudiobookProjectDatabase.databaseWriteExecutor.execute(audioMixingRepository::Release);
            }

            @Override
            public void onError(String message)
            {
                // Keep the per-line clips for a retry and leave wavFilesStitched false:
                // the pipeline stops at this stage visibly instead of hanging silently.
                Log.e("CharacterLinesViewModel", "stitchAudioFiles failed: " + message);
                processingListener.onError(message);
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
                    // Pre-rendered bed WAVs are raw PCM (large); free them as soon as the
                    // page is published.
                    deleteRenderWorkDir(block.getId());
                    //audioMixingRepository.Release();
                }
            });
        });
    }

    /**
     * Assemble the soundscape inputs for a block (runs on the DB write executor).
     *
     * <p>Phase 5 — scene-aligned baking. Consumes the {@code SceneLayer} rows persisted by
     * the deferred resolution pass (Phase 4) instead of re-deriving layers from scene mood:
     * per overlapping scene, its resolved BED layers become {@link BedSegmentPlanner}
     * windows (merged across scene cuts for carry-over, with crossfade/fade envelopes) and
     * its ONESHOT layers are scheduled deterministically inside the scene's time window
     * ({@link SoundscapeInputBuilder#buildWindows}); everything is then composed into ONE
     * page-length ambience WAV ({@link AmbienceRenderRepository#renderAmbienceTrack} —
     * the mixer library has no per-input loop/fade and divides by its input count, so a
     * single track keeps narration loudness constant). The block timeline uses the REAL
     * per-clip durations captured in {@code combineVoices} when trusted, else the
     * proportional estimate. Self-heals: if no overlapping scene has resolved layers yet
     * but owned assets exist, the idempotent resolution pass is run once.</p>
     */
    private List<SoundscapeInput> buildSoundscapeInputs(TextBlock block, File mergedAudioFile)
    {
        int projectId = block.getProjectId();

        // Seed the owned bundles (idempotent, serialized process-wide) so a first-ever bake
        // has a catalog to resolve against.
        ambienceLibraryRepository.ensureSeeded();

        List<Scene> scenes = database.sceneDao()
                .getScenesOverlapping(projectId, block.getStartOffset(), block.getEndOffset());
        if (scenes.isEmpty())
        {
            return new ArrayList<>();
        }

        // The per-scene layers resolved by Phase 4. If none exist yet but the user owns
        // assets (e.g. a project processed before the resolution pass existed), run the
        // deterministic, idempotent pass once and re-read.
        Map<Integer, List<SceneLayer>> layersByScene = loadSceneLayers(scenes);
        if (layersByScene.isEmpty()
                && !database.ambienceAssetDao().getOwnedBundledAssets().isEmpty())
        {
            soundscapeResolutionRepository.resolveProjectSoundscapeSync(projectId);
            layersByScene = loadSceneLayers(scenes);
        }

        // Layer -> asset lookup (global bundled + this project's generated assets).
        Map<Integer, AmbienceAsset> assetsById = new HashMap<>();
        for (AmbienceAsset asset : database.ambienceAssetDao().getBundled())
        {
            assetsById.put(asset.getId(), asset);
        }
        for (AmbienceAsset asset : database.ambienceAssetDao().getForProject(projectId))
        {
            assetsById.put(asset.getId(), asset);
        }

        boolean oneShotsEnabled = SoundscapePreferences.areOneShotsEnabled(getApplication());
        int userBedVolume = SoundscapePreferences.getBedVolume(getApplication());
        int userOneShotVolume = SoundscapePreferences.getOneShotVolume(getApplication());

        List<SoundscapeInputBuilder.SceneSpec> sceneSpecs = new ArrayList<>();
        for (Scene scene : scenes)
        {
            List<SceneLayer> rows = layersByScene.get(scene.getId());
            List<SoundscapeInputBuilder.LayerSpec> layers = new ArrayList<>();
            if (rows != null)
            {
                for (SceneLayer row : rows)
                {
                    boolean isOneShot = "ONESHOT".equals(row.getRole());
                    if (isOneShot && !oneShotsEnabled)
                    {
                        continue;
                    }
                    AmbienceAsset asset = assetsById.get(row.getAssetId());
                    if (asset == null)
                    {
                        continue;
                    }
                    // Bundled assets ship as assets/-relative paths; the renderer/mixer
                    // need a real File. Skip when unresolvable (missing asset).
                    File assetFile = ambienceLibraryRepository.resolveBundledFile(asset);
                    if (assetFile == null)
                    {
                        continue;
                    }
                    // The resolved volume is relative to the default mix level; the user's
                    // slider scales the whole bus (default slider position == identity).
                    int volume = scaleVolume(row.getVolume(),
                            isOneShot ? userOneShotVolume : userBedVolume,
                            isOneShot ? SoundscapePreferences.DEFAULT_ONESHOT_VOLUME
                                      : SoundscapePreferences.DEFAULT_BED_VOLUME);
                    layers.add(new SoundscapeInputBuilder.LayerSpec(
                            assetFile.getAbsolutePath(), row.getRole(), volume,
                            row.getOneshotFrequencyPerMin(), row.getSeed()));
                }
            }
            sceneSpecs.add(new SoundscapeInputBuilder.SceneSpec(
                    scene.getStartOffset(), scene.getEndOffset(), layers));
        }

        // Timeline: real captured per-clip durations when trusted, else proportional.
        // One volatile read — a consistent capture pair or null, never a torn mix.
        final ClipCapture capture = clipCapture;
        String[] rawLines = block.getText() == null ? new String[0] : block.getText().split("\n", -1);
        long[] durations = SoundscapeInputBuilder.durationsFromClips(
                capture == null ? null : capture.startIndices,
                capture == null ? null : capture.durationsUs,
                rawLines.length);
        if (durations == null || sumOf(durations) <= 0)
        {
            long totalUs = audioMixingRepository.getDurationUs(mergedAudioFile);
            durations = SoundscapeInputBuilder.proportionalDurationsUs(rawLines, totalUs);
        }
        long pageDurationUs = sumOf(durations);

        List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                block.getStartOffset(), rawLines, durations, sceneSpecs);

        // Beds become planner windows -> exact-length segments (carry-over merge +
        // crossfades + envelopes); scheduled one-shots pass through. Both are then
        // composed into ONE page-length ambience WAV — the mixer divides every sample by
        // its input count, so narration + exactly one ambience track keeps narration at a
        // constant loudness regardless of how dense the soundscape is.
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

        // Pre-clean this block's render dir: a previous bake that failed before its mix
        // completed leaves its ambience WAV behind (cleanup lives in the mix onEnd), so
        // clearing here bounds the cache to at most one track per block.
        File workDir = renderWorkDirFor(block.getId());
        deleteRenderWorkDir(block.getId());

        File ambienceTrack =
                ambienceRenderRepository.renderAmbienceTrack(segments, oneshots, pageDurationUs, workDir);
        List<SoundscapeInput> inputs = new ArrayList<>();
        if (ambienceTrack != null)
        {
            // Gains, placement and scheduling are baked into the track: full volume, at 0.
            inputs.add(new SoundscapeInput(
                    ambienceTrack, "BED", 100, 0L, pageDurationUs, false, null));
        }
        return inputs;
    }

    /** The resolved {@code SceneLayer} rows per scene id; scenes without rows are absent. */
    private Map<Integer, List<SceneLayer>> loadSceneLayers(List<Scene> scenes)
    {
        Map<Integer, List<SceneLayer>> byScene = new HashMap<>();
        for (Scene scene : scenes)
        {
            List<SceneLayer> rows = database.sceneLayerDao().getLayersForScene(scene.getId());
            if (rows != null && !rows.isEmpty())
            {
                byScene.put(scene.getId(), rows);
            }
        }
        return byScene;
    }

    /**
     * Scale a resolved layer volume by the user's mix slider, where the slider's DEFAULT
     * position is the identity (the resolved volumes were authored against the defaults).
     */
    private static int scaleVolume(int layerVolume, int userVolume, int referenceDefault)
    {
        if (referenceDefault <= 0)
        {
            return SoundscapePreferences.clampVolume(layerVolume);
        }
        return SoundscapePreferences.clampVolume(
                (int) Math.round(layerVolume * (double) userVolume / referenceDefault));
    }

    private static long sumOf(long[] values)
    {
        long sum = 0;
        if (values != null)
        {
            for (long v : values)
            {
                sum += v;
            }
        }
        return sum;
    }

    /** Cache dir holding this block's pre-rendered bed WAVs; deleted after publish. */
    private File renderWorkDirFor(int blockId)
    {
        return new File(getApplication().getCacheDir(), "soundscape" + File.separator + "block_" + blockId);
    }

    private void deleteRenderWorkDir(int blockId)
    {
        File dir = renderWorkDirFor(blockId);
        File[] files = dir.listFiles();
        if (files != null)
        {
            for (File f : files)
            {
                if (!f.delete())
                {
                    Log.w("CharacterLinesViewModel", "Could not delete rendered bed " + f);
                }
            }
        }
        if (dir.exists() && !dir.delete())
        {
            Log.w("CharacterLinesViewModel", "Could not delete render work dir " + dir);
        }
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
