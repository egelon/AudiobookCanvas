package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;

@Dao
public interface ProjectProcessingStateDao extends BaseDao<ProjectProcessingState> {

    @Query("SELECT * FROM projectProcessingState WHERE project_id = :projectId")
    ProjectProcessingState getByProjectId(int projectId);
}
