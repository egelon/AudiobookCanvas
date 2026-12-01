package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.content.SharedPreferences;
import android.icu.util.Calendar;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.preference.PreferenceManager;

import androidx.lifecycle.MediatorLiveData;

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
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.ProjectNameAutoFill;
import com.nimbusbg.audiobookcanvas.util.ProjectStats;

import java.io.File;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ProjectWithMetadataViewModel extends AndroidViewModel
{
    private final AudiobookRepository repository;
    private ProjectWithMetadata newProject;
    // Which name a picked book file put into the New Project screen's name field. Kept here,
    // not on the fragment, so a rotation or fold does not forget that the user never typed it.
    private final ProjectNameAutoFill projectNameAutoFill;
    SharedPreferences preferences;
    
    
    private LiveData<List<ProjectWithMetadata>> allProjectsWithMetadata;
    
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
        super(application);
    
        preferences = PreferenceManager.getDefaultSharedPreferences(application.getApplicationContext());
        
        repository = new AudiobookRepository(application);
        projectNameAutoFill = new ProjectNameAutoFill(getResourceString(R.string.defaultAudiobookProjName));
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
     * A book file was picked for the pending new project: name the project after it
     * ({@link ProjectNameAutoFill}) unless the user has typed a name of their own.
     *
     * @return the name the name field must show now, or null when the field stays as it is
     */
    public String projectNameForPickedFile(String fileDisplayName)
    {
        if (newProject == null)
        {
            return null;
        }
        String name = projectNameAutoFill.onFilePicked(newProject.project.getProjectName(), fileDisplayName);
        if (name != null)
        {
            newProject.project.setProjectName(name);
        }
        return name;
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

