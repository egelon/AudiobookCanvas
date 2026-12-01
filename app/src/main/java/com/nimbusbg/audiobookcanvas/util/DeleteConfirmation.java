package com.nimbusbg.audiobookcanvas.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/**
 * A delete waiting for the user's confirmation: the projects it was asked for, and what the
 * dialog says about them. The names are read off the main thread, so by the time they arrive
 * the screen may want to delete something else; {@link #names} is the check that a dialog only
 * opens when it names exactly what its Delete button removes. Pure Java (JVM-tested).
 */
public final class DeleteConfirmation
{
    /** The projects the confirmation was asked for, in the order to name them. */
    public final List<Integer> projectIds;
    /** What is known about them; fewer than asked (even none) when a project could not be read. */
    public final List<ProjectDeleteSummary> summaries;

    public DeleteConfirmation(List<Integer> projectIds, List<ProjectDeleteSummary> summaries)
    {
        this.projectIds = Collections.unmodifiableList(new ArrayList<>(projectIds));
        this.summaries = Collections.unmodifiableList(new ArrayList<>(summaries));
    }

    /** True when this was asked for exactly the projects {@code toDelete}, in any order. */
    public boolean names(Collection<Integer> toDelete)
    {
        return toDelete != null && !toDelete.isEmpty()
                && new HashSet<>(projectIds).equals(new HashSet<>(toDelete));
    }
}
