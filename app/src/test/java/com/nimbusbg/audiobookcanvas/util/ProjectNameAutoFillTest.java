package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * A new project is named after its book file, so three imports do not sit on the shelf under
 * the same default names. Two rules: what name a file gives, and when that name may replace what
 * a name field holds (never a name the user typed). The rule is one field's; that it runs for the
 * project name and the book title, each on its own, is {@link NewProjectAutoFillTest}'s.
 */
public class ProjectNameAutoFillTest
{
    private static final String DEFAULT = "New Project";

    // ---- the name a file gives ------------------------------------------------------------------

    @Test
    public void theExtensionGoes()
    {
        assertEquals("Dune", ProjectNameAutoFill.nameFromFile("Dune.epub", DEFAULT));
        assertEquals("war_and_peace", ProjectNameAutoFill.nameFromFile("war_and_peace.TXT", DEFAULT));
        assertEquals("Emma (1815)", ProjectNameAutoFill.nameFromFile("Emma (1815).docx", DEFAULT));
        assertEquals("scan", ProjectNameAutoFill.nameFromFile("scan.pdf", DEFAULT));
    }

    @Test
    public void onlyTheLastPartGoes_whenTheNameHasSeveralDots()
    {
        assertEquals("My.Book.Vol.1", ProjectNameAutoFill.nameFromFile("My.Book.Vol.1.epub", DEFAULT));
        assertEquals("Dr. Jekyll and Mr. Hyde",
                ProjectNameAutoFill.nameFromFile("Dr. Jekyll and Mr. Hyde.txt", DEFAULT));
        assertEquals("archive.tar", ProjectNameAutoFill.nameFromFile("archive.tar.gz", DEFAULT));
    }

    @Test
    public void aNameWithoutAnExtensionStaysWhole()
    {
        assertEquals("Dune", ProjectNameAutoFill.nameFromFile("Dune", DEFAULT));
        // A dot inside a title is not an extension: what follows it is not one short word.
        assertEquals("Dr. Jekyll and Mr. Hyde",
                ProjectNameAutoFill.nameFromFile("Dr. Jekyll and Mr. Hyde", DEFAULT));
        assertEquals("Book Vol.2", ProjectNameAutoFill.nameFromFile("Book Vol.2", DEFAULT));
        assertEquals("Dune.", ProjectNameAutoFill.nameFromFile("Dune.", DEFAULT));
        assertEquals("a.verylongtail", ProjectNameAutoFill.nameFromFile("a.verylongtail", DEFAULT));
    }

    @Test
    public void aNameThatIsOnlyAnExtensionStaysWhole()
    {
        assertEquals(".epub", ProjectNameAutoFill.nameFromFile(".epub", DEFAULT));
    }

    @Test
    public void theNameIsTrimmed()
    {
        assertEquals("Dune", ProjectNameAutoFill.nameFromFile("  Dune.epub  ", DEFAULT));
        assertEquals("Dune", ProjectNameAutoFill.nameFromFile("Dune .epub", DEFAULT));
    }

    @Test
    public void aBlankFileNameGivesTheDefault()
    {
        assertEquals(DEFAULT, ProjectNameAutoFill.nameFromFile(null, DEFAULT));
        assertEquals(DEFAULT, ProjectNameAutoFill.nameFromFile("", DEFAULT));
        assertEquals(DEFAULT, ProjectNameAutoFill.nameFromFile("   ", DEFAULT));
    }

    // ---- when the field takes it -------------------------------------------------------------

    @Test
    public void anEmptyFieldIsFilled()
    {
        ProjectNameAutoFill autoFill = new ProjectNameAutoFill(DEFAULT);

        assertEquals("Dune", autoFill.onFilePicked("", "Dune.epub"));
        assertEquals("Emma", new ProjectNameAutoFill(DEFAULT).onFilePicked(null, "Emma.txt"));
        assertEquals("Emma", new ProjectNameAutoFill(DEFAULT).onFilePicked("   ", "Emma.txt"));
    }

    @Test
    public void theDefaultNameIsReplaced()
    {
        ProjectNameAutoFill autoFill = new ProjectNameAutoFill(DEFAULT);

        assertEquals("Dune", autoFill.onFilePicked(DEFAULT, "Dune.epub"));
    }

    @Test
    public void pickingAnotherFileReplacesTheNameTheFirstFileGave()
    {
        ProjectNameAutoFill autoFill = new ProjectNameAutoFill(DEFAULT);
        String first = autoFill.onFilePicked(DEFAULT, "Dune.epub");

        assertEquals("Emma", autoFill.onFilePicked(first, "Emma.txt"));
        assertEquals("Moby Dick", autoFill.onFilePicked("Emma", "Moby Dick.pdf"));
    }

    @Test
    public void aNameTheUserTypedIsKept()
    {
        ProjectNameAutoFill autoFill = new ProjectNameAutoFill(DEFAULT);

        assertNull(autoFill.onFilePicked("My winter read", "Dune.epub"));
        // ...and the next pick does not take it either.
        assertNull(autoFill.onFilePicked("My winter read", "Emma.txt"));
    }

    @Test
    public void aFilledNameTheUserThenEditedIsKept()
    {
        ProjectNameAutoFill autoFill = new ProjectNameAutoFill(DEFAULT);
        autoFill.onFilePicked(DEFAULT, "Dune.epub");

        assertNull(autoFill.onFilePicked("Dune, part one", "Emma.txt"));
    }

    @Test
    public void aFieldTheUserEmptiedAfterTypingIsFilledAgain()
    {
        ProjectNameAutoFill autoFill = new ProjectNameAutoFill(DEFAULT);
        assertNull(autoFill.onFilePicked("My winter read", "Dune.epub"));

        assertEquals("Emma", autoFill.onFilePicked("", "Emma.txt"));
        assertEquals("Moby Dick", autoFill.onFilePicked("Emma", "Moby Dick.pdf"));
    }

    @Test
    public void aFileWithNoUsableNameGivesTheDefault_andTheNextFileStillReplacesIt()
    {
        ProjectNameAutoFill autoFill = new ProjectNameAutoFill(DEFAULT);

        assertEquals(DEFAULT, autoFill.onFilePicked("", null));
        assertEquals("Dune", autoFill.onFilePicked(DEFAULT, "Dune.epub"));
    }
}
