package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;

import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.listeners.MergeAppliedListener;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class CharactersViewModel extends AndroidViewModel
{
    /** One displayable row: a canonical character plus its merged-in alias surface forms. */
    public static class CharacterRow
    {
        public final StoryCharacter character;
        public final List<String> aliases; // never null; excludes the character's own name

        public CharacterRow(StoryCharacter character, List<String> aliases)
        {
            this.character = character;
            this.aliases = aliases;
        }
    }

    private final AudiobookRepository repository;
    private final int projectId;

    private final LiveData<List<StoryCharacter>> charactersSource;
    private final MediatorLiveData<List<CharacterRow>> rows = new MediatorLiveData<>();

    // Latest snapshots; rebuildRows() runs whenever either changes.
    private List<StoryCharacter> lastCharacters = new ArrayList<>();
    private List<CharacterAlias> lastAliases = new ArrayList<>();

    public CharactersViewModel(@NonNull Application application, int projectId)
    {
        super(application);
        this.repository = new AudiobookRepository(application);
        this.projectId = projectId;
        this.charactersSource = repository.getAllCharactersByProjectId(projectId);

        rows.addSource(charactersSource, characters -> {
            lastCharacters = (characters != null) ? characters : new ArrayList<>();
            // Reload aliases whenever the active roster changes (a merge mutates both tables),
            // then rebuild on the load callback.
            repository.getAliasesForProject(projectId, aliases -> {
                lastAliases = (aliases != null) ? aliases : new ArrayList<>();
                rows.postValue(buildRows());
            });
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
            result.add(new CharacterRow(character, aliasList));
        }
        return result;
    }
}
