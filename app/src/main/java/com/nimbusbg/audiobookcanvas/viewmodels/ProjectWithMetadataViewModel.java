package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.content.SharedPreferences;
import android.icu.util.Calendar;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.preference.PreferenceManager;

import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.BuildConfig;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.DeletedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AppInfo;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.BlockStateSummary;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.ElevenLabsSoundRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.DeleteConfirmation;
import com.nimbusbg.audiobookcanvas.util.NewProjectAutoFill;
import com.nimbusbg.audiobookcanvas.util.ProjectStats;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

public class ProjectWithMetadataViewModel extends AndroidViewModel
{
    private final AudiobookRepository repository;
    private ProjectWithMetadata newProject;
    // Which names a picked book file put into the New Project screen's name and title fields.
    // Kept here, not on the fragment, so a rotation or fold does not forget that the user never
    // typed them.
    private final NewProjectAutoFill newProjectAutoFill;
    SharedPreferences preferences;
    
    
    private LiveData<List<ProjectWithMetadata>> allProjectsWithMetadata;

    /** The book's ElevenLabs sounds (the project screen's "Regenerate ElevenLabs sounds"). */
    private final Supplier<ElevenLabsSoundRepository> elevenLabsSounds;
    /**
     * Counting and forgetting them. Not {@link #statsExecutor}: a forget waits for a scene job that
     * is buying sounds (the repository's lock), which can take minutes.
     */
    private final Executor elevenLabsSoundsExecutor;
    /** The executor above when this ViewModel made it (shut down with it), else null. */
    @Nullable
    private final ExecutorService ownSoundsExecutor;
    /** Per book: the ViewModel is shared by the screens of the nav graph, so by every book opened. */
    private final Map<Integer, MutableLiveData<Integer>> elevenLabsSoundCounts = new HashMap<>();
    
    public void createEmptyNewProject()
    {
        newProject = new ProjectWithMetadata();
        
        Date currentTime = Calendar.getInstance().getTime();
        newProject.project = new AudiobookProject(getResourceString(R.string.xmlProjectFileVersion),
                false,
                0,
                getResourceString(R.string.defaultAudiobookProjName),
                "",
                getResourceString(R.string.defaultAudiobookProjName) + ".xml",
                getResourceString(R.string.defaultAudiobookTitle),
                currentTime,
                currentTime);
        newProject.appInfo = new AppInfo(0, BuildConfig.VERSION_NAME, getAndroidVersion(), getDeviceName());
        newProject.audiobookData = new AudiobookData(0, getResourceString(R.string.defaultAudiobookTitle), "", Locale.getDefault().toLanguageTag().replace('-', '_'), "");
    }
    
    public ProjectWithMetadataViewModel(@NonNull Application application)
    {
        this(application, null, null);
    }

    /**
     * Test seam: the book's ElevenLabs sounds over a repository and an executor of the test's
     * choosing (null = the app database's repository, built on first use, and this ViewModel's own
     * thread).
     */
    @VisibleForTesting
    public ProjectWithMetadataViewModel(@NonNull Application application,
                                        @Nullable ElevenLabsSoundRepository elevenLabsSounds,
                                        @Nullable Executor elevenLabsSoundsExecutor)
    {
        super(application);
        this.elevenLabsSounds = elevenLabsSounds != null ? () -> elevenLabsSounds
                : new Supplier<ElevenLabsSoundRepository>()
                {
                    private ElevenLabsSoundRepository built;

                    @Override
                    public synchronized ElevenLabsSoundRepository get()
                    {
                        if (built == null)
                        {
                            built = new ElevenLabsSoundRepository(application);
                        }
                        return built;
                    }
                };
        if (elevenLabsSoundsExecutor != null)
        {
            this.elevenLabsSoundsExecutor = elevenLabsSoundsExecutor;
            this.ownSoundsExecutor = null;
        }
        else
        {
            this.ownSoundsExecutor = Executors.newSingleThreadExecutor();
            this.elevenLabsSoundsExecutor = ownSoundsExecutor;
        }

        preferences = PreferenceManager.getDefaultSharedPreferences(application.getApplicationContext());
        
        repository = new AudiobookRepository(application);
        newProjectAutoFill = new NewProjectAutoFill(getResourceString(R.string.defaultAudiobookProjName),
                getResourceString(R.string.defaultAudiobookTitle));
        createEmptyNewProject();
        allProjectsWithMetadata = repository.getAllProjectsWithMetadata();
    }
    
