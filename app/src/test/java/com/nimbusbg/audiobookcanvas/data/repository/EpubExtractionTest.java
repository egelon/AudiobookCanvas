package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;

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
public class EpubExtractionTest {

    static byte[] zip(String[][] entries) throws Exception {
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
    public void extractFromStream_concatenatesXhtmlText() throws Exception {
        byte[] epub = zip(new String[][]{
            {"mimetype", "application/epub+zip"},
            {"OEBPS/ch01.xhtml", "<html><body><h1>Title</h1><p>Hello world.</p></body></html>"},
            {"OEBPS/ch02.xhtml", "<html><body><p>Second chapter here.</p></body></html>"},
        });
        EpubFileRepository repo = new EpubFileRepository(ApplicationProvider.getApplicationContext());
        String text = repo.extractFromStream(new ByteArrayInputStream(epub));
        assertTrue(text.contains("Hello world."));
        assertTrue(text.contains("Second chapter here."));
        assertTrue(text.indexOf("Hello world.") < text.indexOf("Second chapter here."));
    }
}
