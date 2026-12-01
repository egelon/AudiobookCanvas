package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/**
 * A delete dialog may only open when it names exactly what its Delete button removes. The names
 * arrive a moment after the tap, and the shelf's selection can change in that moment.
 */
public class DeleteConfirmationTest
{
    @Test
    public void itNamesTheProjectsItWasAskedFor_inAnyOrder()
    {
        DeleteConfirmation confirmation = askedFor(9, 7, 3);

        assertTrue(confirmation.names(Arrays.asList(9, 7, 3)));
        assertTrue(confirmation.names(Arrays.asList(3, 9, 7)));
    }

    @Test
    public void aSelectionThatGrew_isNotNamed()
    {
        assertFalse(askedFor(9, 7).names(Arrays.asList(9, 7, 3)));
    }

    @Test
    public void aSelectionThatShrank_isNotNamed()
    {
        assertFalse(askedFor(9, 7, 3).names(Arrays.asList(9, 7)));
    }

    @Test
    public void anotherProject_isNotNamed()
    {
        assertFalse(askedFor(9).names(Collections.singletonList(7)));
        assertTrue(askedFor(9).names(Collections.singletonList(9)));
    }

    @Test
    public void nothingToDelete_isNeverNamed()
    {
        assertFalse(askedFor(9).names(Collections.<Integer>emptyList()));
        assertFalse(askedFor().names(Collections.<Integer>emptyList()));
        assertFalse(askedFor(9).names(null));
    }

    /** What could be read does not change what was asked: a project with no summary still counts. */
    @Test
    public void itIsAboutWhatWasAsked_notWhatCouldBeRead()
    {
        DeleteConfirmation confirmation = new DeleteConfirmation(Arrays.asList(9, 7),
                Collections.singletonList(new ProjectDeleteSummary(9, "Dune", "Dune", "dune.epub", 3)));

        assertTrue(confirmation.names(Arrays.asList(7, 9)));
        assertFalse(confirmation.names(Collections.singletonList(9)));
    }

    private static DeleteConfirmation askedFor(Integer... ids)
    {
        return new DeleteConfirmation(Arrays.asList(ids), Collections.<ProjectDeleteSummary>emptyList());
    }
}
