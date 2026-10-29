package com.nimbusbg.audiobookcanvas.util;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

/**
 * Resolves a human-readable file name for a SAF {@code content://} URI — the
 * {@link OpenableColumns#DISPLAY_NAME} the provider reports, falling back to the URI's
 * last path segment when the provider can't be queried (e.g. the persisted read grant
 * is gone). Shared by the import pipeline (extension sniffing) and the UI (showing
 * "book.epub" instead of the raw URI).
 */
public final class UriDisplayName
{
    private UriDisplayName() {}

    public static String query(ContentResolver contentResolver, Uri uri)
    {
        try (Cursor cursor = contentResolver.query(uri, null, null, null, null))
        {
            if (cursor != null && cursor.moveToFirst())
            {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0)
                {
                    return cursor.getString(index);
                }
            }
        }
        catch (Exception ignored)
        {
            // Fall through to the last path segment.
        }
        return uri.getLastPathSegment();
    }

    /** Same as {@link #query} but tolerant of a null/empty/unparseable stored URI string. */
    public static String forDisplay(ContentResolver contentResolver, String uriString)
    {
        if (uriString == null || uriString.isEmpty())
        {
            return "";
        }
        String name = query(contentResolver, Uri.parse(uriString));
        return name == null || name.isEmpty() ? uriString : name;
    }
}
