package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class EpubDrmTest {

    private static byte[] zip(String[][] entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        for (String[] e : entries) {
            zos.putNextEntry(new ZipEntry(e[0]));
            zos.write(e[1].getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        zos.close();
        return bos.toByteArray();
    }

    @Test
    public void encryptedEpub_throwsDrmProtected() throws Exception {
        byte[] epub = zip(new String[][]{
            {"mimetype", "application/epub+zip"},
            {"META-INF/encryption.xml", "<encryption/>"},
            {"OEBPS/ch01.xhtml", "<html><body><p>Locked.</p></body></html>"},
        });
        EpubFileRepository repo = new EpubFileRepository(ApplicationProvider.getApplicationContext());
        try {
            repo.extractFromStream(new ByteArrayInputStream(epub));
            fail("expected DrmProtectedException");
        } catch (DrmProtectedException expected) {
            assertTrue(true);
        }
    }
}
