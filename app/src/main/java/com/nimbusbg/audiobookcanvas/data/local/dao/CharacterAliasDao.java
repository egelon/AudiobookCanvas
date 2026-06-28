package com.nimbusbg.audiobookcanvas.data.local.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;

import java.util.List;

@Dao
public interface CharacterAliasDao
{
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertAlias(CharacterAlias alias);

    // SQLite NOCASE collation gives ASCII case-insensitive matching (Phase 1 requirement:
    // exact OR case-insensitive only — never fuzzy). Cyrillic only matches case-sensitively.
    @Query("SELECT * FROM characterAlias WHERE project_id = :projectId AND alias = :alias COLLATE NOCASE LIMIT 1")
    CharacterAlias findAliasByName(int projectId, String alias);

    @Query("SELECT * FROM characterAlias WHERE project_id = :projectId")
    List<CharacterAlias> getAliasesForProject(int projectId);
}
