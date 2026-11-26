package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * Pure-JVM tests for {@link WavWriter}: header layout, float→int16 conversion/clamping,
 * and the atomic tmp-then-rename contract the existence==validity clip cache relies on.
 */
public class WavWriterTest
{
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void writesMono16BitHeaderAndLittleEndianSamples() throws IOException
    {
        File out = new File(tmp.getRoot(), "clip.wav");
        WavWriter.writePcm16Mono(out, new float[]{0f, 1f, -1f, 0.5f}, 44_100);

        byte[] bytes = Files.readAllBytes(out.toPath());
        assertEquals(44 + 4 * 2, bytes.length);
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("RIFF", new String(bytes, 0, 4));
        assertEquals(36 + 8, b.getInt(4));
        assertEquals("WAVE", new String(bytes, 8, 4));
        assertEquals(1, b.getShort(20));        // linear PCM
        assertEquals(1, b.getShort(22));        // mono
        assertEquals(44_100, b.getInt(24));
        assertEquals(44_100 * 2, b.getInt(28)); // byte rate
        assertEquals(16, b.getShort(34));       // bits per sample
        assertEquals("data", new String(bytes, 36, 4));
        assertEquals(8, b.getInt(40));

        assertEquals(0, b.getShort(44));
        assertEquals(32767, b.getShort(46));
        assertEquals(-32767, b.getShort(48));
        assertEquals(16384, b.getShort(50));    // round(0.5 * 32767)
    }

    @Test
    public void clampsOutOfRangeSamples() throws IOException
    {
        File out = new File(tmp.getRoot(), "clip.wav");
        WavWriter.writePcm16Mono(out, new float[]{3.5f, -9f}, 24_000);

        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(out.toPath())).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(32767, b.getShort(44));
        assertEquals(-32767, b.getShort(46));
        assertEquals(24_000, b.getInt(24));
    }

    @Test
    public void replacesExistingFileAndLeavesNoTmp() throws IOException
    {
        File out = new File(tmp.getRoot(), "clip.wav");
        Files.write(out.toPath(), new byte[]{1, 2, 3});

        WavWriter.writePcm16Mono(out, new float[]{0f}, 44_100);

        assertEquals(46, out.length());
        assertFalse(new File(out.getPath() + ".tmp").exists());
    }

    @Test
    public void emptySamplesThrowAndCreateNothing()
    {
        File out = new File(tmp.getRoot(), "clip.wav");
        try
        {
            WavWriter.writePcm16Mono(out, new float[0], 44_100);
            fail("expected IOException");
        }
        catch (IOException expected)
        {
            // An empty result (e.g. unsupported language) must never become a cached clip.
        }
        assertFalse(out.exists());
        assertFalse(new File(out.getPath() + ".tmp").exists());
    }

    @Test
    public void unwritableTargetThrowsAndCreatesNothing() throws IOException
    {
        File dir = tmp.newFolder("missing");
        File out = new File(dir, "sub/clip.wav");   // parent does not exist → tmp open fails
        try
        {
            WavWriter.writePcm16Mono(out, new float[]{0.1f}, 44_100);
            fail("expected IOException");
        }
        catch (IOException expected)
        {
            // expected
        }
        assertFalse(out.exists());
        assertTrue(dir.isDirectory());
        assertArrayEquals(new String[0], dir.list());
    }
}
