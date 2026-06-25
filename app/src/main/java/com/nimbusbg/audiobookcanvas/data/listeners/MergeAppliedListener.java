package com.nimbusbg.audiobookcanvas.data.listeners;

import com.nimbusbg.audiobookcanvas.data.local.MergeUndoRecord;
import java.util.List;

public interface MergeAppliedListener
{
    void onMergesApplied(List<MergeUndoRecord> undoRecords);
    void onError(String message);
}
