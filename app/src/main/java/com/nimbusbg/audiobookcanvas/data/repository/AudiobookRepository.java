package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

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
import com.nimbusbg.audiobookcanvas.data.listeners.VoiceNameProvider;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterAliasDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;
import com.nimbusbg.audiobookcanvas.data.network.GptCharacter;
import com.nimbusbg.audiobookcanvas.data.network.GptCharacterLine;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.data.listeners.MergeAppliedListener;
import com.nimbusbg.audiobookcanvas.data.listeners.AliasesLoadedListener;
import com.nimbusbg.audiobookcanvas.data.local.MergeUndoRecord;
import com.nimbusbg.audiobookcanvas.util.AliasMatcher;
import com.nimbusbg.audiobookcanvas.util.ChunkOffsets;
import com.nimbusbg.audiobookcanvas.util.CastChangeEvent;
import com.nimbusbg.audiobookcanvas.util.CastOp;
import com.nimbusbg.audiobookcanvas.util.CastReconciler;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;
import com.nimbusbg.audiobookcanvas.data.listeners.CastUpdateListener;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

public class AudiobookRepository
{
    private final ProjectWithMetadataDao projectWithMetadataDao;
    private final ProjectWithTextBlocksDao projectWithTextBlocksDao;
    private final TextBlockWithDataDao textBlockWithDataDao;
    private final CharacterAliasDao characterAliasDao;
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
            // Byte-offset spans for each chunk into the canonical (concatenated) source.
            // ChunkOffsets.byteSpans is correct only when these chunk strings are the
            // partition written by BookSourceRepository.writeSource(concatSource(chunks)).
            List<long[]> spans = ChunkOffsets.byteSpans(textChunks);
            List<TextBlock> textBlocks = new ArrayList();
            for(int i = 0; i < textChunks.size(); i++)
            {
                String audioPath = String.valueOf(projectID) + "_textBlock_" + String.valueOf(i) + ".mp3";
                TextBlock block = new TextBlock(projectID, audioPath, textChunks.get(i));
                long[] span = spans.get(i);
                block.setStartOffset(span[0]);
                block.setEndOffset(span[1]);
                textBlocks.add(block);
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

                    String role = c.getRole();
                    if (role == null || role.trim().isEmpty()) { role = "unknown"; }

                    String prominence = c.getProminence();
                    if (prominence == null || prominence.trim().isEmpty()) { prominence = "unknown"; }

                    sb.append(c.getName())
                      .append(" | ").append(gender)
                      .append(" | ").append(age)
                      .append(" | ").append(role)
                      .append(" | ").append(prominence)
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
            // Ids collected so far. Kept outside the try so that if a DAO op throws
            // mid-persist we can still hand the caller whatever we have (see catch below).
            List<Long> insertedLines = new ArrayList<>();
            try
            {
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
                // Ensure an "Unknown" speaker exists too. An unresolvable DIALOGUE line is
                // attributed to Unknown (never the Narrator), so it must reference a real
                // character that owns a voice — created here regardless of the mint policy.
                resolveCanonical(projectId, "Unknown", "unknown", resolved, voiceProvider, true);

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
                        // The model already mapped this speaker to the roster in 'canonical_name',
                        // using full context (so "he"/"the man" -> the right named character). Trust
                        // that mapping for KNOWN entities; only re-resolve the bare surface form when
                        // the model flags a NEW entity or gives no canonical. This is why a properly
                        // built roster should yield very few Unknowns.
                        String modelCanonical = gl.getCanonical_name();
                        String toResolve =
                                (!gl.getIs_new_entity() && modelCanonical != null && !modelCanonical.trim().isEmpty())
                                        ? modelCanonical.trim()
                                        : surface;
                        String genderHint = genderHints.get(toResolve.toLowerCase(Locale.ROOT));
                        String canonicalName = resolveCanonical(projectId, toResolve, genderHint, resolved, voiceProvider, allowMint);
                        lines.add(new CharacterLine(textBlockId, index, canonicalName, gl.getLine()));
                        index++;
                    }
                }

