package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public class KittenModelRepositoryTest
{
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void emptyDecoderUrlReportsNotConfigured()
    {
        KittenModelRepository.State s = KittenModelRepository.notConfiguredState("");
        assertNotNull(s);
        assertEquals(KittenModelRepository.Status.ERROR, s.status);
        assertEquals(0, s.percent);
        assertEquals("Kitten decoder download is not configured yet", s.detail);
        assertEquals(null, KittenModelRepository.notConfiguredState("https://example.com/d.onnx"));
    }

    @Test
    public void completenessNeedsAllFilesAndVoicesDir() throws IOException
    {
        File dir = tmp.newFolder("kitten");
        assertFalse(KittenModelRepository.isComplete(dir));
        assertFalse(KittenModelRepository.isComplete(null));
        for (String n : new String[]{"config.json", "model-tq2_1.gguf", "decoder.onnx"})
        {
            Files.write(new File(dir, n).toPath(), new byte[]{1});
        }
        assertFalse(KittenModelRepository.isComplete(dir));   // no voices/
        File voices = new File(dir, "voices");
        assertTrue(voices.mkdir());
        assertFalse(KittenModelRepository.isComplete(dir));   // empty voices/
        Files.write(new File(voices, "Bella.json").toPath(), new byte[]{1});
        assertTrue(KittenModelRepository.isComplete(dir));
    }

    @Test
    public void downloadedVoicesJsonWithoutSplitResumesAtSplit() throws IOException
    {
        KittenModelRepository.ModelFile voices = null;
        for (KittenModelRepository.ModelFile f : KittenModelRepository.FILES)
        {
            if (f.fileName.equals("voices.json"))
            {
                voices = f;
            }
        }
        File dir = tmp.newFolder("k2");
        assertFalse(KittenModelRepository.isDownloadedUnsplit(dir, voices));
        File json = new File(dir, "voices.json");
        Files.write(json.toPath(), new byte[]{1});   // wrong size
        assertFalse(KittenModelRepository.isDownloadedUnsplit(dir, voices));
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(json, "rw"))
        {
            raf.setLength(voices.bytes);   // sparse file of the exact size
        }
        assertTrue(KittenModelRepository.isDownloadedUnsplit(dir, voices));
        File v = new File(dir, "voices");
        assertTrue(v.mkdir());
        Files.write(new File(v, "Bella.json").toPath(), new byte[]{1});
        assertFalse(KittenModelRepository.isDownloadedUnsplit(dir, voices));
    }
}