    public String getAndroidVersion()
    {
        String release = Build.VERSION.RELEASE;
        int sdkVersion = Build.VERSION.SDK_INT;
        return "Android SDK: " + sdkVersion + " (" + release + ")";
    }
    
    public String getDeviceName()
    {
        String manufacturer = Build.MANUFACTURER;
        String model = Build.MODEL;
        if (model.startsWith(manufacturer))
        {
            return model;
        } else
        {
            return (manufacturer + " " + model);
        }
    }
    
    public ProjectWithMetadata getNewProject()
    {
        return newProject;
    }
    
    public void setProjectName(String projectName) {
        if (newProject != null) {
            newProject.project.setProjectName(projectName);
        }
    }
    
    /**
     * A book file was picked for the pending new project: name the project AND the book after it
     * ({@link NewProjectAutoFill}), each unless the user has typed a name of their own. The book
     * title is what the shelf card shows, so it is what tells two imports apart.
     *
     * @return what the name and title fields must show now; a null field stays as it is
     */
    public NewProjectAutoFill.Filled namesForPickedFile(String fileDisplayName)
    {
        NewProjectAutoFill.Filled filled = newProjectAutoFill.onFilePicked(
                newProject.project.getProjectName(), newProject.audiobookData.getBookTitle(), fileDisplayName);
        if (filled.projectName != null)
        {
            newProject.project.setProjectName(filled.projectName);
        }
        if (filled.bookTitle != null)
        {
            newProject.audiobookData.setBookTitle(filled.bookTitle);
        }
        return filled;
    }
    
    public void setBookName(String bookTitle) {
        if (newProject != null) {
            newProject.audiobookData.setBookTitle(bookTitle);
        }
    }
    
    public void setAuthorName(String author) {
        if (newProject != null) {
            newProject.audiobookData.setAuthor(author);
        }
    }
    
    public void setDescriptionText(String description) {
        if (newProject != null) {
            newProject.audiobookData.setDescription(description);
        }
    }
    
    public void setSelectedFileUri(String uri) {
        if (newProject != null) {
            newProject.project.setInputFilePath(uri);
        }
    }
    
    public void insertNewProject(String projName, String title, String author, String descr, String uri, InsertedItemListener onInsertListener)
    {
        createEmptyNewProject();
        newProject.project.setProjectName(projName);
        newProject.project.setInputFilePath(uri);
        newProject.audiobookData.setBookTitle(title);
        newProject.audiobookData.setAuthor(author);
        newProject.audiobookData.setDescription(descr);
        
        repository.insertProjectWithMetadata(newProject.project, newProject.appInfo, newProject.audiobookData, onInsertListener);
    }
    
    private String getResourceString(int resourceID)
    {
        return getApplication().getResources().getString(resourceID);
    }
    
    // ---- confirming a delete --------------------------------------------------------------------
    // The delete dialog names the projects it deletes (name, book file, scene count). Those are
    // read off the main thread, so a screen ASKS for a confirmation here and opens its dialog when
    // the answer arrives. The answer is a one-shot: the screen consumes it as it takes it, so a
    // rotation does not reopen a dialog the user has closed. This ViewModel is shared by the
    // shelf and the project screen, so each has an answer of its own (util/DeleteConfirmation).

    private final MutableLiveData<DeleteConfirmation> projectDeleteConfirmation = new MutableLiveData<>();
    private final MutableLiveData<DeleteConfirmation> shelfDeleteConfirmation = new MutableLiveData<>();

