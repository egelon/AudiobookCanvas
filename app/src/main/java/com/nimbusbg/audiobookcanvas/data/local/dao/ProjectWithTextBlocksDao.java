package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;
import com.nimbusbg.audiobookcanvas.data.local.MergeUndoRecord;
import com.nimbusbg.audiobookcanvas.data.local.relations.BlockStateSummary;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;

import java.util.ArrayList;
import java.util.List;
@Dao
public interface ProjectWithTextBlocksDao
{
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public List<Long> insertTextBlocks(List<TextBlock> textBlocks);
    
    @Transaction
    @Query("Select * FROM textBlock WHERE project_id = :prj_id")
    LiveData<List<TextBlock>> getTextBlocksByProjectId(int prj_id);

    /**
     * The shelf's pipeline snapshot: per project, per chunk state, how many chunks and
     * how many source bytes. Grouped here so the project list never loads chunk text.
     */
    @Query("SELECT project_id AS projectId, state, COUNT(*) AS blockCount, "
            + "SUM(end_offset - start_offset) AS byteLength "
            + "FROM textBlock GROUP BY project_id, state")
    LiveData<List<BlockStateSummary>> getBlockStateSummaries();

    /** Synchronous, ascending-id read for off-main-thread work (e.g. legacy back-fill). */
    @Query("SELECT * FROM textBlock WHERE project_id = :prj_id ORDER BY id ASC")
    List<TextBlock> getTextBlocksByProjectIdSync(int prj_id);

    /** Set a single block's UTF-8 byte offsets into the immutable source file. */
    @Query("UPDATE textBlock SET start_offset = :startOffset, end_offset = :endOffset WHERE id = :id")
    void setTextBlockOffsets(int id, long startOffset, long endOffset);
    
    @Transaction
    @Query("Select * FROM audiobookProject WHERE id = :id")
    LiveData<ProjectWithTextBlocks> getProjectWithTextBlocksById(int id);
    
    @Transaction
    @Query("DELETE FROM textBlock WHERE project_id = :project_id")
    void deleteAllTextBlocksForProject(int project_id);
    
    @Query("UPDATE textBlock SET state = :state WHERE id =:textblock_id")
    void setTextBlockStateById(int textblock_id, BlockState state);
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public List<Long> setCharacterLines(List<CharacterLine> characterLines);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public void insertCharacter(StoryCharacter character);
    
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public List<Long> insertCharacters(List<StoryCharacter> characters);
    
    @Query("Select * FROM storyCharacter WHERE name = :name")
    StoryCharacter getCharacterByName(String name);

    @Query("SELECT * FROM storyCharacter WHERE id = :id")
    StoryCharacter getCharacterById(int id);

    @Query("SELECT * FROM storyCharacter WHERE project_id = :projectId AND name = :name COLLATE NOCASE LIMIT 1")
    StoryCharacter getCharacterByNameAndProject(int projectId, String name);

    @Query("SELECT * FROM storyCharacter WHERE project_id = :projectId ORDER BY id ASC")
    List<StoryCharacter> getCharactersForProjectSync(int projectId);

    // ---- Phase 2 U1: reconciliation / soft-merge ----

    /** Active (non-tombstoned) canonical characters. Use this where listings feed
     *  reconciliation and voice assignment; Phase-1 getCharactersForProjectSync stays as-is. */
    @Query("SELECT * FROM storyCharacter WHERE project_id = :projectId AND merged_into_id IS NULL ORDER BY id ASC")
    List<StoryCharacter> getActiveCharactersForProjectSync(int projectId);

    /** Un-tombstone a character (clears merged_into_id) so a re-introduced name reuses its row
     *  instead of tripping the unique (name, project_id) index with a duplicate insert. */
    @Query("UPDATE storyCharacter SET merged_into_id = NULL WHERE id = :id")
    void reviveCharacter(int id);

    // ---- low-level queries composed by the transactions below ----

    @Query("SELECT id FROM characterLine " +
           "WHERE character_name = :name COLLATE NOCASE AND project_id = :projectId")
    List<Integer> selectLineIdsForNameInProject(int projectId, String name);

    @Query("SELECT id FROM characterAlias WHERE project_id = :projectId AND canonical_character_id = :characterId")
    List<Integer> selectAliasIdsForCharacter(int projectId, int characterId);

    @Query("UPDATE characterLine SET character_name = :survivorName " +
           "WHERE character_name = :loserName COLLATE NOCASE AND project_id = :projectId")
    void repointCharacterLinesForProject(int projectId, String loserName, String survivorName);

    @Query("UPDATE OR IGNORE characterAlias SET canonical_character_id = :survivorId " +
           "WHERE project_id = :projectId AND canonical_character_id = :loserId")
    void repointAliasesForCharacter(int projectId, int loserId, int survivorId);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertAliasReturningId(CharacterAlias alias);

