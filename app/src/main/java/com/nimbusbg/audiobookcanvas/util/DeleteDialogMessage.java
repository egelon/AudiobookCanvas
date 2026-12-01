package com.nimbusbg.audiobookcanvas.util;

import android.content.res.Resources;

import com.nimbusbg.audiobookcanvas.R;

import java.util.List;

/**
 * The text of a delete-project dialog: WHICH projects it deletes, above the warning about what
 * is removed. Several shelf cards can carry the same name, so each project is named by its name,
 * its book file and its scene count.
 *
 * <p>The name leads with what the project's shelf card shows ({@link BookCloth#displayTitle}:
 * the book title, the project name without one), so the line can be matched to the card. The
 * project name follows when it says something else: on untouched cards the titles are all the
 * default, and the project name is the one that differs.</p>
 *
 * <p>One project is one plain line; several are a list, one line each, of at most
 * {@link #MAX_LISTED} lines closed by "and N more projects". Every word is a string resource
 * (Robolectric-tested against the real ones); with nothing to name, the warning stands alone.</p>
 */
public final class DeleteDialogMessage
{
    /** The most projects a dialog lists by name. */
    public static final int MAX_LISTED = 5;

    private DeleteDialogMessage() {}

    /**
     * @param summaries  the projects to name, in the order to list them; null or empty names none
     * @param warningRes the dialog's warning about what is removed
     */
    public static String build(Resources res, List<ProjectDeleteSummary> summaries, int warningRes)
    {
        String warning = res.getString(warningRes);
        if (summaries == null || summaries.isEmpty())
        {
            return warning;
        }
        StringBuilder message = new StringBuilder();
        if (summaries.size() == 1)
        {
            message.append(line(res, summaries.get(0))).append('\n');
        }
        else
        {
            int listed = Math.min(summaries.size(), MAX_LISTED);
            for (int i = 0; i < listed; i++)
            {
                message.append(res.getString(R.string.delete_dialog_list_item, line(res, summaries.get(i))))
                        .append('\n');
            }
            int more = summaries.size() - listed;
            if (more > 0)
            {
                message.append(res.getQuantityString(R.plurals.delete_dialog_more_projects, more, more))
                        .append('\n');
            }
        }
        return message.append('\n').append(warning).toString();
    }

    /** “name” — book file, n scenes (the book file left out when it is not known). */
    private static String line(Resources res, ProjectDeleteSummary summary)
    {
        String name = name(res, summary);
        String scenes = res.getQuantityString(R.plurals.delete_dialog_scene_count,
                summary.sceneCount, summary.sceneCount);
        String file = summary.sourceFileName.trim();
        return file.isEmpty()
                ? res.getString(R.string.delete_dialog_project_line_no_file, name, scenes)
                : res.getString(R.string.delete_dialog_project_line, name, file, scenes);
    }

    /** “card name”, or “card name” (project “project name”) when the two differ. */
    private static String name(Resources res, ProjectDeleteSummary summary)
    {
        String projectName = summary.projectName.trim();
        String cardName = BookCloth.displayTitle(summary.bookTitle, projectName);
        if (cardName.isEmpty())
        {
            cardName = res.getString(R.string.delete_dialog_unnamed_project);
        }
        return projectName.isEmpty() || projectName.equals(cardName)
                ? res.getString(R.string.delete_dialog_name, cardName)
                : res.getString(R.string.delete_dialog_name_and_project_name, cardName, projectName);
    }
}
