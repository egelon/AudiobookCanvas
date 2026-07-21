package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * {@link WavStreamReader} against WAVs in the exact canonical layout
 * {@link PcmSupport#wavHeader} produces (what the ambience render writes) — including
 * short reads at the end and rejection of anything else.
 */
public class WavStreamReaderTest
{
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** A canonical WAV holding the given interleaved 16-bit samples. */
    private File wav(int rate, int channels, short... samples) throws IOException
    {
        File f = tmp.newFile();
        try (FileOutputStream out = new FileOutputStream(f))
        {
            out.write(PcmSupport.wavHeader(rate, channels, samples.length * 2L));
            byte[] bytes = new byte[samples.length * 2];
            for (int i = 0; i < samples.length; i++)
            {
                bytes[i * 2] = (byte) (samples[i] & 0xFF);
                bytes[i * 2 + 1] = (byte) ((samples[i] >> 8) & 0xFF);
            }
            out.write(bytes);
        }
        return f;
    }

    @Test
    public void readsHeaderFormatAndSamplesInOrder() throws IOException
    {
        File f = wav(44_100, 2, (short) 1, (short) -2, (short) 3, (short) 4, (short) -32768, (short) 32767);
        try (WavStreamReader reader = WavStreamReader.open(f))
        {
            assertEquals(44_100, reader.getSampleRate());
            assertEquals(2, reader.getChannelCount());
            assertEquals(3, reader.getTotalFrames());

            short[] buf = new short[4];
            assertEquals(2, reader.readFrames(buf, 2));
            assertEquals(1, buf[0]);
            assertEquals(-2, buf[1]);
            assertEquals(3, buf[2]);
            assertEquals(4, buf[3]);

            assertEquals(1, reader.readFrames(buf, 2)); // only one frame left
            assertEquals(-32768, buf[0]);
            assertEquals(32767, buf[1]);

            assertEquals(0, reader.readFrames(buf, 2)); // exhausted
        }
    }

    @Test
    public void truncatedDataYieldsOnlyWholeFramesPresent() throws IOException
    {
        // Header declares 3 stereo frames but only 1.5 frames of bytes follow.
        File f = tmp.newFile();
        try (FileOutputStream out = new FileOutputStream(f))
        {
            out.write(PcmSupport.wavHeader(44_100, 2, 12));
            out.write(new byte[6]); // 1.5 frames
        }
        try (WavStreamReader reader = WavStreamReader.open(f))
        {
            short[] buf = new short[6];
            assertEquals(1, reader.readFrames(buf, 3));
        }
    }

    @Test
    public void rejectsNonWavContent() throws IOException
    {
        File f = tmp.newFile();
        try (FileOutputStream out = new FileOutputStream(f))
        {
            byte[] junk = new byte[64];
            junk[0] = 'M'; // not RIFF
            out.write(junk);
        }
        try
        {
            WavStreamReader.open(f).close();
            fail("expected IOException for non-WAV content");
        }
        catch (IOException expected)
        {
            // rejected as intended
        }
    }

    @Test
    public void rejectsTruncatedHeader() throws IOException
    {
        File f = tmp.newFile();
        try (FileOutputStream out = new FileOutputStream(f))
        {
            out.write(new byte[]{'R', 'I', 'F', 'F'});
        }
        try
        {
            WavStreamReader.open(f).close();
            fail("expected IOException for truncated header");
        }
        catch (IOException expected)
        {
            // rejected as intended
        }
    }

    @Test
    public void rejectsNonPcm16Format() throws IOException
    {
        // Hand-build a header declaring 8-bit samples.
        byte[] header = PcmSupport.wavHeader(44_100, 2, 8);
        header[34] = 8; // bits per sample
        File f = tmp.newFile();
        try (FileOutputStream out = new FileOutputStream(f))
        {
            out.write(header);
            out.write(new byte[8]);
        }
        try
        {
            WavStreamReader.open(f).close();
            fail("expected IOException for non-16-bit PCM");
        }
        catch (IOException expected)
        {
            // rejected as intended
        }
    }
}
