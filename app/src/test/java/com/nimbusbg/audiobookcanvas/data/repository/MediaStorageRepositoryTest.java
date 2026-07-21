package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-JVM tests for {@link MediaStorageRepository#filterAndSortLineClips} — the strict
 * per-line clip matcher behind {@code getMatchingFilesForId}.
 *
 * <p>The matcher must select EXACTLY the canonical {@code textBlock_&lt;id&gt;_Line_&lt;n&gt;.mp3}
 * clips of one block, ordered by line index: the old digit-containment match pulled a
 * stale stitched page and other blocks' clips into a re-bake's stitch (see the
 * audio-pipeline gotcha list), silently corrupting the page audio.</p>
 */
public class MediaStorageRepositoryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file(String name) throws IOException {
        return tmp.newFile(name);
    }

    private static List<String> names(List<File> files) {
        List<String> out = new ArrayList<>();
        for (File f : files) {
            out.add(f.getName());
        }
        return out;
    }

    /** The re-bake corruption case: a stale stitched page in the same folder must not match. */
    @Test
    public void stalePageInFolder_isExcludedFromTheStitchSet() throws IOException {
        file("textBlock_3_Line_0.mp3");
        file("textBlock_3_Line_2.mp3");
        file("textBlock_3_Line_1.mp3");
        // Stale intermediate page from a previous bake of this very block (project 7,
        // chunk index 3) — its name contains the digits "3" and previously matched.
        file("7_textBlock_3.mp3");
        // And a soundscaped variant, also containing "3".
        file("7_textBlock_3_bgAudio.mp3");

        List<File> matched = MediaStorageRepository.filterAndSortLineClips(
                tmp.getRoot().listFiles(), 3, ".mp3");

        assertEquals(
                List.of("textBlock_3_Line_0.mp3", "textBlock_3_Line_1.mp3", "textBlock_3_Line_2.mp3"),
                names(matched));
    }

    /** Prefix-id collision: block 3 must not swallow block 13's or 31's clips. */
    @Test
    public void prefixIdCollision_onlyTheExactBlockMatches() throws IOException {
        file("textBlock_3_Line_0.mp3");
        file("textBlock_3_Line_10.mp3");
        file("textBlock_13_Line_2.mp3");  // contains "3"
        file("textBlock_31_Line_0.mp3");  // starts with "textBlock_3"
        file("textBlock_303_Line_1.mp3"); // contains "3" twice

        List<File> matched = MediaStorageRepository.filterAndSortLineClips(
                tmp.getRoot().listFiles(), 3, ".mp3");

        assertEquals(
                List.of("textBlock_3_Line_0.mp3", "textBlock_3_Line_10.mp3"),
                names(matched));
    }

    /** Ordering is by the PARSED line index (numeric), not lexicographic or digit-concatenation. */
    @Test
    public void ordering_isNumericByLineIndex() throws IOException {
        file("textBlock_12_Line_10.mp3");
        file("textBlock_12_Line_2.mp3");
        file("textBlock_12_Line_1.mp3");
        file("textBlock_12_Line_100.mp3");

        List<File> matched = MediaStorageRepository.filterAndSortLineClips(
                tmp.getRoot().listFiles(), 12, ".mp3");

        assertEquals(
                List.of("textBlock_12_Line_1.mp3", "textBlock_12_Line_2.mp3",
                        "textBlock_12_Line_10.mp3", "textBlock_12_Line_100.mp3"),
                names(matched));
    }

    /** The fileType extension filter still applies. */
    @Test
    public void wrongExtension_isExcluded() throws IOException {
        file("textBlock_3_Line_0.mp3");
        file("textBlock_3_Line_1.wav");

        List<File> matched = MediaStorageRepository.filterAndSortLineClips(
                tmp.getRoot().listFiles(), 3, ".mp3");

        assertEquals(List.of("textBlock_3_Line_0.mp3"), names(matched));
    }

    /** The encoder's error filename (_Line_-1) must never be stitched. */
    @Test
    public void errorLineFilename_isExcluded() throws IOException {
        file("textBlock_3_Line_0.mp3");
        file("textBlock_3_Line_-1.mp3");

        List<File> matched = MediaStorageRepository.filterAndSortLineClips(
                tmp.getRoot().listFiles(), 3, ".mp3");

        assertEquals(List.of("textBlock_3_Line_0.mp3"), names(matched));
    }

    /** A directory named like a clip is not a file and must be skipped. */
    @Test
    public void directoryNamedLikeAClip_isExcluded() throws IOException {
        file("textBlock_3_Line_0.mp3");
        tmp.newFolder("textBlock_3_Line_1.mp3");

        List<File> matched = MediaStorageRepository.filterAndSortLineClips(
                tmp.getRoot().listFiles(), 3, ".mp3");

        assertEquals(List.of("textBlock_3_Line_0.mp3"), names(matched));
    }

    /** A null listing (unreadable folder) yields an empty list, never a crash. */
    @Test
    public void nullListing_yieldsEmptyList() {
        assertTrue(MediaStorageRepository.filterAndSortLineClips(null, 3, ".mp3").isEmpty());
    }
}
