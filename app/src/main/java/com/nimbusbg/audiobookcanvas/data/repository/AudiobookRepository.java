package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.DeletedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithMetadataDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithTextBlocksDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.TextBlockWithDataDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AppInfo;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.MetadataWithCharacters;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.data.listeners.RosterListener;
import com.nimbusbg.audiobookcanvas.data.listeners.RosterFrozenListener;
import com.nimbusbg.audiobookcanvas.data.listeners.SweepPersistedListener;
import com.nimbusbg.audiobookcanvas.data.listeners.VoiceNameProvider;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterAliasDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;
import com.nimbusbg.audiobookcanvas.data.network.GptCharacter;
import com.nimbusbg.audiobookcanvas.data.network.GptCharacterLine;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.ReconciliationProposalListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MergeAppliedListener;
import com.nimbusbg.audiobookcanvas.data.listeners.AliasesLoadedListener;
import com.nimbusbg.audiobookcanvas.data.local.MergeUndoRecord;
import com.nimbusbg.audiobookcanvas.data.model.ProposedMerge;
import com.nimbusbg.audiobookcanvas.data.network.GptChatResponse;
import com.nimbusbg.audiobookcanvas.data.network.MergeAdjudicationResult;
import com.nimbusbg.audiobookcanvas.data.network.MergeGroup;
import com.nimbusbg.audiobookcanvas.util.AliasMatcher;
import com.nimbusbg.audiobookcanvas.util.CastChangeEvent;
import com.nimbusbg.audiobookcanvas.util.CastOp;
import com.nimbusbg.audiobookcanvas.util.CastReconciler;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;
import com.nimbusbg.audiobookcanvas.data.listeners.CastUpdateListener;
import com.google.gson.Gson;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Response;

public class AudiobookRepository
{
    private final ProjectWithMetadataDao projectWithMetadataDao;
    private final ProjectWithTextBlocksDao projectWithTextBlocksDao;
    private final TextBlockWithDataDao textBlockWithDataDao;
    private final CharacterAliasDao characterAliasDao;
    private final GptApiRepository gptApiRepository;
    private LiveData<List<ProjectWithMetadata>> allProjects;
    private long lastInsertedRowID;
    private int lastInsertedProjID;
    
    public AudiobookRepository(Application application)
    {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        projectWithMetadataDao = database.projectWithMetadataDao();
        projectWithTextBlocksDao = database.projectWithTextBlocksDao();
        textBlockWithDataDao = database.textBlockWithDataDao();
        characterAliasDao = database.characterAliasDao();
        gptApiRepository = new GptApiRepository(application);
    }
    
