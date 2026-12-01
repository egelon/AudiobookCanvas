package com.nimbusbg.audiobookcanvas.util;

/**
 * What the delete dialog says about ONE project so the user can tell it from its neighbours
 * on the shelf: its name, the book file it was made from and how many scenes it holds.
 */
public final class ProjectDeleteSummary
{
    public final int projectId;
    /** The project's name as stored; may be blank. */
    public final String projectName;
    /** The book file's display name, or "" when it is not known. */
    public final String sourceFileName;
    public final int sceneCount;

    public ProjectDeleteSummary(int projectId, String projectName, String sourceFileName, int sceneCount)
    {
        this.projectId = projectId;
        this.projectName = projectName == null ? "" : projectName;
        this.sourceFileName = sourceFileName == null ? "" : sourceFileName;
        this.sceneCount = sceneCount;
    }
}
