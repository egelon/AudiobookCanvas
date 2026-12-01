package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;

import android.content.res.Resources;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The delete dialog names what it deletes. The owner once deleted the wrong project because three
 * cards were all called "New Project" and the dialog only said "Delete this project?". The words
 * are the app's real string resources, so the exact dialog text is pinned here.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class DeleteDialogMessageTest
{
    private static final String ONE_WARNING =
            "Delete this project? This permanently removes its audio and cannot be undone.";
    private static final String MANY_WARNING =
            "Delete the selected project(s)? This permanently removes their audio and cannot be undone.";

    private Resources res;

    @Before
    public void setUp()
    {
        res = ApplicationProvider.getApplicationContext().getResources();
    }

    // ---- one project ---------------------------------------------------------------------------

    @Test
    public void oneProject_isNamedWithItsBookFileAndSceneCount_aboveTheWarning()
    {
        assertEquals("“Dune” — dune.epub, 42 scenes\n\n" + ONE_WARNING,
                one(summary(1, "Dune", "dune.epub", 42)));
    }

    // ---- the two names of a project ------------------------------------------------------------
    // The shelf card shows the book title (the project name only without one), so the line
    // leads with it; the project name follows when it says something else.

    /** Two imports with untouched fields: only the project name could tell them apart. */
    @Test
    public void aTitleAndADifferentProjectName_areBothShown_theTitleFirst()
    {
        assertEquals("“New Audiobook” (project “dune”) — dune.epub, 42 scenes\n\n" + ONE_WARNING,
                one(new ProjectDeleteSummary(1, "New Audiobook", "dune", "dune.epub", 42)));
    }

    @Test
    public void aTitleAndTheSameProjectName_areShownOnce()
    {
        assertEquals("“Dune” — dune.epub, 42 scenes\n\n" + ONE_WARNING,
                one(new ProjectDeleteSummary(1, "Dune", "Dune", "dune.epub", 42)));
        assertEquals("“Dune” — dune.epub, 42 scenes\n\n" + ONE_WARNING,
                one(new ProjectDeleteSummary(1, " Dune ", "Dune", "dune.epub", 42)));
    }

    /** Without a title the card shows the project name, and so does the dialog. */
    @Test
    public void aProjectWithoutATitle_isNamedByItsProjectName()
    {
        assertEquals("“My winter read” — dune.epub, 42 scenes\n\n" + ONE_WARNING,
                one(new ProjectDeleteSummary(1, "  ", "My winter read", "dune.epub", 42)));
        assertEquals("“My winter read” — dune.epub, 42 scenes\n\n" + ONE_WARNING,
                one(new ProjectDeleteSummary(1, null, "My winter read", "dune.epub", 42)));
    }

    @Test
    public void aTitleWithoutAProjectName_isNamedByItsTitle()
    {
        assertEquals("“Dune” — dune.epub, 42 scenes\n\n" + ONE_WARNING,
                one(new ProjectDeleteSummary(1, "Dune", "  ", "dune.epub", 42)));
    }

    @Test
    public void theSceneCountIsAPlural()
    {
        assertEquals("“Dune” — dune.epub, 0 scenes\n\n" + ONE_WARNING, one(summary(1, "Dune", "dune.epub", 0)));
        assertEquals("“Dune” — dune.epub, 1 scene\n\n" + ONE_WARNING, one(summary(1, "Dune", "dune.epub", 1)));
        assertEquals("“Dune” — dune.epub, 2 scenes\n\n" + ONE_WARNING, one(summary(1, "Dune", "dune.epub", 2)));
    }

    @Test
    public void aProjectWhoseBookFileIsNotKnown_isNamedWithoutIt()
    {
        assertEquals("“Dune” — 3 scenes\n\n" + ONE_WARNING, one(summary(1, "Dune", "", 3)));
        assertEquals("“Dune” — 3 scenes\n\n" + ONE_WARNING, one(summary(1, "Dune", null, 3)));
        assertEquals("“Dune” — 3 scenes\n\n" + ONE_WARNING, one(summary(1, "Dune", "   ", 3)));
    }

    @Test
    public void aProjectWithoutAnyName_isStillALineOfItsOwn()
    {
        assertEquals("“Unnamed project” — dune.epub, 3 scenes\n\n" + ONE_WARNING,
                one(new ProjectDeleteSummary(1, "  ", "", "dune.epub", 3)));
    }

    // ---- several projects ----------------------------------------------------------------------

    @Test
    public void severalProjects_getOneLineEach_inTheOrderGiven()
    {
        String message = DeleteDialogMessage.build(res, Arrays.asList(
                new ProjectDeleteSummary(9, "New Audiobook", "dune", "dune.epub", 42),
                new ProjectDeleteSummary(8, "New Audiobook", "New Project", "emma.txt", 0),
                summary(7, "Moby", "", 1)), R.string.delete_projects_dialog_message);

        assertEquals("• “New Audiobook” (project “dune”) — dune.epub, 42 scenes\n"
                + "• “New Audiobook” (project “New Project”) — emma.txt, 0 scenes\n"
                + "• “Moby” — 1 scene\n\n"
                + MANY_WARNING, message);
    }

    @Test
    public void fiveProjects_areAllListed()
    {
        assertEquals(lines(5) + "\n" + MANY_WARNING, many(5));
    }

    @Test
    public void moreThanFive_listsTheFirstFive_andCountsTheRest()
    {
        assertEquals(lines(5) + "and 1 more project\n\n" + MANY_WARNING, many(6));
        assertEquals(lines(5) + "and 3 more projects\n\n" + MANY_WARNING, many(8));
    }

    /** Nothing could be read (the rows are gone, or the read failed): the dialog still warns. */
    @Test
    public void noSummaries_leavesTheWarningAlone()
    {
        assertEquals(ONE_WARNING, DeleteDialogMessage.build(res,
                Collections.<ProjectDeleteSummary>emptyList(), R.string.delete_project_dialog_message));
        assertEquals(MANY_WARNING, DeleteDialogMessage.build(res, null, R.string.delete_projects_dialog_message));
    }

    // ---- helpers -------------------------------------------------------------------------------

    private String one(ProjectDeleteSummary summary)
    {
        return DeleteDialogMessage.build(res, Collections.singletonList(summary),
                R.string.delete_project_dialog_message);
    }

    /** {@code count} projects "Book 1".."Book count", each with its own file and that many scenes + 1. */
    private String many(int count)
    {
        List<ProjectDeleteSummary> summaries = new ArrayList<>();
        for (int i = 1; i <= count; i++)
        {
            summaries.add(summary(i, "Book " + i, "book" + i + ".txt", i + 1));
        }
        return DeleteDialogMessage.build(res, summaries, R.string.delete_projects_dialog_message);
    }

    /** The lines {@link #many} gives for its first {@code count} projects, each ending in a line break. */
    private static String lines(int count)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= count; i++)
        {
            sb.append("• “Book ").append(i).append("” — book").append(i).append(".txt, ")
                    .append(i + 1).append(" scenes\n");
        }
        return sb.toString();
    }

    /** A project whose title and project name are the same {@code name}. */
    private static ProjectDeleteSummary summary(int id, String name, String file, int scenes)
    {
        return new ProjectDeleteSummary(id, name, name, file, scenes);
    }
}
