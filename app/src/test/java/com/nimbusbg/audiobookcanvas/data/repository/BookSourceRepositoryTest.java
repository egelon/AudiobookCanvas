package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Pure-JVM unit tests for {@link BookSourceRepository#readSpan(File, long, long)}.
 * No Robolectric / Android — runs in {@code test/} without a device. Uses a real
 * temp file written with explicit UTF-8 bytes to exercise multibyte slicing.
 */
public class BookSourceRepositoryTest {

    // Mixed content: ASCII + 2-byte Cyrillic + 4-byte emoji.
    private static final String CONTENT = "Hello, Иван! 🔥 fin";

    private File writeTempBook() throws Exception {
        File f = File.createTempFile("booksource", ".txt");
        f.deleteOnExit();
        Files.write(f.toPath(), CONTENT.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    @Test
    public void readSpan_fullFile_roundTripsOriginal() throws Exception {
        File f = writeTempBook();
        long len = f.length();
        assertEquals(CONTENT, BookSourceRepository.readSpan(f, 0, len));
    }

    @Test
    public void readSpan_cyrillicWord_returnsExactWord() throws Exception {
        File f = writeTempBook();
        long start = "Hello, ".getBytes(StandardCharsets.UTF_8).length; // 7
        long end = start + "Иван".getBytes(StandardCharsets.UTF_8).length; // +8 = 15
        assertEquals("Иван", BookSourceRepository.readSpan(f, start, end));
    }

    @Test
    public void readSpan_emoji_returnsExactEmoji() throws Exception {
        File f = writeTempBook();
        long start = "Hello, Иван! ".getBytes(StandardCharsets.UTF_8).length; // 17
        long end = start + "🔥".getBytes(StandardCharsets.UTF_8).length; // +4 = 21
        assertEquals("🔥", BookSourceRepository.readSpan(f, start, end));
    }

    @Test
    public void readSpan_startGreaterThanEnd_throws() throws Exception {
        File f = writeTempBook();
        try {
            BookSourceRepository.readSpan(f, 5, 2);
            fail("expected IllegalArgumentException for start > end");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void readSpan_negativeStart_throws() throws Exception {
        File f = writeTempBook();
        try {
            BookSourceRepository.readSpan(f, -1, 5);
            fail("expected IllegalArgumentException for negative start");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    // A span past the end of the file is a damaged or truncated book copy, not a caller bug:
    // it is an IOException, so a caller that handles a failed read (a chunk fails and is
    // retried, then the run halts) handles it, instead of the app dying.
    @Test
    public void readSpan_endBeyondLength_isAnIoException() throws Exception {
        File f = writeTempBook();
        try {
            BookSourceRepository.readSpan(f, 0, f.length() + 1);
            fail("expected IOException for end > length");
        } catch (IllegalArgumentException wrong) {
            fail("end > length must be an IOException, not " + wrong);
        } catch (java.io.IOException expected) {
            // ok
        }
    }

    // The book copy is gone (on the phone: a run crashed at Start processing with
    // "Invalid byte span [6546, 7347) for file length 0").
    @Test
    public void readSpan_missingFile_isFileNotFound() throws Exception {
        File f = writeTempBook();
        long end = f.length();
        if (!f.delete()) {
            fail("could not delete the temp book");
        }
        try {
            BookSourceRepository.readSpan(f, 0, end);
            fail("expected FileNotFoundException for a missing book copy");
        } catch (IllegalArgumentException wrong) {
            fail("a missing file must be an IOException, not " + wrong);
        } catch (java.io.FileNotFoundException expected) {
            // ok
        }
    }
}
