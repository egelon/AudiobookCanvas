package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.ContentResolver;
import android.net.Uri;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.listeners.DocumentExtractionListener;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public abstract class BaseDocumentRepository
{
    protected final ContentResolver contentResolver;

    public static final ExecutorService extractionExecutor = Executors.newFixedThreadPool(1);

    protected BaseDocumentRepository(Application application)
    {
        this.contentResolver = application.getApplicationContext().getContentResolver();
    }

    public abstract String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException;

    public void extractText(Uri uri, DocumentExtractionListener listener)
    {
        extractionExecutor.execute(() -> {
            try (InputStream in = contentResolver.openInputStream(uri))
            {
                if (in == null)
                {
                    listener.OnExtractionError(new ExtractionException("Could not open file stream"));
                    return;
                }
                String text = extractFromStream(in);
                listener.OnTextExtracted(text);
            }
            catch (DrmProtectedException drm)
            {
                Log.d("BaseDocumentRepository", "DRM-protected source refused: " + drm.getMessage());
                listener.OnDrmProtected();
            }
            catch (Exception e)
            {
                Log.e("BaseDocumentRepository", "Extraction failed: " + e.getMessage());
                listener.OnExtractionError(e);
            }
        });
    }
}
