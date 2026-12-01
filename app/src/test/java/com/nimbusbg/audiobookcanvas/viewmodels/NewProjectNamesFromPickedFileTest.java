package com.nimbusbg.audiobookcanvas.viewmodels;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.util.BookCloth;
import com.nimbusbg.audiobookcanvas.util.NewProjectAutoFill;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Picking a book file on the New Project screen, as the ViewModel sees it
 * ({@link ProjectWithMetadataViewModel#namesForPickedFile}): the pending project starts with the
 * app's REAL default names, and those must count as untouched, each for its own field. The rule
 * itself is {@link NewProjectAutoFill}'s (JVM-tested); this guards the wiring to the string
 * resources and to the pending project the screen is drawn from after a rotation.
 *
 * <p>Nothing here observes LiveData, so the database is never opened.</p>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NewProjectNamesFromPickedFileTest
{
    private ProjectWithMetadataViewModel viewModel;

    @Before
    public void setUp()
    {
        Application app = ApplicationProvider.getApplicationContext();
        viewModel = new ProjectWithMetadataViewModel(app);
    }

    @Test
    public void aFreshNewProject_takesTheFilesNameAsItsProjectName_andAsItsBookTitle()
    {
        NewProjectAutoFill.Filled filled = viewModel.namesForPickedFile("dune.epub");

        assertEquals("dune", filled.projectName);
        assertEquals("dune", filled.bookTitle);
        ProjectWithMetadata pending = viewModel.getNewProject();
        assertEquals("dune", pending.project.getProjectName());
        assertEquals("dune", pending.audiobookData.getBookTitle());
        assertEquals("what the shelf card will show", "dune",
                BookCloth.displayTitle(pending.audiobookData.getBookTitle(), pending.project.getProjectName()));
    }

    @Test
    public void aTitleTheUserTyped_staysOnThePendingProject_whenAnotherFileIsPicked()
    {
        viewModel.namesForPickedFile("dune.epub");
        viewModel.setBookName("Dune Messiah");

        NewProjectAutoFill.Filled filled = viewModel.namesForPickedFile("emma.txt");

        assertEquals("emma", filled.projectName);
        assertNull(filled.bookTitle);
        assertEquals("emma", viewModel.getNewProject().project.getProjectName());
        assertEquals("Dune Messiah", viewModel.getNewProject().audiobookData.getBookTitle());
    }

    @Test
    public void aProjectNameTheUserTyped_stays_andTheTitleFollowsTheOtherFile()
    {
        viewModel.namesForPickedFile("dune.epub");
        viewModel.setProjectName("My winter read");

        NewProjectAutoFill.Filled filled = viewModel.namesForPickedFile("emma.txt");

        assertNull(filled.projectName);
        assertEquals("emma", filled.bookTitle);
        assertEquals("My winter read", viewModel.getNewProject().project.getProjectName());
        assertEquals("emma", viewModel.getNewProject().audiobookData.getBookTitle());
    }
}
