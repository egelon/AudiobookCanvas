package com.nimbusbg.audiobookcanvas.util;

/**
 * Picking a book file names a new project after it, in BOTH of its names: the project name and
 * the book title. The title is the one the shelf card, the project screen's header and the player
 * show ({@link BookCloth#displayTitle}), so it is what keeps several imports apart on the shelf.
 *
 * <p>Each field follows {@link ProjectNameAutoFill} on its own, against its own default: it is
 * replaced only while it holds nothing the user typed. Pure Java (JVM-tested); the New Project
 * screen's ViewModel keeps one, so what was filled in is still known after a rotation or fold.</p>
 */
public final class NewProjectAutoFill
{
    /** What a pick puts into the two fields; a null field stays as the user left it. */
    public static final class Filled
    {
        public final String projectName;
        public final String bookTitle;

        Filled(String projectName, String bookTitle)
        {
            this.projectName = projectName;
            this.bookTitle = bookTitle;
        }
    }

    private final ProjectNameAutoFill projectName;
    private final ProjectNameAutoFill bookTitle;

    public NewProjectAutoFill(String defaultProjectName, String defaultBookTitle)
    {
        projectName = new ProjectNameAutoFill(defaultProjectName);
        bookTitle = new ProjectNameAutoFill(defaultBookTitle);
    }

    /** A book file was picked while the two fields hold these values. */
    public Filled onFilePicked(String currentProjectName, String currentBookTitle, String fileDisplayName)
    {
        return new Filled(projectName.onFilePicked(currentProjectName, fileDisplayName),
                bookTitle.onFilePicked(currentBookTitle, fileDisplayName));
    }
}
