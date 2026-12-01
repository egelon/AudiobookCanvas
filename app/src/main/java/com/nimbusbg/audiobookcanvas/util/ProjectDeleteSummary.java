package com.nimbusbg.audiobookcanvas.util;

/**
 * What the delete dialog says about ONE project so the user can tell it from its neighbours
 * on the shelf: its names, the book file it was made from and how many scenes it holds.
 *
 * <p>A project has two names. Its shelf card and its screen's header show the BOOK TITLE, and
 * the project name only when there is no title ({@link BookCloth#displayTitle}); the project
 * name is a field of the project screen. The dialog needs both: the first to match the card
 * the user tapped, the second because it is often the only one that differs between cards.</p>
 */
public final class ProjectDeleteSummary
{
    public final int projectId;
    /** The book's title as stored; may be blank. */
    public final String bookTitle;
    /** The project's name as stored; may be blank. */
    public final String projectName;
    /** The book file's display name, or "" when it is not known. */
    public final String sourceFileName;
    public final int sceneCount;

    public ProjectDeleteSummary(int projectId, String bookTitle, String projectName,
                                String sourceFileName, int sceneCount)
    {
        this.projectId = projectId;
        this.bookTitle = bookTitle == null ? "" : bookTitle;
        this.projectName = projectName == null ? "" : projectName;
        this.sourceFileName = sourceFileName == null ? "" : sourceFileName;
        this.sceneCount = sceneCount;
    }
}
