package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.ContentResolver;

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
}
