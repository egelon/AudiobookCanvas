package com.nimbusbg.audiobookcanvas.data.local;

import java.util.List;

/**
 * Reversible record of one applied merge (Phase 2 U1). Produced by
 * ProjectWithTextBlocksDao.applyMergeTransaction and consumed by
 * undoMergeTransaction to support in-screen undo. Plain carrier — not a Room entity.
 */
public class MergeUndoRecord
{
    public int projectId;
    public int survivorId;
    public String survivorName;
    public int loserId;
    public String loserName;
    public List<Integer> affectedLineIds; // characterLine ids re-pointed loser -> survivor
    public List<Integer> movedAliasIds;   // characterAlias ids re-homed loser -> survivor
    public long addedAliasRowId;           // rowid of inserted survivor alias (loserName), or -1
}
