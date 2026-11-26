package com.nimbusbg.audiobookcanvas.data.repository;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Writes neural-TTS output (normalized float samples) as a 16-bit linear-PCM mono WAV —
 * the format the page bake already consumes ({@link PcmSupport} decodes it via
 * MediaExtractor and resamples to {@link PageBakeRepository#TARGET_SAMPLE_RATE}).
 *
 * <p>The write is ATOMIC: bytes go to {@code <out>.tmp}, which is renamed onto {@code out}
 * only when complete. The per-line clip cache treats existence as validity, so a partial
 * file must never sit at the clip path; on failure the tmp file is deleted and nothing
 * appears at {@code out}.</p>
 */
public final class WavWriter
{
    private WavWriter()
    {
    }

    /**
     * @param samples    mono samples in [-1, 1]; out-of-range values are clamped
     * @param sampleRate the model's output rate (e.g. 44100 for Supertonic 3)
     */
    public static void writePcm16Mono(File out, float[] samples, int sampleRate) throws IOException
    {
        if (samples == null || samples.length == 0)
        {
            throw new IOException("no samples to write for " + out.getName());
        }
        if (sampleRate <= 0)
        {
            throw new IOException("invalid sample rate " + sampleRate + " for " + out.getName());
        }
        File tmp = new File(out.getPath() + ".tmp");
        boolean ok = false;
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp)))
        {
            os.write(PcmSupport.wavHeader(sampleRate, 1, samples.length * 2L));
            byte[] buf = new byte[8192];
            int n = 0;
            for (float f : samples)
            {
                float c = f > 1f ? 1f : (f < -1f ? -1f : f);
                short s = (short) Math.round(c * 32767f);
                buf[n++] = (byte) s;
                buf[n++] = (byte) (s >> 8);
                if (n == buf.length)
                {
                    os.write(buf, 0, n);
                    n = 0;
                }
            }
            os.write(buf, 0, n);
            ok = true;
        }
        finally
        {
            if (!ok)
            {
                tmp.delete();
            }
        }
        if (out.exists() && !out.delete())
        {
            tmp.delete();
            throw new IOException("could not replace " + out);
        }
        if (!tmp.renameTo(out))
        {
            tmp.delete();
            throw new IOException("could not rename " + tmp + " -> " + out);
        }
    }
}