    public void insertProjectWithMetadata(AudiobookProject project, AppInfo appInfo, AudiobookData audiobookData, final InsertedItemListener onInsertListener)
    {
        
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            lastInsertedRowID = projectWithMetadataDao.insertProject(project);
            lastInsertedProjID = projectWithMetadataDao.getProjectIdByRowId(lastInsertedRowID);
            appInfo.setProject_id(lastInsertedProjID);
            projectWithMetadataDao.insertAppInfo(appInfo);
            audiobookData.setProject_id(lastInsertedProjID);
            projectWithMetadataDao.insertAudiobookData(audiobookData);
            onInsertListener.onInsert(lastInsertedProjID);
        });
    }
    
    public void deleteProjectWithMetadataById(int id, final DeletedItemListener onDeleteListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithMetadataDao.deleteProjectWithMetadataById(id);
            onDeleteListener.onDelete();
        });
    }
    
    public void deleteProjectsWithMetadataByIds(final List<Integer> ids, final DeletedItemListener onDeleteListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithMetadataDao.deleteProjectsWithMetadataByIds(ids);
            onDeleteListener.onDelete();
        });
    }

    public void deleteTextBlocksByProjectId(int id, final DeletedItemListener onDeleteListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithMetadataDao.deleteProjectWithMetadataById(id);
            onDeleteListener.onDelete();
        });
    }
    
    public LiveData<ProjectWithMetadata> getProjectWithMetadataById(int id)
    {
        return projectWithMetadataDao.getProjectWithMetadataById(id);
    }
    
    public LiveData<List<ProjectWithMetadata>> getAllProjectsWithMetadata()
    {
        return projectWithMetadataDao.getAllProjectWithMetadata();
    }
    
    public LiveData<List<TextBlockWithData>> getTextBlocksWithDataByProjectId(int proj_id)
    {
        return textBlockWithDataDao.getTextBlocksWithDataByProjectId(proj_id);
    }
    
    
    
    public void updateProjectWithMetadata(int id, String projectNameStr, String audiobookFileName, String bookNameStr, String authorNameStr, String projectDescriptionStr, Date currentTime)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithMetadataDao.updateProjectNameById(id, projectNameStr, audiobookFileName, Converters.dateToTimestamp(currentTime));
            projectWithMetadataDao.updateProjectMetadataById(id, bookNameStr, authorNameStr, projectDescriptionStr);
        });
    }
    
    public void storeProjectLanguageByProjectId(int id, String languageISOCode)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithMetadataDao.updateProjectLanguageById(id, languageISOCode);
        });
    }
    
    
    public void insertTextBlocks(int projectID, ArrayList<String> textChunks, InsertedItemListener onInsertListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            List<TextBlock> textBlocks = new ArrayList();
            for(int i = 0; i < textChunks.size(); i++)
            {
                String audioPath = String.valueOf(projectID) + "_textBlock_" + String.valueOf(i) + ".mp3";
                textBlocks.add(new TextBlock(projectID, audioPath, textChunks.get(i)));
            }
            projectWithTextBlocksDao.insertTextBlocks(textBlocks);
            onInsertListener.onInsert(0); //we don't care about the IDs here
        });
    }
    
    public LiveData<List<TextBlock>> getTextBlocksByProjectId(int prj_id)
    {
        return projectWithTextBlocksDao.getTextBlocksByProjectId(prj_id);
    }
    
    
    
    public LiveData<ProjectWithTextBlocks> getProjectWithTextBlocksById(int id)
    {
        return projectWithTextBlocksDao.getProjectWithTextBlocksById(id);
    }
    
    public void setTextBlockStateById(int textBlock_id, BlockState state)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithTextBlocksDao.setTextBlockStateById(textBlock_id, state);
        });
    }
    
    public void storeCharacterLinesAndCharacters(List<CharacterLine> characterLines, List<StoryCharacter> characters, InsertedMultipleItemsListener onInsertListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithTextBlocksDao.insertCharacters(characters);
            List<Long> insertedLines = projectWithTextBlocksDao.setCharacterLines(characterLines);
            onInsertListener.onInsert(insertedLines);
        });
    }

    public void buildRosterForProject(int projectId, RosterListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            List<StoryCharacter> characters = projectWithTextBlocksDao.getActiveCharactersForProjectSync(projectId);
            List<CharacterAlias> aliases = characterAliasDao.getAliasesForProject(projectId);

            HashMap<Integer, ArrayList<String>> aliasesByCharacter = new HashMap<>();
            for (CharacterAlias a : aliases)
            {
                aliasesByCharacter
                        .computeIfAbsent(a.getCanonicalCharacterId(), k -> new ArrayList<>())
                        .add(a.getAlias());
            }

            StringBuilder sb = new StringBuilder();
            for (StoryCharacter c : characters)
            {
                sb.append("- ").append(c.getName())
                  .append(" (").append(c.getGender()).append(")");
                ArrayList<String> al = aliasesByCharacter.get(c.getId());
                if (al != null && !al.isEmpty())
                {
                    sb.append(" [aliases: ");
                    for (int i = 0; i < al.size(); i++)
                    {
                        if (i > 0) { sb.append(", "); }
                        sb.append(al.get(i));
                    }
                    sb.append("]");
                }
                sb.append("\n");
            }
            listener.onRoster(sb.toString());
        });
    }

    public void buildCastUpdateRoster(int projectId, RosterListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                List<StoryCharacter> characters = projectWithTextBlocksDao.getActiveCharactersForProjectSync(projectId);

                StringBuilder sb = new StringBuilder();
                for (StoryCharacter c : characters)
                {
                    if (c.getName() == null || c.getName().equalsIgnoreCase("Narrator"))
                    {
                        continue;
                    }

                    String gender = c.getGender();
                    if (gender == null || gender.trim().isEmpty()) { gender = "unknown"; }

                    String age = c.getAge();
                    if (age == null || age.trim().isEmpty()) { age = "unknown"; }

                    sb.append(c.getName())
                      .append(" | ").append(gender)
                      .append(" | ").append(age)
                      .append("\n");
                }
                listener.onRoster(sb.toString());
            }
            catch (Exception e)
            {
                listener.onRoster("");
            }
        });
    }

    // Authoritative, single-threaded NER-result persist + canonicalization.
    public void persistNerResult(int projectId,
                                 int textBlockId,
                                 GptCompletion completion,
                                 VoiceNameProvider voiceProvider,
                                 boolean allowMint,
                                 InsertedMultipleItemsListener onInsertListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            // Per-block cache: lowercased surface form -> resolved canonical name.
            HashMap<String, String> resolved = new HashMap<>();

            // Gender hints from the model's characters[] array (lowercased surface -> gender).
            HashMap<String, String> genderHints = new HashMap<>();
            if (completion.getCharacters() != null)
            {
                for (GptCharacter c : completion.getCharacters())
                {
                    if (c == null || c.getCharacter() == null) { continue; }
                    String g = (c.getGender() == null) ? "unknown" : c.getGender();
                    genderHints.put(c.getCharacter().trim().toLowerCase(Locale.ROOT), g);
                }
            }

            // Always ensure a canonical Narrator exists for the project.
            // Narrator is a system speaker: it must always exist regardless of the
            // per-line mint policy, otherwise narration lines reference a missing character.
            resolveCanonical(projectId, "Narrator", "none", resolved, voiceProvider, true);

            ArrayList<CharacterLine> lines = new ArrayList<>();
            int index = 0;
            if (completion.getCharacterLines() != null)
            {
                for (GptCharacterLine gl : completion.getCharacterLines())
                {
                    String surface = gl.getSurface_form();
                    if (surface == null || surface.trim().isEmpty())
                    {
                        surface = gl.getCharacter(); // legacy fallback
                    }
                    if (surface == null || surface.trim().isEmpty())
                    {
                        surface = "Unknown";
                    }
                    String genderHint = genderHints.get(surface.trim().toLowerCase(Locale.ROOT));
                    String canonicalName = resolveCanonical(projectId, surface, genderHint, resolved, voiceProvider, allowMint);
                    lines.add(new CharacterLine(textBlockId, index, canonicalName, gl.getLine()));
                    index++;
                }
            }

            List<Long> insertedLines = projectWithTextBlocksDao.setCharacterLines(lines);
            onInsertListener.onInsert(insertedLines);
        });
    }

    // Pass-1 cast persistence. Reuses the EXACT/case-insensitive resolveCanonical path
    // (alias-or-name -> else mint + voice). Ensures a Narrator canonical exists. No fuzzy/LLM merge.
    public void runRosterSweep(int projectId,
                               GptCompletion sweepResult,
                               VoiceNameProvider voiceProvider,
                               SweepPersistedListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                HashMap<String, String> resolved = new HashMap<>();

                // Always ensure a canonical Narrator exists for the project.
                resolveCanonical(projectId, "Narrator", "none", resolved, voiceProvider, true);

                if (sweepResult != null && sweepResult.getCharacters() != null)
                {
                    for (GptCharacter c : sweepResult.getCharacters())
                    {
                        if (c == null || c.getCharacter() == null) { continue; }
                        String surface = c.getCharacter().trim();
                        if (surface.isEmpty()) { continue; }
                        if (surface.equalsIgnoreCase("Narrator")) { continue; }
                        String gender = (c.getGender() == null || c.getGender().isEmpty())
                                ? "unknown" : c.getGender();
                        resolveCanonical(projectId, surface, gender, resolved, voiceProvider, true);
                    }
                }
            }
            catch (Exception e)
            {
                android.util.Log.e("AudiobookRepository", "runRosterSweep persist error", e);
            }
            finally
            {
                // ALWAYS signal completion so the Pass-1 sweep barrier can never deadlock.
                if (listener != null) { listener.onSweepPersisted(); }
            }
        });
    }

    /**
     * Wipe this project's entire cast: deletes all StoryCharacter + CharacterAlias rows.
     * Safe in the reconciliation-reject path because Pass 2 has NOT run yet, so there are no
     * CharacterLines pointing at these characters. Leaves roster_frozen as-is (0).
     */
    public void discardCast(int projectId, DeletedItemListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                projectWithTextBlocksDao.discardCastForProject(projectId);
            }
            catch (Exception e)
            {
                android.util.Log.e("AudiobookRepository", "discardCast error", e);
            }
            finally
            {
                if (listener != null) { listener.onDelete(); }
            }
        });
    }

    public void freezeRoster(int projectId, RosterFrozenListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                projectWithMetadataDao.updateRosterFrozenById(projectId, 1, System.currentTimeMillis());
            }
            catch (Exception e)
            {
                android.util.Log.e("AudiobookRepository", "freezeRoster error", e);
            }
            finally
            {
                // ALWAYS signal so Pass 2 is never blocked from starting.
                if (listener != null) { listener.onRosterFrozen(true); }
            }
        });
    }

    public void isRosterFrozen(int projectId, RosterFrozenListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            boolean frozen = false;
            try
            {
                frozen = projectWithMetadataDao.getRosterFrozenSync(projectId) == 1;
            }
            catch (Exception e)
            {
                // Default to "not frozen" -> safe re-sweep, and never hang startProcessing().
                android.util.Log.e("AudiobookRepository", "isRosterFrozen error", e);
            }
            if (listener != null) { listener.onRosterFrozen(frozen); }
        });
    }

    // Exact OR case-insensitive alias/canonical-name resolution ONLY. Never fuzzy.
    private String resolveCanonical(int projectId,
                                    String surfaceForm,
                                    String genderHint,
                                    HashMap<String, String> cache,
                                    VoiceNameProvider voiceProvider,
                                    boolean allowMint)
    {
        String surface = (surfaceForm == null) ? "" : surfaceForm.trim();
        if (surface.isEmpty()) { surface = "Unknown"; }
        String key = surface.toLowerCase(Locale.ROOT);

        String cached = cache.get(key);
        if (cached != null) { return cached; }

        // 1) Existing alias within this project.
        CharacterAlias alias = characterAliasDao.findAliasByName(projectId, surface);
        if (alias != null)
        {
            StoryCharacter canon = projectWithTextBlocksDao.getCharacterById(alias.getCanonicalCharacterId());
            if (canon != null)
            {
                cache.put(key, canon.getName());
                return canon.getName();
            }
        }

        // 2) Existing canonical character name within this project.
        StoryCharacter existing = projectWithTextBlocksDao.getCharacterByNameAndProject(projectId, surface);
        if (existing != null)
        {
            characterAliasDao.insertAlias(new CharacterAlias(projectId, surface, existing.getId()));
            cache.put(key, existing.getName());
            return existing.getName();
        }

        // No exact / alias match. With the roster frozen (allowMint == false) we MUST NOT mint a
        // new character: snap to the closest existing active character (fuzzy >= 0.85), else
        // attribute the line to the Narrator. No new StoryCharacter / alias rows are created here.
        if (!allowMint)
        {
            String best = null;
            double bestSim = 0d;
            List<StoryCharacter> active = projectWithTextBlocksDao.getActiveCharactersForProjectSync(projectId);
            if (active != null)
            {
                for (StoryCharacter c : active)
                {
                    if (c == null || c.getName() == null) { continue; }
                    double sim = AliasMatcher.similarity(surface, c.getName());
                    if (sim > bestSim)
                    {
                        bestSim = sim;
                        best = c.getName();
                    }
                }
            }
            String resolvedName = (best != null && bestSim >= 0.85d) ? best : "Narrator";
            cache.put(key, resolvedName);
            return resolvedName;
        }

        // 3) New canonical character + alias row.
        String canonicalName = capitalizeFirstLetter(surface);
        String gender;
        if (surface.equalsIgnoreCase("Narrator"))
        {
            gender = "none";
        }
        else if (genderHint != null && !genderHint.isEmpty())
        {
            gender = genderHint;
        }
        else
        {
            gender = "unknown";
        }

        projectWithTextBlocksDao.insertCharacter(
                new StoryCharacter(canonicalName, gender, voiceProvider.nextVoiceName(), projectId));
        StoryCharacter created = projectWithTextBlocksDao.getCharacterByNameAndProject(projectId, canonicalName);
        if (created != null)
        {
            characterAliasDao.insertAlias(new CharacterAlias(projectId, surface, created.getId()));
            if (!canonicalName.equalsIgnoreCase(surface))
            {
                characterAliasDao.insertAlias(new CharacterAlias(projectId, canonicalName, created.getId()));
            }
        }
        cache.put(key, canonicalName);
        return canonicalName;
    }

    private String capitalizeFirstLetter(String input)
    {
        if (input == null || input.isEmpty())
        {
            return input;
        }
        return Character.toTitleCase(input.charAt(0)) + input.substring(1);
    }

    public LiveData<List<CharacterLine>> getCharacterLinesByTextBlockId(int id)
    {
        return textBlockWithDataDao.getCharacterLinesByTextBlockId(id);
    }
    
    public LiveData<List<StoryCharacter>> getAllCharactersByProjectId(int prjId)
    {
        return textBlockWithDataDao.getAllCharactersByProjectId(prjId);
    }
    
    public LiveData<MetadataWithCharacters> getMetadataWithAllCharactersByProjectId(int prjId)
    {
        return textBlockWithDataDao.getMetadataWithAllCharactersByProjectId(prjId);
    }
    
    public LiveData<TextBlockWithData> getTextBlockWithDataByTextBlockId(int textblockId)
    {
        return textBlockWithDataDao.getTextBlockWithDataByTextBlockId(textblockId);
    }
    
    public LiveData<AudiobookData> getMetadataByProjectId(int id)
    {
        return projectWithMetadataDao.getMetadataByProjectId(id);
    }
    
    public void updateCharacter(String selectedCharacter, int itemIndex, int textblockId)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            textBlockWithDataDao.updateCharacter(selectedCharacter, itemIndex, textblockId);
        });
    }
    
    public void updateCharacterVoice(String selectedCharacterName, String newVoice, int projectId)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            textBlockWithDataDao.updateCharacterVoice(selectedCharacterName, newVoice, projectId);
        });
    }

    // ===================== Phase 2 U1: reconciliation =====================

    private static final int SAMPLE_LINES_PER_NAME = 2;

    /**
     * Gather active canonical names (excluding Narrator + tombstoned), cluster them with
     * AliasMatcher, adjudicate each non-trivial cluster with the LLM, and deliver PROPOSED merges.
     * The listener is invoked once, off the main thread.
     */
    public void proposeReconciliation(int projectId, ReconciliationProposalListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                List<StoryCharacter> active = projectWithTextBlocksDao.getActiveCharactersForProjectSync(projectId);

                // Validation map: lowercased name -> exact existing name.
                HashMap<String, String> existingByLower = new HashMap<>();
                List<String> names = new ArrayList<>();
                for (StoryCharacter c : active)
                {
                    if (c == null || c.getName() == null) { continue; }
                    String nm = c.getName().trim();
                    if (nm.isEmpty()) { continue; }
                    if (nm.equalsIgnoreCase("Narrator")) { continue; }
                    existingByLower.put(nm.toLowerCase(Locale.ROOT), nm);
                    names.add(nm);
                }

                // CONSOLIDATION: rather than pre-filtering candidates by lexical string similarity
                // (which is blind to nicknames, short-vs-full names and titles, and which never even
                // nominates pairs the LLM would catch from world knowledge), send the ENTIRE cast to the
                // LLM in ONE pass and let it group names that denote the same person. The per-proposal
                // similarity% still gates auto-merge vs. manual review downstream.
                if (names.size() < 2)
                {
                    listener.onProposals(new ArrayList<>());
                    return;
                }

                final List<ProposedMerge> proposals = Collections.synchronizedList(new ArrayList<>());
                final String castData = buildClusterData(projectId, names);
                gptApiRepository.consolidateCast(castData, "reconcile_p" + projectId,
                        new ApiResponseListener()
                        {
                            @Override
                            public void OnResponse(@NonNull Call call, @NonNull Response response)
                            {
                                // Allowed member set = the whole cast, so the LLM may group any names.
                                parseAdjudicationInto(proposals, projectId, existingByLower, names, response);
                                listener.onProposals(new ArrayList<>(proposals));
                            }

                            @Override
                            public void OnError(@NonNull Call call, @NonNull IOException e)
                            {
                                listener.onError(e.getMessage());
                            }
                        });
            }
            catch (Exception e)
            {
                listener.onError(e.getMessage());
            }
        });
    }

    private String buildClusterData(int projectId, List<String> cluster)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("Candidate names (may be ONE person or SEVERAL different people):\n");
        for (String name : cluster)
        {
            sb.append("- ").append(name).append("\n");
            List<String> samples =
                    projectWithTextBlocksDao.getSampleLinesForCharacterInProject(projectId, name, SAMPLE_LINES_PER_NAME);
            if (samples != null)
            {
                for (String line : samples)
                {
                    if (line == null) { continue; }
                    String trimmed = line.trim();
                    if (trimmed.length() > 160) { trimmed = trimmed.substring(0, 160); }
                    sb.append("    sample: ").append(trimmed).append("\n");
                }
            }
        }
        return sb.toString();
    }

    private void parseAdjudicationInto(List<ProposedMerge> proposals,
                                       int projectId,
                                       HashMap<String, String> existingByLower,
                                       List<String> cluster,
                                       Response response)
    {
        try
        {
            String jsonBody = response.body().string();
            Gson gson = new Gson();
            GptChatResponse gptResponse = gson.fromJson(jsonBody, GptChatResponse.class);
            if (gptResponse == null || gptResponse.hasError() || gptResponse.getChoices() == null
                    || gptResponse.getChoices().isEmpty())
            {
                return;
            }
            if ("length".equals(gptResponse.getChoices().get(0).getFinish_reason()))
            {
                return; // truncated structured output is unusable
            }
            String content = gptResponse.getChoices().get(0).getMessage().getContent();
            MergeAdjudicationResult result = gson.fromJson(content, MergeAdjudicationResult.class);
            if (result == null || result.getGroups() == null) { return; }

            // Restrict membership to names that are actually in THIS cluster (case-insensitive).
            Set<String> clusterLower = new LinkedHashSet<>();
            for (String n : cluster) { clusterLower.add(n.toLowerCase(Locale.ROOT)); }

            for (MergeGroup group : result.getGroups())
            {
                if (group == null || group.getMembers() == null) { continue; }

                // Resolve members to exact existing names, deduped, in-cluster only.
                LinkedHashSet<String> resolved = new LinkedHashSet<>();
                for (String m : group.getMembers())
                {
                    if (m == null) { continue; }
                    String lower = m.trim().toLowerCase(Locale.ROOT);
                    if (!clusterLower.contains(lower)) { continue; }
                    String exact = existingByLower.get(lower);
                    if (exact != null) { resolved.add(exact); }
                }
                if (resolved.size() < 2) { continue; } // singleton/empty = no merge

                // Survivor: prefer the group's canonical_name if it maps to a resolved member.
                String survivor = null;
                if (group.getCanonical_name() != null)
                {
                    String canonExact = existingByLower.get(group.getCanonical_name().trim().toLowerCase(Locale.ROOT));
                    if (canonExact != null && resolved.contains(canonExact)) { survivor = canonExact; }
                }
                List<String> members = new ArrayList<>(resolved);
                if (survivor == null) { survivor = members.get(0); }

                List<String> losers = new ArrayList<>();
                for (String m : members)
                {
                    if (!m.equalsIgnoreCase(survivor)) { losers.add(m); }
                }
                if (losers.isEmpty()) { continue; }

                // Weakest internal pairwise similarity among the resolved members (survivor + losers).
                // members already contains the survivor, so this covers {survivor + members}.
                double weakest = 1.0d;
                for (int wi = 0; wi < members.size(); wi++)
                {
                    for (int wj = wi + 1; wj < members.size(); wj++)
                    {
                        weakest = Math.min(weakest, AliasMatcher.similarity(members.get(wi), members.get(wj)));
                    }
                }
                ProposedMerge proposed = new ProposedMerge(projectId, survivor, losers, group.getConfidence(), members);
                proposed.similarityPercent = (int) Math.round(weakest * 100.0d);
                proposals.add(proposed);
            }
        }
        catch (Exception ignored)
        {
            // Parse failure for this cluster => no proposal; other clusters still proceed.
        }
    }

    /**
     * Apply each approved merge atomically on the DB executor. Each ProposedMerge can expand to
     * multiple loser->survivor transactions. Returns the undo records via the listener.
     */
    public void applyMerges(List<ProposedMerge> approvedMerges, MergeAppliedListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                List<MergeUndoRecord> undoRecords = new ArrayList<>();
                if (approvedMerges != null)
                {
                    for (ProposedMerge merge : approvedMerges)
                    {
                        if (merge == null || !merge.approved || merge.survivorName == null
                                || merge.loserNames == null) { continue; }

                        StoryCharacter survivor =
                                projectWithTextBlocksDao.getCharacterByNameAndProject(merge.projectId, merge.survivorName);
                        if (survivor == null) { continue; }

                        for (String loserName : merge.loserNames)
                        {
                            if (loserName == null || loserName.equalsIgnoreCase(survivor.getName())) { continue; }
                            StoryCharacter loser =
                                    projectWithTextBlocksDao.getCharacterByNameAndProject(merge.projectId, loserName);
                            if (loser == null || loser.getId() == survivor.getId()) { continue; }

                            MergeUndoRecord rec = projectWithTextBlocksDao.applyMergeTransaction(
                                    merge.projectId, survivor.getId(), survivor.getName(),
                                    loser.getId(), loser.getName());
                            undoRecords.add(rec);
                        }
                    }
                }
                listener.onMergesApplied(undoRecords);
            }
            catch (Exception e)
            {
                listener.onError(e.getMessage());
            }
        });
    }

    /**
     * Manual, user-driven de-dup. Merge each loser StoryCharacter INTO the survivor on the
     * DB executor by reusing the existing merge transaction. Loser names are resolved by id
     * (the UI only knows ids). Returns the undo records via the listener.
     */
    public void mergeSelectedCharacters(int projectId, int survivorId,
                                        List<Integer> loserIds, MergeAppliedListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                List<MergeUndoRecord> undoRecords = new ArrayList<>();
                StoryCharacter survivor = projectWithTextBlocksDao.getCharacterById(survivorId);
                if (survivor == null)
                {
                    listener.onError("Survivor character not found");
                    return;
                }
                if (loserIds != null)
                {
                    for (Integer loserId : loserIds)
                    {
                        if (loserId == null || loserId == survivorId) { continue; }
                        StoryCharacter loser = projectWithTextBlocksDao.getCharacterById(loserId);
                        if (loser == null || loser.getId() == survivor.getId()) { continue; }

                        MergeUndoRecord rec = projectWithTextBlocksDao.applyMergeTransaction(
                                projectId, survivor.getId(), survivor.getName(),
                                loser.getId(), loser.getName());
                        undoRecords.add(rec);
                    }
                }
                listener.onMergesApplied(undoRecords);
            }
            catch (Exception e)
            {
                listener.onError(e.getMessage());
            }
        });
    }

    /**
     * Apply a consolidated cast update (from the LLM) to a project's active roster on the DB
     * executor. Plans the diff via {@link CastReconciler}, then for each op INSERTs / MERGEs /
     * RENAMEs / SET_ATTRS, collecting a UI feed of {@link CastChangeEvent}s. The listener ALWAYS
     * fires: onCastApplied on success, onError on failure.
     */
    public void applyCastUpdate(int projectId, CastUpdate castUpdate,
                                VoiceNameProvider voiceProvider, CastUpdateListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                List<StoryCharacter> activeRoster =
                        projectWithTextBlocksDao.getActiveCharactersForProjectSync(projectId);
                List<CastOp> ops = CastReconciler.plan(activeRoster, castUpdate);

                List<CastChangeEvent> events = new ArrayList<>();
                if (ops != null)
                {
                    for (CastOp op : ops)
                    {
                        if (op == null) { continue; }
                        switch (op.kind)
                        {
                            case INSERT:
                            {
                                StoryCharacter created = new StoryCharacter(
                                        op.name, op.gender, voiceProvider.nextVoiceName(), projectId);
                                created.setAge(op.age);
                                projectWithTextBlocksDao.insertCharacter(created);
                                events.add(CastChangeEvent.added(op.name));
                                break;
                            }
                            case MERGE:
                            {
                                projectWithTextBlocksDao.applyMergeTransaction(
                                        projectId, op.survivorId, op.survivorName,
                                        op.loserId, op.loserName);
                                events.add(CastChangeEvent.merged(op.loserName, op.survivorName));
                                break;
                            }
                            case RENAME:
                            {
                                projectWithTextBlocksDao.renameCharacterInProject(
                                        projectId, op.characterId, op.fromName, op.toName);
                                events.add(CastChangeEvent.renamed(op.fromName, op.toName));
                                break;
                            }
                            case SET_ATTRS:
                            {
                                if (op.gender != null)
                                {
                                    projectWithTextBlocksDao.updateCharacterGender(op.characterId, op.gender);
                                }
                                if (op.age != null)
                                {
                                    projectWithTextBlocksDao.updateCharacterAge(op.characterId, op.age);
                                }
                                if (op.gender != null)
                                {
                                    StoryCharacter c = projectWithTextBlocksDao.getCharacterById(op.characterId);
                                    String name = (c != null) ? c.getName() : op.name;
                                    events.add(CastChangeEvent.genderSet(name, op.gender));
                                }
                                break;
                            }
                            default:
                                break;
                        }
                    }
                }
                listener.onCastApplied(events);
            }
            catch (Exception e)
            {
                listener.onError(e.getMessage());
            }
        });
    }

    /** Loads all character aliases for a project off the main thread. */
    public void getAliasesForProject(int projectId, AliasesLoadedListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            List<CharacterAlias> aliases = characterAliasDao.getAliasesForProject(projectId);
            listener.onAliasesLoaded(aliases != null ? aliases : new ArrayList<>());
        });
    }

    /** Reverse applied merges (in-screen undo). Undoes in reverse order. */
    public void undoMerges(List<MergeUndoRecord> undoRecords, MergeAppliedListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            try
            {
                if (undoRecords != null)
                {
                    for (int i = undoRecords.size() - 1; i >= 0; i--)
                    {
                        projectWithTextBlocksDao.undoMergeTransaction(undoRecords.get(i));
                    }
                }
                listener.onMergesApplied(new ArrayList<>());
            }
            catch (Exception e)
            {
                listener.onError(e.getMessage());
            }
        });
    }
}
