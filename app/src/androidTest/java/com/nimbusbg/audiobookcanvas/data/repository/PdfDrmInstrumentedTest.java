package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission;
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

@RunWith(AndroidJUnit4.class)
public class PdfDrmInstrumentedTest {

    @Before
    public void setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext());
    }

    private byte[] encryptedPdf() throws Exception {
        PDDocument doc = new PDDocument();
        doc.addPage(new PDPage());
        AccessPermission ap = new AccessPermission();
        StandardProtectionPolicy spp = new StandardProtectionPolicy("ownerpwd", "userpwd", ap);
        spp.setEncryptionKeyLength(128);
        doc.protect(spp);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        doc.save(bos);
        doc.close();
        return bos.toByteArray();
    }

    @Test
    public void encryptedPdf_throwsDrmProtected() throws Exception {
        PdfFileRepository repo = new PdfFileRepository(ApplicationProvider.getApplicationContext());
        try {
            repo.extractFromStream(new ByteArrayInputStream(encryptedPdf()));
            fail("expected DrmProtectedException");
        } catch (DrmProtectedException expected) {
            assertTrue(true);
        }
    }
}
