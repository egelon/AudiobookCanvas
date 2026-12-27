package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import androidx.lifecycle.LiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.DeletedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedMultipleItemsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.ProjectDeleteSummariesListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterLineDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithMetadataDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithTextBlocksDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.TextBlockWithDataDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AppInfo;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.MetadataWithCharacters;
import com.nimbusbg.audiobookcanvas.data.local.relations.BlockStateSummary;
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
import com.nimbusbg.audiobookcanvas.util.PerformanceTags;
import com.nimbusbg.audiobookcanvas.util.ProjectDeleteSummary;
import com.nimbusbg.audiobookcanvas.util.UriDisplayName;
import com.nimbusbg.audiobookcanvas.util.LineSpanMapper;
import com.nimbusbg.audiobookcanvas.util.CastChangeEvent;
import com.nimbusbg.audiobookcanvas.util.CastOp;
import com.nimbusbg.audiobookcanvas.util.CastReconciler;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;
import com.nimbusbg.audiobookcanvas.data.listeners.CastUpdateListener;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public class AudiobookRepository
{
    private final ProjectWithMetadataDao projectWithMetadataDao;
    private final ProjectWithTextBlocksDao projectWithTextBlocksDao;
    private final TextBlockWithDataDao textBlockWithDataDao;
    private final CharacterAliasDao characterAliasDao;
    private final SceneDao sceneDao;
    private final CharacterLineDao characterLineDao;
    // Kept for per-line clip-cache invalidation: the cached TTS clips live under
    // getExternalFilesDir(null)/<output_audiobook_path>/ (see lineClipFolder below).
    private final Application application;
    private final AudiobookProjectDatabase database;
    private final ProjectAudioCleanup.PublicMusic publicMusic;
    private LiveData<List<ProjectWithMetadata>> allProjects;
    private long lastInsertedRowID;
    private int lastInsertedProjID;

    public AudiobookRepository(Application application)
    {
        this(application, AudiobookProjectDatabase.getInstance(application),
                new MediaStorageRepository(application));
    }

    /** Over a given database and public Music collection (tests: in-memory and a fake). */
    AudiobookRepository(Application application, AudiobookProjectDatabase database,
                        ProjectAudioCleanup.PublicMusic publicMusic)
    {
        this.database = database;
        this.publicMusic = publicMusic;
        projectWithMetadataDao = database.projectWithMetadataDao();
        projectWithTextBlocksDao = database.projectWithTextBlocksDao();
        textBlockWithDataDao = database.textBlockWithDataDao();
        characterAliasDao = database.characterAliasDao();
        sceneDao = database.sceneDao();
        characterLineDao = database.characterLineDao();
        this.application = application;
    }

    // ---- per-line clip cache invalidation -------------------------------------------
    // The per-line TTS clips are a persistent CONTENT-ADDRESSED cache (Phase 4,
    // util/AudioFileNames): stale-making DB writes need no coupled purges — a changed
    // voice/speaker/text/emotion simply yields a different clip key, and the
    // SceneAudioOrchestrator's GC sweep removes the orphans. The Phase-4-era purge
    // machinery (purgeLineClips*, sameLines, the .voice_mode marker) was deleted in
    // Phase 5; clearLineClipCache below is the one surviving (user-driven) wipe.

    /** The folder holding a project's cached per-line clips, or null if the project is gone. */
    private File lineClipFolder(int projectId)
    {
        AudiobookProject project = textBlockWithDataDao.getProjectByIdSync(projectId);
        File appExternalDir = application.getExternalFilesDir(null);
        if (project == null || project.getOutput_audiobook_path() == null || appExternalDir == null)
        {
            return null;
        }
        return new File(appExternalDir, project.getOutput_audiobook_path());
    }

    /**
     * User-driven "clear audio cache" of ONE book: delete the cached per-line clips this
     * project produces and no OTHER project needs
     * ({@link ProjectAudioCleanup#sweepClipsNoOtherProjectNeeds}, the rule a project delete
     * uses). The folder is shared by every book imported under the same audiobook name, so
     * another book's clips stay, under every voice engine, and so does a clip both books speak.
     * What is stale for every book goes too, as in any sweep: clips no project produces, the
     * legacy block-named leftovers and the obsolete voice-mode marker.
     *
     * <p>After this, generating audio for a scene of this book re-synthesizes its lines (all
     * but those another book shares): full latency and, for network voices, full cost. Callers
     * must confirm with the user first. Scene pages are kept. A project that is gone has no
     * known folder: nothing is touched, and {@code onDelete} is still reported.</p>
     */
    public void clearLineClipCache(int projectId, final DeletedItemListener onDeleteListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            int purged = 0;
            try
            {
                File folder = lineClipFolder(projectId);
                if (folder != null)
                {
                    purged = ProjectAudioCleanup.sweepClipsNoOtherProjectNeeds(database, folder, projectId);
                }
            }
            catch (RuntimeException e)
            {
                android.util.Log.w("AudiobookRepository", "clearLineClipCache: project " + projectId
                        + " not cleared: " + e);
            }
            android.util.Log.d("AudiobookRepository", "clearLineClipCache: project " + projectId
                    + " — " + purged + " cached file(s) deleted");
            if (onDeleteListener != null)
            {
                onDeleteListener.onDelete();
            }
        });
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
    
    // ---- deleting a project ---------------------------------------------------------------------
    // Every way a project is deleted goes through deleteProjectsAndTheirAudio: the rows (the rest
    // by CASCADE) and then the audio the rows do not own.

    public void deleteProjectWithMetadataById(int id, final DeletedItemListener onDeleteListener)
    {
        deleteProjectsAndTheirAudio(Collections.singletonList(id), onDeleteListener);
    }
    
    public void deleteProjectsWithMetadataByIds(final List<Integer> ids, final DeletedItemListener onDeleteListener)
    {
        deleteProjectsAndTheirAudio(new ArrayList<>(ids), onDeleteListener);
    }

    /** Despite its name it deletes the whole project, like {@link #deleteProjectWithMetadataById}. */
    public void deleteTextBlocksByProjectId(int id, final DeletedItemListener onDeleteListener)
    {
        deleteProjectsAndTheirAudio(Collections.singletonList(id), onDeleteListener);
    }

    /**
     * Delete the projects and the audio they leave behind ("permanently removes its audio";
     * {@link ProjectAudioCleanup#removeAudioOfDeletedProjects}):
     * <ul>
     *   <li>each project's baked pages, in its app folder and the copies in the public
     *       {@code Music/AudiobookCanvas/<folder>/} ({@link ProjectAudioCleanup#removePages});</li>
     *   <li>the line clips no REMAINING project needs ({@link ProjectAudioCleanup#sweepClips}:
     *       the clip folder is shared and a clip may be another project's too);</li>
     *   <li>its generated sounds ({@code filesDir/ambience_gen/<id>/}: the rows go by CASCADE,
     *       the files only here).</li>
     * </ul>
     * <b>The copy of the imported book ({@code filesDir/book_<id>.txt}) is deliberately LEFT on
     * the device</b> (owner decision): do not add it here.
     *
     * <p>The files are removed AFTER the rows, on the same executor task. A file that cannot be
     * removed is logged and never stops the delete: {@code onDelete} is always reported once the
     * rows are gone (the screen navigates on it).</p>
     */
    private void deleteProjectsAndTheirAudio(final List<Integer> ids, final DeletedItemListener onDeleteListener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            // The folder name is a column of the row: read it before the row goes.
            Map<Integer, String> folderNames = new HashMap<>();
            for (Integer id : ids)
            {
                AudiobookProject project = textBlockWithDataDao.getProjectByIdSync(id);
                if (project != null && project.getOutput_audiobook_path() != null)
                {
                    folderNames.put(id, project.getOutput_audiobook_path());
                }
            }
            projectWithMetadataDao.deleteProjectsWithMetadataByIds(ids);
            ProjectAudioCleanup.removeAudioOfDeletedProjects(
                    application, database, publicMusic, ids, folderNames);
            onDeleteListener.onDelete();
        });
    }
    
    /**
     * What the delete dialog says about the projects it is about to delete, so the user can tell
     * them apart: each project's book title and project name, its book file's name and its scene
     * count, in the order of {@code ids}. Read on the database executor (the file name is a provider query), reported on
     * that thread.
     *
     * <p>A project whose row is gone is left out. The read never fails the dialog: what could not
     * be read is left out and the listener is always called, with an empty list at worst.</p>
     */
    public void loadProjectDeleteSummaries(final List<Integer> ids, final ProjectDeleteSummariesListener listener)
    {
        final List<Integer> wanted = new ArrayList<>(ids);
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            List<ProjectDeleteSummary> summaries = new ArrayList<>();
            for (Integer id : wanted)
            {
                try
                {
                    ProjectWithMetadata row = projectWithMetadataDao.getProjectWithMetadataByIdSync(id);
                    if (row != null && row.project != null)
                    {
                        summaries.add(new ProjectDeleteSummary(id,
                                row.audiobookData != null ? row.audiobookData.getBookTitle() : "",
                                row.project.getProjectName(),
                                sourceFileName(row.project.getInputFilePath()),
                                sceneDao.countScenesByProjectIdSync(id)));
                    }
                }
                catch (RuntimeException e)
                {
                    android.util.Log.w("AudiobookRepository", "loadProjectDeleteSummaries: project "
                            + id + " not read: " + e);
                }
            }
            listener.onSummariesLoaded(summaries);
        });
    }

    /**
     * The book file's name as the project screen shows it ({@link UriDisplayName#forDisplay}: the
     * provider's display name, else the last part of the address), or "" when there is no name:
     * a raw address is never a name.
     */
    private String sourceFileName(String inputFileUri)
    {
        if (inputFileUri == null || inputFileUri.trim().isEmpty())
        {
            return "";
        }
        String name = UriDisplayName.forDisplay(application.getContentResolver(), inputFileUri);
        return name == null || name.equals(inputFileUri) ? "" : name.trim();
    }

    public LiveData<ProjectWithMetadata> getProjectWithMetadataById(int id)
    {
        return projectWithMetadataDao.getProjectWithMetadataById(id);
    }
    
    public LiveData<List<ProjectWithMetadata>> getAllProjectsWithMetadata()
    {
        return projectWithMetadataDao.getAllProjectWithMetadata();
    }

    /** Per-project chunk-state counts + byte lengths for the shelf (see {@code util/ShelfStatus}). */
    public LiveData<List<BlockStateSummary>> getBlockStateSummaries()
    {
        return projectWithTextBlocksDao.getBlockStateSummaries();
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

    /** Persist the folded book-level narration POV (first_person/third_person/mixed) on
     *  AudiobookData — its durable home; callers write it only when the folded value changes. */
    public void storeNarrationPovByProjectId(int projectId, String pov)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            projectWithMetadataDao.updateNarrationPovByProjectId(projectId, pov);
        });
    }
    
    
    /**
     * @param paragraphStarts one entry per chunk ({@code util/ParagraphBreaks.encode}); null, or a null
     *                        entry, when the book's file does not show its paragraphs
     */
    public void insertTextBlocks(int projectID, ArrayList<String> textChunks, List<String> paragraphStarts,
                                 InsertedItemListener onInsertListener)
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
                block.setParagraphStarts(paragraphStarts == null ? null : paragraphStarts.get(i));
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

    // Stores the USER's review decision on a scene (e.g. REVIEWED); pipeline readiness
    // is derived from block states via util/SceneReadiness, never written to the DB.
    public void setSceneStateById(int sceneId, String state)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            sceneDao.setSceneStateById(sceneId, state);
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

    /** The roster for the cloud chain: active people with their aliases (Narrator / Unknown excluded). */
    public interface ChainRosterListener
    {
        void onRoster(List<com.nimbusbg.audiobookcanvas.data.extraction.ExtractionChain.Person> roster);
    }

    public void buildChainRoster(int projectId, ChainRosterListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            List<com.nimbusbg.audiobookcanvas.data.extraction.ExtractionChain.Person> out = new ArrayList<>();
            try
            {
                List<StoryCharacter> characters = projectWithTextBlocksDao.getActiveCharactersForProjectSync(projectId);
                HashMap<Integer, ArrayList<String>> aliasesByCharacter = new HashMap<>();
                for (CharacterAlias a : characterAliasDao.getAliasesForProject(projectId))
                {
                    ArrayList<String> al = aliasesByCharacter.computeIfAbsent(a.getCanonicalCharacterId(), k -> new ArrayList<>());
                    if (a.getAlias() != null && !al.contains(a.getAlias())) { al.add(a.getAlias()); }
                }
                for (StoryCharacter c : characters)
                {
                    String name = c.getName();
                    if (name == null || name.equalsIgnoreCase("Narrator") || name.equalsIgnoreCase("Unknown")) { continue; }
                    out.add(new com.nimbusbg.audiobookcanvas.data.extraction.ExtractionChain.Person(
                            name, aliasesByCharacter.get(c.getId()), c.getGender(), c.getAge()));
                }
            }
            catch (Exception e)
            {
                android.util.Log.e("AudiobookRepository", "buildChainRoster failed", e);
            }
            listener.onRoster(out);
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
    // blockStartOffset/blockText anchor every persisted line to the BookSource: the exact
    // source text the model saw plus its absolute UTF-8 byte offset let LineSpanMapper map
    // each echoed line back to the byte span it occupies in the book (Phase 2 of the
    // scene-anchored domain model — container membership becomes an overlap query).
    public void persistNerResult(int projectId,
                                 int textBlockId,
                                 long blockStartOffset,
                                 String blockText,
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

                // Span-anchor the lines: map every NER-echoed line (in order) back to its
                // absolute UTF-8 byte span within the block's source text. mapSpans is pure
                // and guarantees spans.length == needles.size(), so spans[index] below is
                // always in range.
                ArrayList<String> needles = new ArrayList<>();
                if (completion.getCharacterLines() != null)
                {
                    for (GptCharacterLine gl : completion.getCharacterLines())
                    {
                        needles.add(gl.getLine());
                    }
                }
                long[][] spans = LineSpanMapper.mapSpans(blockStartOffset, blockText, needles);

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
                        // Book-anchored line: the span IS the identity (Phase 5 dropped the
                        // block FK); clip staleness is handled by the content-addressed key.
                        CharacterLine cl = new CharacterLine(projectId, canonicalName, gl.getLine());
                        cl.setStartOffset(spans[index][0]);
                        cl.setEndOffset(spans[index][1]);
                        // Per-line TTS performance direction: dialogue only — the Narrator is
                        // never directed. Blank means "no direction" and is stored as null.
                        String emotion = gl.getEmotion();
                        if (emotion != null && !emotion.trim().isEmpty() && !"Narrator".equals(canonicalName))
                        {
                            cl.setEmotion(emotion.trim());
                        }
                        if (!"Narrator".equals(canonicalName))
                        {
                            cl.setMood(PerformanceTags.normalizeMood(gl.getMood()));
                            cl.setPerformance(PerformanceTags.sanitize(gl.getPerformance(), gl.getLine()));
                        }
                        lines.add(cl);
                        index++;
                    }
                }

                // Idempotent persist: drop any prior lines overlapping this block's byte
                // range first so a retry/resume replaces them instead of appending
                // duplicates (CharacterLine PK is autogen). No clip purge — the
                // content-addressed cache keeps identical re-runs warm automatically.
                long blockEndOffset = blockStartOffset + (blockText == null ? 0
                        : blockText.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                characterLineDao.deleteLinesInRange(projectId, blockStartOffset, blockEndOffset);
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
    
    /**
     * Reassign one line's speaker by the LINE's own row id (Phase 5 — the scene review
     * screen addresses lines directly; no block identity, no clip purge: the old clip's
     * content key stops being live and the orchestrator's GC removes it).
     */
    public void updateCharacterForLineId(int lineId, String selectedCharacter)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() ->
                characterLineDao.updateCharacterNameForLine(lineId, selectedCharacter));
    }

    public void updateCharacterVoice(String selectedCharacterName, String newVoice, int projectId)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() ->
                // No clip purge: the voice is part of the content-addressed clip key.
                textBlockWithDataDao.updateCharacterVoice(selectedCharacterName, newVoice, projectId));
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

                        // The loser's lines are re-pointed to the survivor (and its voice):
                        // their cached clips still carry the loser's voice — invalidate them.
                        // No clip purge: the loser's lines re-key to the survivor's voice.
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
                                    // Same invalidation as mergeSelectedCharacters: the loser's
                                    // lines move to the survivor's voice.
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
                        MergeUndoRecord rec = undoRecords.get(i);
                        projectWithTextBlocksDao.undoMergeTransaction(rec);
                        // No clip purge: the reverted lines re-key to the loser's voice.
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
