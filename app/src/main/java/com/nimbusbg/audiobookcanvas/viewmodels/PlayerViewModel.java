package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.Observer;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.util.PlaybackPositionStore;
import com.nimbusbg.audiobookcanvas.util.PlaybackQueue;
import com.nimbusbg.audiobookcanvas.util.TranslationPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Backs {@code PlayerFragment}: loads the project (book title/author + audiobook folder
 * name) and its SCENES from Room, then resolves them — on a background executor, the
 * file probes are disk I/O — into the ordered playable queue
 * ({@link PlaybackQueue#buildPlayableScenes}: scene pages by {@code start_offset},
 * Phase 4 of the scene-anchored plan). The fragment turns the queue into
 * {@code MediaItem}s for {@code PlaybackService}; no Media3 types leak into this layer.
 */
public class PlayerViewModel extends AndroidViewModel
{
    private final AudiobookRepository repository;
    private final MediaStorageRepository mediaStorageRepository;
    private final int projectId;

    private final LiveData<ProjectWithMetadata> projectMetadata;
    private final LiveData<List<Scene>> scenes;
    private final MediatorLiveData<List<PlaybackQueue.PlayableBlock>> playableQueue = new MediatorLiveData<>();

    // Listening-language selection ("" = original book language, else a target lang
    // like bg_BG). Resolved lazily on the first queue build: the per-project choice
    // saved by the player dropdown wins; otherwise the translation setting decides.
    // Every candidate language with at least one baked page is offered in the dropdown
    // (plus the current selection, so it stays visible even while its pages bake).
    private static final String LANG_ORIGINAL = "";
    private static final String[] CANDIDATE_LANGS = {LANG_ORIGINAL, "bg_BG", "fr_FR"};
    private volatile String selectedLang;
    private volatile boolean langResolved;
    private final MutableLiveData<List<String>> availableLanguages = new MutableLiveData<>();

    private final ExecutorService queueExecutor = Executors.newSingleThreadExecutor();

    public PlayerViewModel(@NonNull Application application, int projectId)
    {
        super(application);
        this.projectId = projectId;
        this.repository = new AudiobookRepository(application);
        this.mediaStorageRepository = new MediaStorageRepository(application);

        projectMetadata = repository.getProjectWithMetadataById(projectId);
        scenes = AudiobookProjectDatabase.getInstance(application).sceneDao()
                .getScenesByProjectId(projectId);

        // Rebuild the queue whenever either source lands/changes (e.g. a scene finishes
        // baking while this screen is open).
        playableQueue.addSource(projectMetadata, new Observer<ProjectWithMetadata>()
        {
            @Override
            public void onChanged(ProjectWithMetadata metadata)
            {
                rebuildQueue();
            }
        });
        playableQueue.addSource(scenes, new Observer<List<Scene>>()
        {
            @Override
            public void onChanged(List<Scene> sceneList)
            {
                rebuildQueue();
            }
        });
    }

    private void rebuildQueue()
    {
        final ProjectWithMetadata metadata = projectMetadata.getValue();
        final List<Scene> sceneList = scenes.getValue();
        if (metadata == null || sceneList == null)
        {
            return;
        }
        final File folder = mediaStorageRepository.makeFolderInAppStorage(
                metadata.project.getOutput_audiobook_path());
        queueExecutor.execute(new Runnable()
        {
            @Override
            public void run()
            {
                resolveSelectedLanguage();

                // Probe every candidate language's pages once: the selected language's
                // queue feeds playback, and each language with >=1 baked page is offered
                // in the dropdown. The selection is always offered too, so it stays
                // visible while its pages are still baking (its queue may be empty —
                // never a cross-language fallback mid-book).
                List<String> available = new ArrayList<>();
                List<PlaybackQueue.PlayableBlock> selectedQueue = new ArrayList<>();
                for (String candidate : CANDIDATE_LANGS)
                {
                    List<PlaybackQueue.PlayableBlock> candidateQueue =
                            PlaybackQueue.buildPlayableScenes(projectId, sceneList, folder,
                                    LANG_ORIGINAL.equals(candidate) ? null : candidate);
                    if (!candidateQueue.isEmpty())
                    {
                        available.add(candidate);
                    }
                    if (candidate.equals(selectedLang))
                    {
                        selectedQueue = candidateQueue;
                    }
                }
                if (!available.contains(selectedLang))
                {
                    available.add(LANG_ORIGINAL.equals(selectedLang) ? 0 : available.size(),
                            selectedLang);
                }
                availableLanguages.postValue(available);
                playableQueue.postValue(selectedQueue);
            }
        });
    }

    /** First build: the saved per-project dropdown choice wins, else the translation setting. */
    private void resolveSelectedLanguage()
    {
        if (langResolved)
        {
            return;
        }
        String saved = PlaybackPositionStore.getSavedLanguage(getApplication(), projectId);
        if (saved != null)
        {
            selectedLang = saved;
        }
        else
        {
            selectedLang = TranslationPreferences.isTranslateEnabled(getApplication())
                    ? TranslationPreferences.getTargetLanguage(getApplication())
                    : LANG_ORIGINAL;
        }
        langResolved = true;
    }

    /** Languages to offer in the player dropdown ("" = original; codes like bg_BG). */
    public LiveData<List<String>> getAvailableLanguages()
    {
        return availableLanguages;
    }

    /** The current listening language ("" = original), or null before the first build. */
    public String getSelectedLanguage()
    {
        return langResolved ? selectedLang : null;
    }

    /**
     * Switch the listening language (player dropdown): persisted per project, then the
     * queue rebuilds with that language's pages. The fragment force-resubmits the fresh
     * items to the session (same scene, position 0 — durations differ across languages).
     */
    public void setPlaybackLanguage(String lang)
    {
        String normalized = lang == null ? LANG_ORIGINAL : lang;
        if (langResolved && normalized.equals(selectedLang))
        {
            return;
        }
        selectedLang = normalized;
        langResolved = true;
        PlaybackPositionStore.saveLanguage(getApplication(), projectId, normalized);
        rebuildQueue();
    }

    public int getProjectId()
    {
        return projectId;
    }

    public LiveData<ProjectWithMetadata> getProjectMetadata()
    {
        return projectMetadata;
    }

    public LiveData<List<PlaybackQueue.PlayableBlock>> getPlayableQueue()
    {
        return playableQueue;
    }

    @Override
    protected void onCleared()
    {
        queueExecutor.shutdown();
        super.onCleared();
    }
}
