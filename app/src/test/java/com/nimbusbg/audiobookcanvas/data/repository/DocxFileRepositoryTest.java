package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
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
public class DocxFileRepositoryTest {

    private static byte[] docx(String documentXml) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        zos.putNextEntry(new ZipEntry("word/document.xml"));
        zos.write(documentXml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
        zos.close();
        return bos.toByteArray();
    }

    @Test
    public void extractFromStream_readsParagraphRuns() throws Exception {
        String xml =
            "<?xml version=\"1.0\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body>" +
            "<w:p><w:r><w:t>Hello</w:t></w:r><w:r><w:t xml:space=\"preserve\"> world</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p>" +
            "</w:body></w:document>";
        DocxFileRepository repo = new DocxFileRepository(ApplicationProvider.getApplicationContext());
        String text = repo.extractFromStream(new ByteArrayInputStream(docx(xml)));
        assertTrue(text.contains("Hello world"));
        assertTrue(text.contains("Second paragraph"));
        assertEquals("Hello world\nSecond paragraph", text.trim());
    }
}
