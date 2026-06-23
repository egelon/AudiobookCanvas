package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;

import java.io.IOException;
import java.io.InputStream;

public class PdfFileRepository extends BaseDocumentRepository
{
    public PdfFileRepository(Application application)
    {
        super(application);
        PDFBoxResourceLoader.init(application.getApplicationContext());
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException
    {
        PDDocument document = null;
        try
        {
            document = PDDocument.load(in);
            String text = new PDFTextStripper().getText(document);
            if (text == null || text.trim().isEmpty())
            {
                throw new ExtractionException("No selectable text found in PDF (it may be scanned images)");
            }
            return text;
        }
        catch (InvalidPasswordException e)
        {
            throw new DrmProtectedException("PDF is password-protected / encrypted");
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read PDF", e);
        }
        finally
        {
            if (document != null)
            {
                try { document.close(); } catch (IOException ignored) { }
            }
        }
    }
}
