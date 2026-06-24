package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class DocumentImportRepositoryTest {

    private DocumentImportRepository repo;

    @Before
    public void setUp() {
        repo = new DocumentImportRepository(ApplicationProvider.getApplicationContext());
    }

    @Test
    public void extractorFor_selectsByMimeType() {
        assertTrue(repo.extractorFor("text/plain", "book.txt") instanceof TxtFileRepository);
        assertTrue(repo.extractorFor("application/pdf", "book.pdf") instanceof PdfFileRepository);
        assertTrue(repo.extractorFor("application/epub+zip", "book.epub") instanceof EpubFileRepository);
        assertTrue(repo.extractorFor(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "book.docx")
            instanceof DocxFileRepository);
    }

    @Test
    public void extractorFor_fallsBackToExtension_whenMimeGeneric() {
        assertTrue(repo.extractorFor("application/octet-stream", "book.epub") instanceof EpubFileRepository);
        assertTrue(repo.extractorFor(null, "BOOK.PDF") instanceof PdfFileRepository);
    }

    @Test
    public void extractorFor_unsupported_returnsNull() {
        assertNull(repo.extractorFor("application/x-mobipocket-ebook", "book.mobi"));
        assertNull(repo.extractorFor("application/msword", "book.doc"));
    }
}
