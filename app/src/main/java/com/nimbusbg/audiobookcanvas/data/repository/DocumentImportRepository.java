package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.nimbusbg.audiobookcanvas.data.listeners.DocumentExtractionListener;

public class DocumentImportRepository
{
    private final ContentResolver contentResolver;
    private final TxtFileRepository txtRepository;
    private final PdfFileRepository pdfRepository;
    private final EpubFileRepository epubRepository;
    private final DocxFileRepository docxRepository;

    public DocumentImportRepository(Application application)
    {
        this.contentResolver = application.getApplicationContext().getContentResolver();
        this.txtRepository = new TxtFileRepository(application);
        this.pdfRepository = new PdfFileRepository(application);
        this.epubRepository = new EpubFileRepository(application);
        this.docxRepository = new DocxFileRepository(application);
    }

    public BaseDocumentRepository extractorFor(String mimeType, String fileName)
    {
        String mime = mimeType == null ? "" : mimeType.toLowerCase();
        String name = fileName == null ? "" : fileName.toLowerCase();

        if (mime.equals("text/plain") || name.endsWith(".txt"))
        {
            return txtRepository;
        }
        if (mime.equals("application/pdf") || name.endsWith(".pdf"))
        {
            return pdfRepository;
        }
        if (mime.equals("application/epub+zip") || name.endsWith(".epub"))
        {
            return epubRepository;
        }
        if (mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                || name.endsWith(".docx"))
        {
            return docxRepository;
        }
        return null;
    }

    public boolean isSupported(String mimeType, String fileName)
    {
        return extractorFor(mimeType, fileName) != null;
    }

    public void extractText(Uri uri, DocumentExtractionListener listener)
    {
        String mimeType = contentResolver.getType(uri);
        String fileName = queryDisplayName(uri);
        BaseDocumentRepository extractor = extractorFor(mimeType, fileName);
        if (extractor == null)
        {
            listener.OnExtractionError(
                new ExtractionException("Unsupported file type: " + mimeType + " / " + fileName));
            return;
        }
        extractor.extractText(uri, listener);
    }

    private String queryDisplayName(Uri uri)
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
}