    /** The project screen asks to confirm deleting its project. */
    public void requestProjectDeleteConfirmation(int projectId)
    {
        requestDeleteConfirmation(Collections.singletonList(projectId), projectDeleteConfirmation);
    }

    public LiveData<DeleteConfirmation> getProjectDeleteConfirmation()
    {
        return projectDeleteConfirmation;
    }

    public void consumeProjectDeleteConfirmation()
    {
        projectDeleteConfirmation.setValue(null);
    }

    /** The shelf asks to confirm deleting its selected projects, named in the order of {@code projectIds}. */
    public void requestShelfDeleteConfirmation(List<Integer> projectIds)
    {
        requestDeleteConfirmation(projectIds, shelfDeleteConfirmation);
    }

    public LiveData<DeleteConfirmation> getShelfDeleteConfirmation()
    {
        return shelfDeleteConfirmation;
    }

    public void consumeShelfDeleteConfirmation()
    {
        shelfDeleteConfirmation.setValue(null);
    }

    private void requestDeleteConfirmation(List<Integer> projectIds, MutableLiveData<DeleteConfirmation> answer)
    {
        final List<Integer> ids = new ArrayList<>(projectIds);
        repository.loadProjectDeleteSummaries(ids,
                summaries -> answer.postValue(new DeleteConfirmation(ids, summaries)));
    }

    public void deleteProjectWithMetadataById(int id, DeletedItemListener onDeleteListener)
    {
        repository.deleteProjectWithMetadataById(id, onDeleteListener);
    }

    public void deleteProjectsWithMetadataByIds(List<Integer> ids, DeletedItemListener onDeleteListener)
    {
        repository.deleteProjectsWithMetadataByIds(ids, onDeleteListener);
    }

    /**
     * Clear THIS project's per-line TTS clip cache (see
     * {@code AudiobookRepository.clearLineClipCache}): the clips it produces and no other
     * project needs. Destructive for the cache only — the next Generate on one of its scenes
     * re-requests the scene's voices, so the UI must show a confirmation warning before
     * calling this.
     */
    public void clearAudioCache(int id, DeletedItemListener onDeleteListener)
    {
        repository.clearLineClipCache(id, onDeleteListener);
    }
    
    /**
     * How many ElevenLabs sounds the book has stored ({@code ElevenLabsSoundRepository
     * .countProjectSounds}); null until the first {@link #refreshElevenLabsSoundCount} answers.
     * Main thread.
     */
    public LiveData<Integer> getElevenLabsSoundCount(int projectId)
    {
        return elevenLabsSoundCount(projectId);
    }

    /** Counts the book's ElevenLabs sounds again, off the main thread, and posts the count. */
    public void refreshElevenLabsSoundCount(int projectId)
    {
        final MutableLiveData<Integer> count = elevenLabsSoundCount(projectId);
        elevenLabsSoundsExecutor.execute(() -> count.postValue(elevenLabsSounds.get().countProjectSounds(projectId)));
    }

    /**
     * Deletes the book's ElevenLabs sounds, rows and files (the user confirmed: the next scene jobs
     * buy them again), off the main thread; then posts the count again and calls {@code onDone} on
     * that thread. Waits for a scene job that is buying sounds.
     */
    public void forgetElevenLabsSounds(int projectId, @Nullable DeletedItemListener onDone)
    {
        final MutableLiveData<Integer> count = elevenLabsSoundCount(projectId);
        elevenLabsSoundsExecutor.execute(() -> {
            ElevenLabsSoundRepository sounds = elevenLabsSounds.get();
            sounds.forgetProjectSounds(projectId);
            count.postValue(sounds.countProjectSounds(projectId));
            if (onDone != null)
            {
                onDone.onDelete();
            }
        });
    }

    private MutableLiveData<Integer> elevenLabsSoundCount(int projectId)
    {
        synchronized (elevenLabsSoundCounts)
        {
            MutableLiveData<Integer> count = elevenLabsSoundCounts.get(projectId);
            if (count == null)
            {
                count = new MutableLiveData<>();
                elevenLabsSoundCounts.put(projectId, count);
            }
            return count;
        }
    }

