package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import com.nimbusbg.audiobookcanvas.data.local.entities.AppInfo;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;

import java.util.List;

@Dao
public interface ProjectWithMetadataDao
{
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertProject(AudiobookProject project);
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertAppInfo(AppInfo appInfo);
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertAudiobookData(AudiobookData audiobookData);
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertProjectWithMetadata(AudiobookProject project, AudiobookData audiobookData, AppInfo appInfo);
    
    
    @Transaction
    @Query("SELECT id FROM audiobookProject WHERE rowid = :rowId")
    int getProjectIdByRowId(long rowId);
    
    @Transaction
    @Query("SELECT * FROM audiobookProject WHERE rowid = :rowId")
    LiveData<ProjectWithMetadata> getProjectWithMetadataByRowId(long rowId);
    
    @Transaction
    @Query("Select * FROM audiobookProject WHERE id = :id")
    LiveData<ProjectWithMetadata> getProjectWithMetadataById(int id);

    /** Synchronous variant for callers already on a background executor (scene audio jobs). */
    @Transaction
    @Query("Select * FROM audiobookProject WHERE id = :id")
    ProjectWithMetadata getProjectWithMetadataByIdSync(int id);

    @Transaction
    @Query("Select * FROM audiobookProject ORDER BY id DESC")
    LiveData<List<ProjectWithMetadata>> getAllProjectWithMetadata();

    /** Every project, for callers already on a background thread (the clip-folder sweep). */
    @Transaction
    @Query("Select * FROM audiobookProject ORDER BY id ASC")
    List<ProjectWithMetadata> getAllProjectWithMetadataSync();
    
    @Transaction
    @Query("DELETE FROM audiobookProject WHERE id = :id")
    void deleteProjectWithMetadataById(int id);

    @Transaction
    @Query("DELETE FROM audiobookProject WHERE id IN (:ids)")
    void deleteProjectsWithMetadataByIds(List<Integer> ids);
    
    
    
    @Query("UPDATE audiobookProject SET name = :projectNameStr, output_audiobook_path = :audiobookFileName, last_modified = :modifiedTimestamp WHERE id =:project_id")
    void updateProjectNameById(int project_id, String projectNameStr, String audiobookFileName, long modifiedTimestamp);
    
    
    @Query("UPDATE audiobookData SET book_title = :bookNameStr, author = :authorNameStr, description = :projectDescriptionStr WHERE project_id =:project_id")
    void updateProjectMetadataById(int project_id, String bookNameStr, String authorNameStr, String projectDescriptionStr);
    
    @Query("UPDATE audiobookData SET book_language = :languageISOCode WHERE project_id =:project_id")
    void updateProjectLanguageById(int project_id, String languageISOCode);

    @Query("UPDATE audiobookData SET narration_pov = :pov WHERE project_id =:project_id")
    void updateNarrationPovByProjectId(int project_id, String pov);
    
    
    @Transaction
    @Query("Select * FROM audiobookData WHERE project_id =:id")
    LiveData<AudiobookData> getMetadataByProjectId(int id);
}
