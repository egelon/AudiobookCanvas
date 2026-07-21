package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Query;
import androidx.room.Transaction;

import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.MetadataWithCharacters;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;

import java.util.List;

@Dao
public interface TextBlockWithDataDao
{
    @Transaction
    @Query("Select * FROM textBlock WHERE project_id = :id")
    LiveData<List<TextBlockWithData>> getTextBlocksWithDataByProjectId(int id);
    
    @Transaction
    @Query("Select * FROM textBlock WHERE id = :id")
    LiveData<TextBlockWithData> getTextBlockWithDataByTextBlockId(int id);
    
    @Transaction
    @Query("Select * FROM audiobookData WHERE project_id = :prjId")
    LiveData<MetadataWithCharacters> getMetadataWithAllCharactersByProjectId(int prjId);

    // Excludes reconciliation-merged (tombstoned) characters so merged-away duplicates
    // don't appear in the Character Lines character dropdown / voice assignment.
    @Transaction
    @Query("Select * FROM storyCharacter WHERE project_id = :prjId AND merged_into_id IS NULL")
    LiveData<List<StoryCharacter>> getAllCharactersByProjectId(int prjId);

    @Query("UPDATE storyCharacter SET voice =:newVoice WHERE name =:selectedCharacterName AND project_id =:projectId")
    void updateCharacterVoice(String selectedCharacterName, String newVoice, int projectId);

    // ---- synchronous lookups (sanctioned sync sub-pattern) ----
    // Must run on databaseWriteExecutor / a background thread, never the main thread.

    @Query("SELECT * FROM storyCharacter WHERE project_id = :projectId AND name = :name LIMIT 1")
    StoryCharacter getCharacterByNameSync(int projectId, String name);

    @Query("SELECT * FROM textBlock WHERE id = :textblockId")
    TextBlock getTextBlockByIdSync(int textblockId);

    @Query("SELECT * FROM audiobookProject WHERE id = :projectId")
    AudiobookProject getProjectByIdSync(int projectId);
}