    //TODO: do the same for the other methods of the repository
    
    public LiveData<List<ProjectWithMetadata>> getAllProjectsWithMetadata()
    {
        return allProjectsWithMetadata;
    }

    /** Live chunk-state snapshot for every project — drives the shelf's status pills. */
    public LiveData<List<BlockStateSummary>> getBlockStateSummaries()
    {
        return repository.getBlockStateSummaries();
    }
    
    /** Target languages the stats card reports audio for (mirrors TranslationPreferences). */
    private static final String[] STATS_TARGET_LANGS = {"bg_BG", "fr_FR"};
    private final ExecutorService statsExecutor = Executors.newSingleThreadExecutor();

    /**
     * Whole-audiobook progress for the Project Setup screen: recomputed (on a background
     * executor — the audio counts are file probes) whenever the project's blocks, scenes,
     * characters, or metadata change, so the card stays live while processing/baking runs
     * elsewhere. Counting rules live in the pure {@link ProjectStats#compute}.
     */
    public LiveData<ProjectStats> getProjectStats(int projectId)
    {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(getApplication());
        MediaStorageRepository mediaStorage = new MediaStorageRepository(getApplication());

        LiveData<ProjectWithMetadata> metadata = repository.getProjectWithMetadataById(projectId);
        LiveData<List<TextBlock>> blocks = repository.getTextBlocksByProjectId(projectId);
        LiveData<List<Scene>> scenes = database.sceneDao().getScenesByProjectId(projectId);
        LiveData<List<StoryCharacter>> characters = repository.getAllCharactersByProjectId(projectId);

        MediatorLiveData<ProjectStats> stats = new MediatorLiveData<>();
        Runnable recompute = () -> {
            final ProjectWithMetadata meta = metadata.getValue();
            final List<TextBlock> blockList = blocks.getValue();
            final List<Scene> sceneList = scenes.getValue();
            final List<StoryCharacter> characterList = characters.getValue();
            final File folder = (meta == null || meta.project == null) ? null
                    : mediaStorage.makeFolderInAppStorage(meta.project.getOutput_audiobook_path());
            statsExecutor.execute(() -> stats.postValue(ProjectStats.compute(
                    projectId, blockList, sceneList, characterList, folder, STATS_TARGET_LANGS)));
        };
        stats.addSource(metadata, m -> recompute.run());
        stats.addSource(blocks, b -> recompute.run());
        stats.addSource(scenes, s -> recompute.run());
        stats.addSource(characters, c -> recompute.run());
        return stats;
    }

    @Override
    protected void onCleared()
    {
        statsExecutor.shutdown();
        if (ownSoundsExecutor != null)
        {
            // A forget already queued still runs to its end.
            ownSoundsExecutor.shutdown();
        }
        super.onCleared();
    }

    public LiveData<ProjectWithMetadata> getProjectWithMetadataById(int id)
    {
        return repository.getProjectWithMetadataById(id);
    }
    
    public void updateProjectWithMetadata(int id, String projectNameStr, String bookNameStr, String authorNameStr, String projectDescriptionStr)
    {
        Date currentTime = Calendar.getInstance().getTime();
        String newAudiobookName = projectNameStr + ".mp3";
        repository.updateProjectWithMetadata(id, projectNameStr, newAudiobookName, bookNameStr, authorNameStr, projectDescriptionStr, currentTime);
    }
    
    /** Whether any OpenAI key has been entered (validated or not). */
    public boolean hasApiKey()
    {
        return ApiKeyPreferences.hasApiKey(getApplication());
    }

    /** Gate for project creation: the SELECTED analysis model's current key has passed its Settings check. */
    public boolean hasValidatedApiKey()
    {
        return com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.isReady(getApplication());
    }

    /** True when a free cloud model (not OpenAI) analyses the book. */
    public boolean usesCloudModel()
    {
        return com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.usesChain(getApplication());
    }
}

