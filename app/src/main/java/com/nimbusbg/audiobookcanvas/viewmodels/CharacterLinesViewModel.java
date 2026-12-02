package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;

import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.TranslationPreferences;

import java.io.File;
import java.util.List;

/**
 * Backs the scene review screen ({@code CharacterLinesFragment}): the scene under
 * review, its lines (byte-span overlap over the immutable BookSource), the user's
 * REVIEWED decision, and the per-scene audio job (Phase 4 — synthesis + bake live in
 * the shared {@link SceneAudioOrchestrator}; this ViewModel only surfaces progress).
 *
 * <p>The old block-keyed record/stitch/bake machinery that used to live here was
 * removed in Phase 5 of the 2026-07-04 scene-anchored plan.</p>
 */
public class CharacterLinesViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final TtsRepository ttsRepository;
    private final MediaStorageRepository mediaStorageRepository;
    private final AudiobookProjectDatabase database;

    private final int currentSceneId;
    private final int currentProjectId;
    private final SceneAudioOrchestrator sceneAudioOrchestrator;

    private final LiveData<Scene> scene;
    private final LiveData<List<CharacterLine>> sceneLines;
    private final LiveData<List<LineTranslation>> sceneTranslations;
    private final LiveData<List<StoryCharacter>> allCharacters;
    private final LiveData<ProjectWithMetadata> projectMetadata;

    private final MutableLiveData<Boolean> ttsInitStatus = new MutableLiveData<>();
    // 0..1 end-to-end progress of the per-scene audio job (SceneAudioOrchestrator.jobProgress:
    // sounds when they are generated, then voices, then the bake); the stage label rides
    // generationStage.
    private final MutableLiveData<Double> sceneAudioProgress = new MutableLiveData<>();
    // Why this screen's last job baked no page (its error message, e.g. "ElevenLabs: out of
    // credits"); null while a job runs and after one that baked. Shown under the stage label.
    private final MutableLiveData<String> generationError = new MutableLiveData<>();

    /**
     * The audio-generation pipeline's user-visible stage, in pipeline order. Owned by
     * the ViewModel (survives rotation) and observed by the fragment to caption the
     * progress bar.
     */
    public enum GenerationStage
    {
        CREATING_SOUNDS,
        GENERATING_LINES,
        BAKING_AUDIO,
        EXPORTING,
        DONE,
        FAILED
    }

    // While this screen's job runs, its stage is the job's PHASE (from the orchestrator's
    // scene status), never a fixed point of its progress: where the phases meet depends on
    // whether the job generates its sounds. DONE / FAILED come from the job's own listener.
    private final MediatorLiveData<GenerationStage> generationStage = new MediatorLiveData<>();
    // True from generateSceneAudio() until that job reports its end. Outside it a status of
    // this scene is not this screen's job (or is a snapshot older than its end) and is ignored.
    private volatile boolean sceneJobActive;

    public CharacterLinesViewModel(@NonNull Application application, int sceneId, int projectId)
    {
        super(application);
        databaseRepository = new AudiobookRepository(application);
        ttsRepository = new TtsRepository(application);
        mediaStorageRepository = new MediaStorageRepository(application);
        database = AudiobookProjectDatabase.getInstance(application);
        sceneAudioOrchestrator = SceneAudioOrchestrator.getInstance(application);
        ttsInitStatus.postValue(false);

        currentSceneId = sceneId;
        currentProjectId = projectId;
        scene = database.sceneDao().getSceneById(sceneId);
        // The scene's lines are whatever overlaps its byte span — container membership
        // is an overlap query, never a stored FK (2026-07-04 scene-anchored plan).
        sceneLines = Transformations.switchMap(scene, s ->
                s == null
                        ? new MutableLiveData<>(null)
                        : database.characterLineDao().getLinesInRange(
                                projectId, s.getStartOffset(), s.getEndOffset()));
        // Display-only translation overlay (Phase 6): the scene span's rows in the
        // ACTIVE target language; a null/empty emission when translation is off or
        // nothing is translated yet (the fragment simply hides the secondary text).
        sceneTranslations = Transformations.switchMap(scene, s -> {
            String activeLang = activeLang();
            return (s == null || activeLang == null)
                    ? new MutableLiveData<>(null)
                    : database.lineTranslationDao().getForRange(
                            projectId, s.getStartOffset(), s.getEndOffset(), activeLang);
        });
        allCharacters = databaseRepository.getAllCharactersByProjectId(projectId);
        projectMetadata = databaseRepository.getProjectWithMetadataById(projectId);

        generationStage.addSource(sceneAudioOrchestrator.getSceneStatus(), running -> {
            SceneAudioOrchestrator.SceneStatus status = running == null ? null : running.get(sceneId);
            if (!sceneJobActive || status == null)
            {
                return;
            }
            GenerationStage stage = stageFor(status.phase);
            if (generationStage.getValue() != stage)
            {
                generationStage.setValue(stage);
            }
        });
    }

    /** Pure: the stage label for a phase of the scene job. */
    static GenerationStage stageFor(SceneAudioOrchestrator.Phase phase)
    {
        switch (phase)
        {
            case SOUNDS:
                return GenerationStage.CREATING_SOUNDS;
            case MIXING:
                return GenerationStage.BAKING_AUDIO;
            default:
                return GenerationStage.GENERATING_LINES;
        }
    }

    /** The active translation target language, or null when translation is off. */
    private String activeLang()
    {
        return TranslationPreferences.isTranslateEnabled(getApplication())
                ? TranslationPreferences.getTargetLanguage(getApplication())
                : null;
    }

    /** The scene under review (drives the header + the reviewed-button state). */
    public LiveData<Scene> getScene()
    {
        return scene;
    }

    /** The scene's lines by byte-span overlap, ordered by start_offset. */
    public LiveData<List<CharacterLine>> getSceneLines()
    {
        return sceneLines;
    }

    /**
     * The scene's translation rows in the active target language (display-only v1) —
     * emits null when translation is off; combined with {@link #getSceneLines()} by
     * line id in the fragment.
     */
    public LiveData<List<LineTranslation>> getSceneTranslations()
    {
        return sceneTranslations;
    }

    public LiveData<List<StoryCharacter>> getAllCharacters()
    {
        return allCharacters;
    }

    public LiveData<ProjectWithMetadata> getProjectMetadata()
    {
        return projectMetadata;
    }

    public LiveData<GenerationStage> getGenerationStage()
    {
        return generationStage;
    }

    /**
     * Why this screen's last audio job baked no page, in the job's own words (a premium failure
     * names the provider and the reason), or null: cleared when a job starts and when one bakes.
     */
    public LiveData<String> getGenerationError()
    {
        return generationError;
    }

    /** 0..1 end-to-end progress of the running per-scene audio job. */
    public LiveData<Double> getSceneAudioProgress()
    {
        return sceneAudioProgress;
    }

    /**
     * Manually (re-)generate this scene's audio via the shared per-scene job chain
     * (Phase 4): synthesize missing content-addressed clips → render this scene's
     * ambience → bake the page. {@code force} so a post-review re-bake always happens
     * even when a page already exists; warm clips make it cheap. Duplicate enqueues
     * of the same scene are dropped by the orchestrator.
     */
    public void generateSceneAudio()
    {
        // The label until the job reports its first phase (it may wait in the queue).
        generationStage.postValue(GenerationStage.GENERATING_LINES);
        sceneAudioProgress.postValue(0.0);
        generationError.postValue(null);
        sceneJobActive = true;
        sceneAudioOrchestrator.enqueueScene(currentProjectId, currentSceneId, true,
                new SceneAudioOrchestrator.SceneAudioListener()
        {
            @Override
            public void onProgress(double fraction)
            {
                // The stage label follows the job's phase (the status source above).
                sceneAudioProgress.postValue(fraction);
            }

            @Override
            public void onEnd(File pageFile)
            {
                // First, so that no status still on its way can put a running stage back.
                sceneJobActive = false;
                sceneAudioProgress.postValue(1.0);
                generationError.postValue(null);
                generationStage.postValue(GenerationStage.DONE);
            }

            @Override
            public void onError(String message)
            {
                Log.e("CharacterLinesViewModel", "generateSceneAudio failed: " + message);
                sceneJobActive = false;
                generationError.postValue(message);
                generationStage.postValue(GenerationStage.FAILED);
            }
        });
    }

    public LiveData<Boolean> getTtsInitStatus()
    {
        if (ttsInitStatus.getValue() == null || !ttsInitStatus.getValue())
        {
            waitForTTS();
        }
        return ttsInitStatus;
    }

    private void waitForTTS()
    {
        String isoLanguageCode = projectMetadata.getValue().audiobookData.getLanguage();
        ttsRepository.initTTS(isoLanguageCode, new TtsInitListener()
        {
            @Override
            public void OnInitSuccess()
            {
                ttsInitStatus.postValue(true);
            }

            @Override
            public void OnInitFailure()
            {
                Log.d("CharacterLinesViewModel", "Failed to initialise TTS");
                ttsInitStatus.postValue(false);
            }
        });
    }

    /**
     * The SCENE's canonical page-audio file in app external storage — what the Play
     * button previews. Resolved for the ACTIVE language (Phase 6): the lang-suffixed
     * translated page when translation is on, else the original unsuffixed name
     * (derived via {@code AudioFileNames} — never stored). The orchestrator publishes
     * the freshly baked page here before exporting a copy to the Music directory.
     *
     * @return the audio File, or null if the project metadata isn't loaded yet
     */
    public File getGeneratedAudioFile()
    {
        ProjectWithMetadata metadata = projectMetadata.getValue();
        if (metadata == null)
        {
            return null;
        }
        String audiobookName = metadata.project.getOutput_audiobook_path();
        File tmpFolder = mediaStorageRepository.makeFolderInAppStorage(audiobookName);
        return new File(tmpFolder,
                AudioFileNames.scenePageFileName(currentProjectId, currentSceneId, activeLang()));
    }

    /**
     * Reassign one line's speaker by the LINE's own row id. With the content-addressed
     * clip cache the old clip is invalidated automatically (its key stops being live
     * and the next GC sweep removes it) — no coupled purge.
     */
    public void updateCharacterForLine(String selectedCharacter, CharacterLine line)
    {
        if (line == null)
        {
            return;
        }
        databaseRepository.updateCharacterForLineId(line.getId(), selectedCharacter);
    }

    /**
     * The user's review decision — the ONLY stored scene lifecycle bit ("store user
     * intent, derive pipeline status"). Reviewing has nothing to do with audio.
     */
    public void setSceneReviewed()
    {
        databaseRepository.setSceneStateById(currentSceneId, "REVIEWED");
    }
}