    @Query("UPDATE storyCharacter SET merged_into_id = :survivorId WHERE id = :loserId")
    void tombstoneCharacter(int loserId, int survivorId);

    // ---- in-place character edits (rename / attribute updates) ----

    @Query("UPDATE storyCharacter SET name = :newName WHERE id = :characterId")
    void updateCharacterName(int characterId, String newName);

    @Query("UPDATE storyCharacter SET gender = :g WHERE id = :id")
    void updateCharacterGender(int id, String g);

    @Query("UPDATE storyCharacter SET age = :a WHERE id = :id")
    void updateCharacterAge(int id, String a);

    @Query("UPDATE storyCharacter SET role = :r WHERE id = :id")
    void updateCharacterRole(int id, String r);

    @Query("UPDATE storyCharacter SET prominence = :p WHERE id = :id")
    void updateCharacterProminence(int id, String p);

    /**
     * Atomically RENAME a surviving character in place, project-scoped:
     *  1) UPDATE the character row's name fromName -> toName,
     *  2) re-point this project's CharacterLine.character_name fromName -> toName
     *     (reuses the same repoint query applyMergeTransaction uses),
     *  3) retain the old name as an alias of the same character
     *     (reuses the same OnConflict-IGNORE alias insert applyMergeTransaction uses).
     */
    @Transaction
    default void renameCharacterInProject(int projectId, int characterId, String fromName, String toName)
    {
        updateCharacterName(characterId, toName);
        repointCharacterLinesForProject(projectId, fromName, toName);
        insertAliasReturningId(new CharacterAlias(projectId, fromName, characterId));
    }

    // ---- undo primitives ----

    @Query("UPDATE storyCharacter SET merged_into_id = NULL WHERE id = :loserId")
    void untombstoneCharacter(int loserId);

    @Query("DELETE FROM characterAlias WHERE id = :aliasId")
    void deleteAliasById(int aliasId);

    @Query("UPDATE OR IGNORE characterAlias SET canonical_character_id = :loserId WHERE id IN (:aliasIds)")
    void repointAliasesByIds(List<Integer> aliasIds, int loserId);

    @Query("UPDATE characterLine SET character_name = :loserName WHERE id IN (:lineIds)")
    void repointCharacterLinesByIds(List<Integer> lineIds, String loserName);

    /**
     * Atomically apply ONE approved merge (loser -> survivor), project-scoped:
     *  1) capture loser's line ids + alias ids (for undo),
     *  2) re-point this project's CharacterLine.character_name loser -> survivor,
     *  3) re-home loser's alias rows onto survivor,
     *  4) add the loser's name as an alias of the survivor,
     *  5) TOMBSTONE the loser (merged_into_id = survivorId) — never hard-delete.
     * Returns a reversible MergeUndoRecord.
     */
    @Transaction
    default MergeUndoRecord applyMergeTransaction(int projectId, int survivorId, String survivorName,
                                                  int loserId, String loserName)
    {
        MergeUndoRecord rec = new MergeUndoRecord();
        rec.projectId = projectId;
        rec.survivorId = survivorId;
        rec.survivorName = survivorName;
        rec.loserId = loserId;
        rec.loserName = loserName;

        rec.affectedLineIds = selectLineIdsForNameInProject(projectId, loserName);
        rec.movedAliasIds = selectAliasIdsForCharacter(projectId, loserId);

        repointCharacterLinesForProject(projectId, loserName, survivorName);
        repointAliasesForCharacter(projectId, loserId, survivorId);
        rec.addedAliasRowId = insertAliasReturningId(new CharacterAlias(projectId, loserName, survivorId));
        tombstoneCharacter(loserId, survivorId);

        if (rec.affectedLineIds == null) { rec.affectedLineIds = new ArrayList<>(); }
        if (rec.movedAliasIds == null) { rec.movedAliasIds = new ArrayList<>(); }
        return rec;
    }

    /** Reverse a single applied merge within the screen session. */
    @Transaction
    default void undoMergeTransaction(MergeUndoRecord rec)
    {
        if (rec == null) { return; }
        untombstoneCharacter(rec.loserId);
        if (rec.addedAliasRowId > 0) { deleteAliasById((int) rec.addedAliasRowId); }
        if (rec.movedAliasIds != null && !rec.movedAliasIds.isEmpty())
        {
            repointAliasesByIds(rec.movedAliasIds, rec.loserId);
        }
        if (rec.affectedLineIds != null && !rec.affectedLineIds.isEmpty())
        {
            repointCharacterLinesByIds(rec.affectedLineIds, rec.loserName);
        }
    }
}
