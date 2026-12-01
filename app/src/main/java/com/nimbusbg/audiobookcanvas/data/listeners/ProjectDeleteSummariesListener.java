package com.nimbusbg.audiobookcanvas.data.listeners;

import com.nimbusbg.audiobookcanvas.util.ProjectDeleteSummary;

import java.util.List;

/** Reports what the delete dialog says about the projects it is about to delete. */
public interface ProjectDeleteSummariesListener
{
    /** Called on the repository's executor: one summary per project that still exists. */
    void onSummariesLoaded(List<ProjectDeleteSummary> summaries);
}
