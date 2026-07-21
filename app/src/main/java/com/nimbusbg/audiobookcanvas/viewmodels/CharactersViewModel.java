package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.MergeAppliedListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterLineDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class CharactersViewModel extends AndroidViewModel
{
    /**
     * One displayable row: a canonical character plus everything the LLM passes
     * extracted about them — merged-in alias surface forms, the two-axis cast model
     * (role + prominence, alongside gender/age on the entity), how many scenes they
     * participate in, how many lines they speak, and in how many first-person scenes
     * they are the POV narrator (their voice then carries the narration).
     */
    public static class CharacterRow
    {
        public final StoryCharacter character;
        public final List<String> aliases; // never null; excludes the character's own name
        public final int sceneCount;
        public final int lineCount;
        public final int povSceneCount;

        public CharacterRow(StoryCharacter character, List<String> aliases,
                            int sceneCount, int lineCount, int povSceneCount)
        {
            this.character = character;
            this.aliases = aliases;
            this.sceneCount = sceneCount;
            this.lineCount = lineCount;
            this.povSceneCount = povSceneCount;
        }
    }

    private final AudiobookRepository repository;
    private final int projectId;

    private final LiveData<List<StoryCharacter>> charactersSource;
    private final LiveData<List<Scene>> scenesSource;
    private final LiveData<List<SceneDao.CharacterSceneCount>> sceneCountsSource;
    private final LiveData<List<CharacterLineDao.CharacterLineCount>> lineCountsSource;
    private final MediatorLiveData<List<CharacterRow>> rows = new MediatorLiveData<>();

    // Latest snapshots; rebuildRows() runs whenever any source changes.
    private List<StoryCharacter> lastCharacters = new ArrayList<>();
    private List<CharacterAlias> lastAliases = new ArrayList<>();
    private List<Scene> lastScenes = new ArrayList<>();
    private final Map<Integer, Integer> sceneCountById = new HashMap<>();
    private final Map<String, Integer> lineCountByName = new HashMap<>();

    public CharactersViewModel(@NonNull Application application, int projectId)
    {
        super(application);
        this.repository = new AudiobookRepository(application);
        this.projectId = projectId;
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        this.charactersSource = repository.getAllCharactersByProjectId(projectId);
        this.scenesSource = database.sceneDao().getScenesByProjectId(projectId);
        this.sceneCountsSource = database.sceneDao().countScenesPerCharacter(projectId);
        this.lineCountsSource = database.characterLineDao().countLinesPerCharacter(projectId);

        rows.addSource(charactersSource, characters -> {
            lastCharacters = (characters != null) ? characters : new ArrayList<>();
            // Reload aliases whenever the active roster changes (a merge mutates both tables),
            // then rebuild on the load callback.
            repository.getAliasesForProject(projectId, aliases -> {
                lastAliases = (aliases != null) ? aliases : new ArrayList<>();
                rows.postValue(buildRows());
            });
        });
        rows.addSource(scenesSource, scenes -> {
            lastScenes = (scenes != null) ? scenes : new ArrayList<>();
            rows.postValue(buildRows());
        });
        rows.addSource(sceneCountsSource, counts -> {
            sceneCountById.clear();
            if (counts != null)
            {
                for (SceneDao.CharacterSceneCount count : counts)
                {
                    sceneCountById.put(count.characterId, count.count);
                }
            }
            rows.postValue(buildRows());
        });
        rows.addSource(lineCountsSource, counts -> {
            lineCountByName.clear();
            if (counts != null)
            {
                for (CharacterLineDao.CharacterLineCount count : counts)
                {
                    if (count.characterName != null)
                    {
                        lineCountByName.put(count.characterName, count.count);
                    }
                }
            }
            rows.postValue(buildRows());
        });
    }

    public LiveData<List<CharacterRow>> getRows()
    {
        return rows;
    }

    public void mergeSelectedCharacters(int survivorId, List<Integer> loserIds,
                                        MergeAppliedListener listener)
    {
        repository.mergeSelectedCharacters(projectId, survivorId, loserIds, listener);
    }

    private List<CharacterRow> buildRows()
    {
        // POV scenes per canonical name (first-person scenes name their narrator).
        Map<String, Integer> povByName = new HashMap<>();
        for (Scene scene : lastScenes)
        {
            String pov = scene != null ? scene.getPovCharacterName() : null;
            if (pov != null && !pov.trim().isEmpty())
            {
                String key = pov.trim();
                Integer previous = povByName.get(key);
                povByName.put(key, previous == null ? 1 : previous + 1);
            }
        }

        List<CharacterRow> result = new ArrayList<>();
        for (StoryCharacter character : lastCharacters)
        {
            Set<String> surfaceForms = new LinkedHashSet<>();
            for (CharacterAlias alias : lastAliases)
            {
                if (alias.getCanonicalCharacterId() == character.getId()
                        && alias.getAlias() != null
                        && !alias.getAlias().equalsIgnoreCase(character.getName()))
                {
                    surfaceForms.add(alias.getAlias());
                }
            }
            List<String> aliasList = new ArrayList<>(surfaceForms);
            Collections.sort(aliasList, String.CASE_INSENSITIVE_ORDER);

            Integer sceneCount = sceneCountById.get(character.getId());
            Integer lineCount = lineCountByName.get(character.getName());
            Integer povCount = povByName.get(character.getName());
            result.add(new CharacterRow(character, aliasList,
                    sceneCount == null ? 0 : sceneCount,
                    lineCount == null ? 0 : lineCount,
                    povCount == null ? 0 : povCount));
        }
        return result;
    }
}
