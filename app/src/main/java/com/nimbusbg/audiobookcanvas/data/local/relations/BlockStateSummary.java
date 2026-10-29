package com.nimbusbg.audiobookcanvas.data.local.relations;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;

/**
 * One row of the shelf's per-project pipeline snapshot: how many extraction chunks
 * of a project are in a given {@link BlockState}, and how many source bytes they
 * span. Grouped in SQL so the project list never loads chunk text.
 */
public class BlockStateSummary
{
    public int projectId;
    public BlockState state;
    public int blockCount;
    public long byteLength;

    public BlockStateSummary(int projectId, BlockState state, int blockCount, long byteLength)
    {
        this.projectId = projectId;
        this.state = state;
        this.blockCount = blockCount;
        this.byteLength = byteLength;
    }
}
