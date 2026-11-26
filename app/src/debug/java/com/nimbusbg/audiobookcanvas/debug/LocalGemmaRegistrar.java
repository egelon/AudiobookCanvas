package com.nimbusbg.audiobookcanvas.debug;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;

import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;

/**
 * DEBUG BUILDS ONLY: registers the on-device Gemma engine with {@link LocalLlm} at process start. A
 * ContentProvider declared only in the debug manifest is created before {@code Application.onCreate}, so
 * main code never references the debug engine (or {@code :llamaspike}). It serves no data. Registering
 * is cheap: nothing is loaded until a chunk is analysed.
 */
public class LocalGemmaRegistrar extends ContentProvider
{
    @Override
    public boolean onCreate()
    {
        LocalLlm.register(new LocalGemmaFactory());
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder)
    {
        return null;
    }

    @Override
    public String getType(Uri uri)
    {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values)
    {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs)
    {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs)
    {
        return 0;
    }
}
