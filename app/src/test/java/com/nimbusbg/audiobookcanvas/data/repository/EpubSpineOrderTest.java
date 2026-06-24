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
public class EpubSpineOrderTest {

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

    /**
     * The spine lists chapter2 before chapter10, but lexical entry-name order would
     * place "chapter10.xhtml" before "chapter2.xhtml". Output must follow the spine.
     */
    @Test
    public void extractFromStream_followsSpineNotEntryName() throws Exception {
        String container =
            "<?xml version=\"1.0\"?>" +
            "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
            "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" " +
            "media-type=\"application/oebps-package+xml\"/></rootfiles></container>";
        String opf =
            "<?xml version=\"1.0\"?>" +
            "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">" +
            "<manifest>" +
            "<item id=\"c2\" href=\"chapter2.xhtml\" media-type=\"application/xhtml+xml\"/>" +
            "<item id=\"c10\" href=\"chapter10.xhtml\" media-type=\"application/xhtml+xml\"/>" +
            "</manifest>" +
            "<spine><itemref idref=\"c2\"/><itemref idref=\"c10\"/></spine>" +
            "</package>";

        byte[] epub = zip(new String[][]{
            {"mimetype", "application/epub+zip"},
            {"META-INF/container.xml", container},
            {"OEBPS/content.opf", opf},
            {"OEBPS/chapter10.xhtml", "<html><body><p>Tenth chapter.</p></body></html>"},
            {"OEBPS/chapter2.xhtml", "<html><body><p>Second chapter.</p></body></html>"},
        });

        EpubFileRepository repo = new EpubFileRepository(ApplicationProvider.getApplicationContext());
        String text = repo.extractFromStream(new ByteArrayInputStream(epub));

        assertTrue(text.contains("Second chapter."));
        assertTrue(text.contains("Tenth chapter."));
        assertTrue("spine order (chapter2 before chapter10) must win over entry name",
                text.indexOf("Second chapter.") < text.indexOf("Tenth chapter."));
    }
}
