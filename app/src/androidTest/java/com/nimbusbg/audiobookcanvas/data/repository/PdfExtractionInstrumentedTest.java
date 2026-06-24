package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

@RunWith(AndroidJUnit4.class)
public class PdfExtractionInstrumentedTest {

    @Before
    public void setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext());
    }

    private byte[] onePagePdf(String body) throws Exception {
        PDDocument doc = new PDDocument();
        PDPage page = new PDPage();
        doc.addPage(page);
        PDPageContentStream cs = new PDPageContentStream(doc, page);
        cs.beginText();
        cs.setFont(PDType1Font.HELVETICA, 12);
        cs.newLineAtOffset(72, 700);
        cs.showText(body);
        cs.endText();
        cs.close();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        doc.save(bos);
        doc.close();
        return bos.toByteArray();
    }

    @Test
    public void extractFromStream_returnsPageText() throws Exception {
        byte[] pdf = onePagePdf("Hello PDF world");
        Application app = ApplicationProvider.getApplicationContext();
        PdfFileRepository repo = new PdfFileRepository(app);
        String text = repo.extractFromStream(new ByteArrayInputStream(pdf));
        assertTrue(text.contains("Hello PDF world"));
    }
}
