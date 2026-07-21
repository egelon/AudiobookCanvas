package com.nimbusbg.audiobookcanvas.data.repository;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * Sequential reader for the canonical 44-byte-header 16-bit PCM WAV that
 * {@link PcmSupport#wavHeader} describes and {@code AmbienceRenderRepository} writes —
 * the page's pre-rendered ambience bus. {@code PageBakeRepository} streams it forward in
 * lock-step with the narration frames instead of ever holding the page-length PCM in
 * memory.
 *
 * <p>Deliberately strict: this parses exactly the fixed header layout our own renderer
 * produces (RIFF/WAVE, 16-byte PCM {@code fmt } chunk, {@code data} chunk at offset 36).
 * Arbitrary third-party WAVs (extra chunks, float PCM, …) are rejected with an
 * {@link IOException} — the caller then bakes without ambience rather than misreading
 * samples as audio.</p>
 *
 * <p>Pure {@code java.io}, so JVM unit tests cover it.</p>
 */
final class WavStreamReader implements Closeable {

    private final DataInputStream in;
    private final int sampleRate;
    private final int channelCount;
    private final long totalFrames;
    private long framesRead;
    private byte[] byteBuf = new byte[0];

    private WavStreamReader(DataInputStream in, int sampleRate, int channelCount, long totalFrames) {
        this.in = in;
        this.sampleRate = sampleRate;
        this.channelCount = channelCount;
        this.totalFrames = totalFrames;
    }

    /**
     * Open {@code wavFile} and validate its header against the canonical layout.
     *
     * @throws IOException when the file is missing, truncated, or not a 16-bit linear-PCM
     *                     WAV in the exact canonical layout.
     */
    static WavStreamReader open(File wavFile) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(wavFile)));
        boolean ok = false;
        try {
            byte[] header = new byte[PcmSupport.WAV_HEADER_BYTES];
            in.readFully(header);

            expectTag(header, 0, "RIFF");
            expectTag(header, 8, "WAVE");
            expectTag(header, 12, "fmt ");
            if (readLeInt(header, 16) != 16 || readLeShort(header, 20) != 1) {
                throw new IOException("not a plain 16-byte PCM fmt chunk: " + wavFile);
            }
            int channels = readLeShort(header, 22);
            int rate = readLeInt(header, 24);
            int bitsPerSample = readLeShort(header, 34);
            if (channels <= 0 || rate <= 0 || bitsPerSample != 16) {
                throw new IOException("unsupported PCM format (" + channels + " ch, " + rate
                        + " Hz, " + bitsPerSample + " bit): " + wavFile);
            }
            expectTag(header, 36, "data");
            long dataBytes = readLeInt(header, 40) & 0xFFFFFFFFL;
            long frames = dataBytes / (channels * 2L);

            WavStreamReader reader = new WavStreamReader(in, rate, channels, frames);
            ok = true;
            return reader;
        } finally {
            if (!ok) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // The original failure is what matters.
                }
            }
        }
    }

    int getSampleRate() {
        return sampleRate;
    }

    int getChannelCount() {
        return channelCount;
    }

    long getTotalFrames() {
        return totalFrames;
    }

    /**
     * Read up to {@code frames} whole frames of little-endian 16-bit samples into the
     * front of {@code dst} (interleaved, so {@code frames * channelCount} shorts).
     * Returns the number of frames actually read — short at the declared data length or
     * on physical EOF, {@code 0} once exhausted. Never throws past a clean EOF: a
     * truncated file just yields fewer frames (the caller pads with silence).
     */
    int readFrames(short[] dst, int frames) throws IOException {
        long remaining = totalFrames - framesRead;
        int want = (int) Math.min(frames, Math.max(0, remaining));
        if (want <= 0) {
            return 0;
        }
        int wantBytes = want * channelCount * 2;
        if (byteBuf.length < wantBytes) {
            byteBuf = new byte[wantBytes];
        }
        int read = 0;
        try {
            while (read < wantBytes) {
                int n = in.read(byteBuf, read, wantBytes - read);
                if (n < 0) {
                    break; // physically truncated — return the whole frames we did get
                }
                read += n;
            }
        } catch (EOFException ignored) {
            // Treat like a short read.
        }
        int gotFrames = read / (channelCount * 2);
        int gotSamples = gotFrames * channelCount;
        for (int s = 0; s < gotSamples; s++) {
            dst[s] = (short) ((byteBuf[s * 2] & 0xFF) | (byteBuf[s * 2 + 1] << 8));
        }
        framesRead += gotFrames;
        return gotFrames;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }

    private static void expectTag(byte[] header, int offset, String tag) throws IOException {
        for (int i = 0; i < tag.length(); i++) {
            if (header[offset + i] != (byte) tag.charAt(i)) {
                throw new IOException("missing '" + tag + "' tag at offset " + offset);
            }
        }
    }

    private static int readLeShort(byte[] b, int offset) {
        return (b[offset] & 0xFF) | ((b[offset + 1] & 0xFF) << 8);
    }

    private static int readLeInt(byte[] b, int offset) {
        return (b[offset] & 0xFF) | ((b[offset + 1] & 0xFF) << 8)
                | ((b[offset + 2] & 0xFF) << 16) | ((b[offset + 3] & 0xFF) << 24);
    }
}
