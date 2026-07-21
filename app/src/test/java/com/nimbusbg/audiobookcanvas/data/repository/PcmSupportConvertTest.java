package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * {@link PcmSupport#convert} (the narration/ambience resample + upmix shared by the
 * ambience render and the page bake) and {@link PcmSupport#wavHeader}. Robolectric only
 * for {@code android.util.Log} on the rejection paths.
 */
@RunWith(RobolectricTestRunner.class)
public class PcmSupportConvertTest
{
    private static PcmSupport.Pcm pcm(int rate, int channels, short... samples)
    {
        return new PcmSupport.Pcm(samples, rate, channels);
    }

    @Test
    public void targetFormatInputPassesThroughUntouched()
    {
        PcmSupport.Pcm src = pcm(44_100, 2, (short) 1, (short) 2, (short) 3, (short) 4);
        PcmSupport.Pcm out = PcmSupport.convert(src, 44_100, 2, "test");
        assertSame(src, out);
    }

    @Test
    public void monoUpmixDuplicatesEachSampleToBothChannels()
    {
        PcmSupport.Pcm src = pcm(44_100, 1, (short) 10, (short) -20, (short) 30);
        PcmSupport.Pcm out = PcmSupport.convert(src, 44_100, 2, "test");
        assertEquals(2, out.channelCount);
        assertEquals(44_100, out.sampleRate);
        assertArrayEquals(new short[]{10, 10, -20, -20, 30, 30}, out.samples);
    }

    @Test
    public void exactDoublingInterpolatesMidpoints()
    {
        // 22050 -> 44100: even output frames hit source frames, odd ones the midpoint.
        PcmSupport.Pcm src = pcm(22_050, 1, (short) 0, (short) 100, (short) 200);
        PcmSupport.Pcm out = PcmSupport.convert(src, 44_100, 2, "test");
        assertEquals(6, out.samples.length / 2);
        // Frame 0 = src[0], frame 1 = midpoint(src[0], src[1]), frame 2 = src[1], ...
        assertArrayEquals(new short[]{0, 0, 50, 50, 100, 100, 150, 150, 200, 200, 200, 200},
                out.samples);
    }

    @Test
    public void upsampleProducesProportionalLength()
    {
        // 24k mono -> 44.1k stereo, the OpenAI-TTS narration case.
        short[] samples = new short[24_000]; // 1 second
        PcmSupport.Pcm out = PcmSupport.convert(pcm(24_000, 1, samples), 44_100, 2, "test");
        assertEquals(44_100, out.samples.length / 2);
        assertEquals(44_100, out.sampleRate);
        assertEquals(2, out.channelCount);
    }

    @Test
    public void downsampleProducesProportionalLength()
    {
        short[] samples = new short[44_100 * 2]; // 1 second stereo
        PcmSupport.Pcm out = PcmSupport.convert(pcm(44_100, 2, samples), 22_050, 2, "test");
        assertEquals(22_050, out.samples.length / 2);
    }

    @Test
    public void rejectsUnsupportedChannelCount()
    {
        PcmSupport.Pcm src = pcm(44_100, 6, new short[12]); // 5.1 — not narration/ambience
        assertNull(PcmSupport.convert(src, 44_100, 2, "test"));
    }

    @Test
    public void rejectsInputWithNoCompleteFrame()
    {
        PcmSupport.Pcm src = pcm(44_100, 2, (short) 1); // half a stereo frame
        assertNull(PcmSupport.convert(src, 44_100, 2, "test"));
    }

    @Test
    public void wavHeaderMatchesCanonicalLayout()
    {
        byte[] h = PcmSupport.wavHeader(44_100, 2, 1_000);
        assertEquals(44, h.length);
        assertEquals('R', h[0]);
        assertEquals('W', h[8]);
        assertEquals('f', h[12]);
        assertEquals('d', h[36]);
        // fmt: PCM (1), 2 channels, 44100 Hz, 16 bits.
        assertEquals(1, le16(h, 20));
        assertEquals(2, le16(h, 22));
        assertEquals(44_100, le32(h, 24));
        assertEquals(16, le16(h, 34));
        // block align = channels * 2; byte rate = rate * block align; data size.
        assertEquals(4, le16(h, 32));
        assertEquals(44_100 * 4, le32(h, 28));
        assertEquals(1_000, le32(h, 40));
        assertEquals(36 + 1_000, le32(h, 4));
    }

    private static int le16(byte[] b, int off)
    {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int off)
    {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }
}
