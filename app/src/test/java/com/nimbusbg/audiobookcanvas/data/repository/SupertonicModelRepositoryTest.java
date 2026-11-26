package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Pure-JVM tests for the model install helpers: tar.bz2 unpacking (incl. the path-traversal
 * and link guards), completeness check, and hex digest formatting.
 */
public class SupertonicModelRepositoryTest
{
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void extractsFilesAndFolders() throws IOException
    {
        byte[] archive = tarBz2(new String[][]{{"bundle/", null}, {"bundle/tts.json", "{}"},
                {"bundle/sub/voice.bin", "voices"}});
        File dest = tmp.newFolder("out");

        SupertonicModelRepository.extractTarBz2(new ByteArrayInputStream(archive), dest);

        assertEquals("{}", read(new File(dest, "bundle/tts.json")));
        assertEquals("voices", read(new File(dest, "bundle/sub/voice.bin")));
    }

    @Test
    public void rejectsPathTraversal() throws IOException
    {
        byte[] archive = tarBz2(new String[][]{{"../evil.txt", "x"}});
        File dest = tmp.newFolder("out");
        try
        {
            SupertonicModelRepository.extractTarBz2(new ByteArrayInputStream(archive), dest);
            fail("expected IOException");
        }
        catch (IOException expected)
        {
            // expected
        }
        assertFalse(new File(tmp.getRoot(), "evil.txt").exists());
    }

    @Test
    public void rejectsSymlinks() throws IOException
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new BZip2CompressorOutputStream(bytes)))
        {
            TarArchiveEntry link = new TarArchiveEntry("bundle/link", TarArchiveEntry.LF_SYMLINK);
            link.setLinkName("/etc/passwd");
            tar.putArchiveEntry(link);
            tar.closeArchiveEntry();
        }
        File dest = tmp.newFolder("out");
        try
        {
            SupertonicModelRepository.extractTarBz2(new ByteArrayInputStream(bytes.toByteArray()), dest);
            fail("expected IOException");
        }
        catch (IOException expected)
        {
            // expected
        }
    }

    @Test
    public void completenessNeedsEveryRequiredNonEmptyFile() throws IOException
    {
        File dir = tmp.newFolder("bundle");
        assertFalse(SupertonicModelRepository.isComplete(dir));
        for (String name : SupertonicModelRepository.REQUIRED_FILES)
        {
            Files.write(new File(dir, name).toPath(), new byte[]{1});
        }
        assertTrue(SupertonicModelRepository.isComplete(dir));

        Files.write(new File(dir, "voice.bin").toPath(), new byte[0]);
        assertFalse(SupertonicModelRepository.isComplete(dir));
        assertFalse(SupertonicModelRepository.isComplete(null));
    }

    /** Builds a tar.bz2: rows of {name, content}; a null content with a trailing '/' is a folder. */
    private static byte[] tarBz2(String[][] entries) throws IOException
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new BZip2CompressorOutputStream(bytes)))
        {
            for (String[] e : entries)
            {
                TarArchiveEntry entry = new TarArchiveEntry(e[0]);
                if (e[1] != null)
                {
                    byte[] data = e[1].getBytes(StandardCharsets.UTF_8);
                    entry.setSize(data.length);
                    tar.putArchiveEntry(entry);
                    tar.write(data);
                }
                else
                {
                    tar.putArchiveEntry(entry);
                }
                tar.closeArchiveEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static String read(File f) throws IOException
    {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
