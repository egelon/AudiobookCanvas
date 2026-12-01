package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * Picking a book file fills BOTH names of a new project. The shelf card shows the book title
 * (the project name only without one), so three imports whose titles stayed "New Audiobook" were
 * three cards nobody could tell apart, whatever their project names said. Each field follows the
 * rule of {@link ProjectNameAutoFill} on its own: a name the user typed in one field is kept, and
 * the other is still filled.
 */
public class NewProjectAutoFillTest
{
    private static final String DEFAULT_NAME = "New Project";
    private static final String DEFAULT_TITLE = "New Audiobook";

    private final NewProjectAutoFill autoFill = new NewProjectAutoFill(DEFAULT_NAME, DEFAULT_TITLE);

    @Test
    public void anUntouchedForm_getsBothNamesFromTheFile()
    {
        NewProjectAutoFill.Filled filled = autoFill.onFilePicked(DEFAULT_NAME, DEFAULT_TITLE, "Dune.epub");

        assertEquals("Dune", filled.projectName);
        assertEquals("the name the shelf card shows", "Dune", filled.bookTitle);
    }

    @Test
    public void emptyFields_areFilledToo()
    {
        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("", null, "Dune.epub");

        assertEquals("Dune", filled.projectName);
        assertEquals("Dune", filled.bookTitle);
    }

    @Test
    public void pickingAnotherFile_replacesBothNamesTheFirstFileGave()
    {
        autoFill.onFilePicked(DEFAULT_NAME, DEFAULT_TITLE, "Dune.epub");

        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("Dune", "Dune", "Emma.txt");

        assertEquals("Emma", filled.projectName);
        assertEquals("Emma", filled.bookTitle);
    }

    @Test
    public void aTitleTheUserTyped_isKept_andTheProjectNameIsStillFilled()
    {
        NewProjectAutoFill.Filled filled = autoFill.onFilePicked(DEFAULT_NAME, "Dune Messiah", "dune2.epub");

        assertEquals("dune2", filled.projectName);
        assertNull(filled.bookTitle);
    }

    @Test
    public void aProjectNameTheUserTyped_isKept_andTheTitleIsStillFilled()
    {
        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("My winter read", DEFAULT_TITLE, "Dune.epub");

        assertNull(filled.projectName);
        assertEquals("Dune", filled.bookTitle);
    }

    @Test
    public void bothTyped_bothKept()
    {
        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("My winter read", "Dune Messiah", "dune2.epub");

        assertNull(filled.projectName);
        assertNull(filled.bookTitle);
    }

    /** Editing the title a pick filled in makes it the user's; the project name still follows the file. */
    @Test
    public void aFilledTitleTheUserEdited_isKept_whileTheProjectNameFollowsTheNextFile()
    {
        autoFill.onFilePicked(DEFAULT_NAME, DEFAULT_TITLE, "dune.epub");

        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("dune", "Dune", "emma.txt");

        assertEquals("emma", filled.projectName);
        assertNull(filled.bookTitle);
    }

    /** The other way round: a project name the user made their own is kept, and the card's title follows the next file. */
    @Test
    public void aFilledProjectNameTheUserEdited_isKept_whileTheTitleFollowsTheNextFile()
    {
        autoFill.onFilePicked(DEFAULT_NAME, DEFAULT_TITLE, "dune.epub");

        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("My winter read", "dune", "emma.txt");

        assertNull(filled.projectName);
        assertEquals("emma", filled.bookTitle);
    }

    /** A third pick still knows which fields are the file's: what the second pick filled, not the first. */
    @Test
    public void aThirdPick_replacesWhatTheSecondFilled()
    {
        autoFill.onFilePicked(DEFAULT_NAME, DEFAULT_TITLE, "dune.epub");
        autoFill.onFilePicked("dune", "dune", "emma.txt");

        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("emma", "emma", "Moby Dick.pdf");

        assertEquals("Moby Dick", filled.projectName);
        assertEquals("Moby Dick", filled.bookTitle);
    }

    /** Each field's default is its own: the title's default is not an untouched project name. */
    @Test
    public void theOtherFieldsDefault_countsAsTyped()
    {
        NewProjectAutoFill.Filled filled = autoFill.onFilePicked(DEFAULT_TITLE, DEFAULT_NAME, "Dune.epub");

        assertNull(filled.projectName);
        assertNull(filled.bookTitle);
    }

    @Test
    public void aFileWithNoUsableName_leavesEachFieldItsOwnDefault()
    {
        NewProjectAutoFill.Filled filled = autoFill.onFilePicked("", "", null);

        assertEquals(DEFAULT_NAME, filled.projectName);
        assertEquals(DEFAULT_TITLE, filled.bookTitle);
    }
}