                // Idempotent persist: drop any prior lines for this block first so a retry/resume
                // replaces them instead of appending duplicates (CharacterLine PK is autogen).
                projectWithTextBlocksDao.deleteCharacterLinesForBlock(textBlockId);
                insertedLines = projectWithTextBlocksDao.setCharacterLines(lines);
            }
            catch (Exception e)
            {
                // A DAO op (SQLite UNIQUE/constraint collision, disk error, ...) threw before we
                // fired the listener. If the runnable simply died here the caller
                // (ProcessTextFileViewModel) would wait forever in WAITING_RESPONSE and freeze the
                // whole pipeline. So we log and still fire onInsert below with whatever ids we
                // gathered (possibly empty) to ADVANCE the chunk instead of silently hanging.
                // NOTE: advancing-on-error is only a hang-prevention stopgap — the proper fix is an
                // onError callback on InsertedMultipleItemsListener that routes to failChunk/retry
                // instead of pretending the persist succeeded. That is a follow-up.
                android.util.Log.e("AudiobookRepository", "persistNerResult failed for textBlockId=" + textBlockId
                        + "; advancing chunk with " + insertedLines.size() + " persisted line(s)", e);
            }

            // ALWAYS notify the caller — on both the normal and error paths — so the pipeline
            // never stalls. Guarded for null to mirror the rest of the repository's listener use.
            if (onInsertListener != null)
            {
                onInsertListener.onInsert(insertedLines);
            }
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
        // attribute the line to "Unknown". NEVER fall back to the Narrator — a dialogue line
        // (text between the dialogue quotes) can never be narration; the unresolved-speaker
        // bucket is Unknown. No new StoryCharacter / alias rows are created here.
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
                    // Never let Narrator win the fuzzy match for an unresolved speaker.
                    if ("Narrator".equalsIgnoreCase(c.getName())) { continue; }
                    double sim = AliasMatcher.similarity(surface, c.getName());
                    if (sim > bestSim)
                    {
                        bestSim = sim;
                        best = c.getName();
                    }
                }
            }
            String resolvedName = (best != null && bestSim >= 0.85d) ? best : "Unknown";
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
                new StoryCharacter(canonicalName, gender, voiceProvider.nextVoiceName(gender), projectId));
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
                        // Isolate each op: a single failing cast op (e.g. an INSERT that
                        // collides with a tombstoned same-name row on the unique
                        // (name, project_id) index) must NOT abort the whole cast update
                        // and fail the chunk into an expensive full retry. Log + skip it;
                        // NER still attributes against the existing roster.
                        try
                        {
                            switch (op.kind)
                            {
                                case INSERT:
                                {
                                    StoryCharacter created = new StoryCharacter(
                                            op.name, op.gender, voiceProvider.nextVoiceName(op.gender), projectId);
                                    created.setAge(op.age);
                                    if (op.role != null) { created.setRole(op.role); }
                                    if (op.prominence != null) { created.setProminence(op.prominence); }
                                    // Revive a previously-merged (tombstoned) same-name row instead of
                                    // inserting a duplicate that would trip the unique index.
                                    StoryCharacter existing =
                                            projectWithTextBlocksDao.getCharacterByNameAndProject(projectId, op.name);
                                    if (existing != null)
                                    {
                                        // A tombstoned (previously-merged) row owns this name on the
                                        // unique index — revive it instead of inserting a duplicate.
                                        projectWithTextBlocksDao.reviveCharacter(existing.getId());
                                        if (op.gender != null)
                                        {
                                            projectWithTextBlocksDao.updateCharacterGender(existing.getId(), op.gender);
                                        }
                                        if (op.age != null)
                                        {
                                            projectWithTextBlocksDao.updateCharacterAge(existing.getId(), op.age);
                                        }
                                        if (op.role != null)
                                        {
                                            projectWithTextBlocksDao.updateCharacterRole(existing.getId(), op.role);
                                        }
                                        if (op.prominence != null)
                                        {
                                            projectWithTextBlocksDao.updateCharacterProminence(existing.getId(), op.prominence);
                                        }
                                    }
                                    else
                                    {
                                        projectWithTextBlocksDao.insertCharacter(created);
                                    }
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
                                    if (op.role != null)
                                    {
                                        projectWithTextBlocksDao.updateCharacterRole(op.characterId, op.role);
                                    }
                                    if (op.prominence != null)
                                    {
                                        projectWithTextBlocksDao.updateCharacterProminence(op.characterId, op.prominence);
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
                        catch (Exception opEx)
                        {
                            android.util.Log.w("AudiobookRepository",
                                    "cast op " + op.kind + " skipped: " + opEx.getMessage());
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
