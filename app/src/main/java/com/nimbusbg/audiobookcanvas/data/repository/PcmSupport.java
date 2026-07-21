package com.nimbusbg.audiobookcanvas.data.repository;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Shared PCM plumbing for the audio bake: synchronous {@link MediaCodec} decode of a
 * compressed source to interleaved 16-bit PCM, linear-interpolation sample-rate /
 * channel-layout conversion, and the canonical RIFF/WAVE header. Extracted from
 * {@code AmbienceRenderRepository} so {@code PageBakeRepository} reuses the exact same
 * code paths (the ambience render's output stays byte-identical).
 *
 * <p>{@link #convert} and {@link #wavHeader} are pure and JVM-unit-testable;
 * {@link #decode} needs a device/emulator codec.</p>
 */
final class PcmSupport {

    private static final String TAG = "PcmSupport";

    /** Timeout (µs) for each {@link MediaCodec} dequeue in the synchronous decode loop. */
    static final long CODEC_DEQUEUE_TIMEOUT_US = 10_000L;
    /** Abort a codec loop after this many consecutive no-progress passes (hung-codec guard). */
    static final int MAX_STALLED_PASSES = 1000;
    /** Size of the RIFF/WAVE header written ahead of the PCM data. */
    static final int WAV_HEADER_BYTES = 44;

    private PcmSupport() {
    }

    /** Decoded source audio: interleaved 16-bit samples plus the format they were decoded at. */
    static final class Pcm {

        final short[] samples; // interleaved
        final int sampleRate;
        final int channelCount;

        Pcm(short[] samples, int sampleRate, int channelCount) {
            this.samples = samples;
            this.sampleRate = sampleRate;
            this.channelCount = channelCount;
        }
    }

    /**
     * Synchronously decode the FIRST audio track of {@code source} to interleaved 16-bit
     * PCM via {@link MediaExtractor} + {@link MediaCodec}.
     *
     * <p>Sample rate and channel count are captured from the codec's OUTPUT format when
     * {@code INFO_OUTPUT_FORMAT_CHANGED} fires (it can differ from the container format).
     * Anything but 16-bit PCM output (e.g. {@code ENCODING_PCM_FLOAT}) is treated as a
     * failure — Android's mp3 decoders emit 16-bit PCM. Sources are short (a line clip or
     * a ≤ ~30 s ambience asset) so holding the decoded source in memory is a few MB and
     * fine.</p>
     *
     * @return the decoded PCM, or {@code null} on any failure or empty output (already logged).
     */
    static Pcm decode(File source) {
        if (source == null || !source.exists()) {
            Log.e(TAG, "decode: missing source file " + source);
            return null;
        }
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(source.getPath());

            int trackIndex = -1;
            MediaFormat trackFormat = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    trackIndex = i;
                    trackFormat = f;
                    break;
                }
            }
            if (trackIndex < 0 || trackFormat == null) {
                Log.e(TAG, "decode: no audio track in " + source);
                return null;
            }
            extractor.selectTrack(trackIndex);

            codec = MediaCodec.createDecoderByType(trackFormat.getString(MediaFormat.KEY_MIME));
            codec.configure(trackFormat, null, null, 0);
            codec.start();

            // Container values — overridden by the codec's OUTPUT format when it fires.
            int sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channelCount = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);

            ByteArrayOutputStream pcmBytes = new ByteArrayOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int stalledPasses = 0;

            while (!outputDone) {
                boolean progress = false;

                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(CODEC_DEQUEUE_TIMEOUT_US);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        int sampleSize = (inBuf == null) ? -1 : extractor.readSampleData(inBuf, 0);
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, sampleSize, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                        progress = true;
                    }
                }

                int outIndex = codec.dequeueOutputBuffer(info, CODEC_DEQUEUE_TIMEOUT_US);
                if (outIndex >= 0) {
                    if (info.size > 0) {
                        ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                        if (outBuf != null) {
                            outBuf.limit(info.offset + info.size);
                            outBuf.position(info.offset);
                            byte[] chunk = new byte[info.size];
                            outBuf.get(chunk);
                            pcmBytes.write(chunk, 0, chunk.length);
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                    progress = true;
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = codec.getOutputFormat();
                    sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channelCount = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            && outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                    != AudioFormat.ENCODING_PCM_16BIT) {
                        Log.e(TAG, "decode: decoder emitted non-16-bit PCM for " + source);
                        return null;
                    }
                    progress = true;
                }
                // else INFO_TRY_AGAIN_LATER (or legacy INFO_OUTPUT_BUFFERS_CHANGED): no output
                // this pass — fall through to the stall guard.

                if (progress) {
                    stalledPasses = 0;
                } else if (++stalledPasses > MAX_STALLED_PASSES) {
                    Log.e(TAG, "decode: codec made no progress for " + source + " — aborting");
                    return null;
                }
            }

            byte[] bytes = pcmBytes.toByteArray();
            if (bytes.length < 2 || sampleRate <= 0 || channelCount <= 0) {
                Log.e(TAG, "decode: empty or invalid PCM output for " + source);
                return null;
            }
            int sampleCount = bytes.length / 2;
            short[] samples = new short[sampleCount];
            ByteBuffer.wrap(bytes, 0, sampleCount * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                    .get(samples);
            return new Pcm(samples, sampleRate, channelCount);
        } catch (Exception ex) {
            Log.e(TAG, "decode: failed for " + source, ex);
            return null;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                    // Codec may already be in an error state — release regardless.
                }
                codec.release();
            }
            extractor.release();
        }
    }

    /**
     * Convert decoded PCM to {@code targetRate} Hz / {@code targetChannels} channels:
     * mono duplicates its sample to every output channel, matching channel counts pass
     * through per channel, any other layout is rejected. Resampling is linear — output
     * frame {@code i} reads source position {@code i * srcRate / targetRate},
     * interpolating between the floor/ceil source frames per channel, clamped at the last
     * frame. Already-target-format input passes through untouched (same array).
     *
     * @return the target-format PCM, or {@code null} when the source is unusable (logged).
     */
    static Pcm convert(Pcm src, int targetRate, int targetChannels, String sourceLabel) {
        if (src.channelCount != 1 && src.channelCount != targetChannels) {
            Log.e(TAG, "convert: unsupported channel count " + src.channelCount
                    + " for " + sourceLabel);
            return null;
        }
        int srcFrames = src.samples.length / src.channelCount;
        if (srcFrames <= 0) {
            Log.e(TAG, "convert: no complete frame in " + sourceLabel);
            return null;
        }
        if (src.sampleRate == targetRate && src.channelCount == targetChannels) {
            return src;
        }
        long outFramesLong = Math.max(1L,
                Math.round(srcFrames * (double) targetRate / src.sampleRate));
        if (outFramesLong > Integer.MAX_VALUE / targetChannels) {
            Log.e(TAG, "convert: source too long to convert: " + sourceLabel);
            return null;
        }
        int outFrames = (int) outFramesLong;
        short[] outSamples = new short[outFrames * targetChannels];
        for (int i = 0; i < outFrames; i++) {
            double pos = i * (double) src.sampleRate / targetRate;
            int i0 = (int) pos;
            if (i0 > srcFrames - 1) {
                i0 = srcFrames - 1; // the rounded output length may overshoot the tail slightly
            }
            int i1 = Math.min(i0 + 1, srcFrames - 1);
            double frac = pos - i0; // in [0, 1) whenever i1 > i0; irrelevant once clamped
            int b0 = i0 * src.channelCount;
            int b1 = i1 * src.channelCount;
            for (int c = 0; c < targetChannels; c++) {
                int sc = src.channelCount == 1 ? 0 : c;
                double s0 = src.samples[b0 + sc];
                double s1 = src.samples[b1 + sc];
                // Linear interpolation between two shorts stays within short range.
                outSamples[i * targetChannels + c] = (short) Math.round(s0 + (s1 - s0) * frac);
            }
        }
        return new Pcm(outSamples, targetRate, targetChannels);
    }

    /**
     * Standard 44-byte RIFF/WAVE header for 16-bit linear PCM, little-endian:
     * "RIFF", chunkSize = 36 + dataBytes, "WAVE", "fmt " 16 1 channels sampleRate
     * byteRate blockAlign 16, "data", dataBytes.
     */
    static byte[] wavHeader(int sampleRate, int channelCount, long dataBytes) {
        ByteBuffer header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        header.put(new byte[]{'R', 'I', 'F', 'F'});
        header.putInt((int) (36L + dataBytes));               // RIFF chunk size
        header.put(new byte[]{'W', 'A', 'V', 'E'});
        header.put(new byte[]{'f', 'm', 't', ' '});
        header.putInt(16);                                    // fmt sub-chunk size (PCM)
        header.putShort((short) 1);                           // audio format: linear PCM
        header.putShort((short) channelCount);
        header.putInt(sampleRate);
        header.putInt(sampleRate * channelCount * 2);         // byte rate
        header.putShort((short) (channelCount * 2));          // block align
        header.putShort((short) 16);                          // bits per sample
        header.put(new byte[]{'d', 'a', 't', 'a'});
        header.putInt((int) dataBytes);                       // data sub-chunk size
        return header.array();
    }
}
