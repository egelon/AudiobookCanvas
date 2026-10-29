package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.annotation.ColorInt;
import androidx.core.content.ContextCompat;

import com.nimbusbg.audiobookcanvas.R;

/**
 * The "Bookcloth" signature: every project is bound in one of eight cloth
 * colours, picked deterministically from its id so a book keeps its colour
 * across the shelf, its setup screen and the player. Gilt lettering
 * ({@code R.color.cloth_gilt}) reads on every cloth.
 */
public final class BookCloth
{
    private static final int[] CLOTHS = {
            R.color.cloth_green,
            R.color.cloth_oxblood,
            R.color.cloth_navy,
            R.color.cloth_ochre,
            R.color.cloth_plum,
            R.color.cloth_teal,
            R.color.cloth_rust,
            R.color.cloth_slate
    };

    private BookCloth() {}

    @ColorInt
    public static int forProject(Context context, int projectId)
    {
        int index = Math.floorMod(projectId, CLOTHS.length);
        return ContextCompat.getColor(context, CLOTHS[index]);
    }

    /**
     * The one name a book wears everywhere (shelf, setup header, player cover):
     * its book title, falling back to the project name.
     */
    public static String displayTitle(String bookTitle, String projectName)
    {
        if (bookTitle != null && !bookTitle.trim().isEmpty())
        {
            return bookTitle.trim();
        }
        return projectName != null ? projectName : "";
    }

    /** First letter of the title for the spine monogram; '?' for a blank title. */
    public static String monogram(String title)
    {
        if (title == null)
        {
            return "?";
        }
        String trimmed = title.trim();
        if (trimmed.isEmpty())
        {
            return "?";
        }
        int cp = trimmed.codePointAt(0);
        return new String(Character.toChars(cp)).toUpperCase();
    }
}
