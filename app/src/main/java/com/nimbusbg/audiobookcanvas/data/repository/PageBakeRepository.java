package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Bakes a block's final page audio in ONE streaming pass: each per-line narration clip is
 * decoded exactly once ({@link PcmSupport#decode}), converted to the target format
 * ({@value #TARGET_SAMPLE_RATE} Hz stereo, {@link PcmSupport#convert}), summed against the
 * page's pre-rendered ambience bus streamed off disk ({@link WavStreamReader} — narration
 * at FULL loudness, int-accumulate with saturation clipping), and fed straight into a
 * hardware AAC encoder + {@link MediaMuxer} writing the output page.
 *
 * <p>This replaces the old two-pass {@code android_audio_mixer} flow (sequential stitch to
 * an intermediate page, then a parallel re-decode + re-encode mix that also halved the
 * narration's amplitude). One decode per clip, one encode per page, no intermediate
 * page file, no attenuation. The page's length is exactly the narration's length — an
 * over-long ambience bus is truncated, a short one is padded with silence.</p>
 *
 * <p><b>Contract:</b> {@link #bakePage} is synchronous and blocking — the caller owns
 * threading (the bake runs on the DB write executor). It never throws: exactly one of
 * {@code onEnd}/{@code onError} fires per call, a partial output file is deleted on
 * failure, and the input clips are never modified (they are the synthesis cache).
 * Constructing the {@link MediaMuxer} TRUNCATES the output file, so an input at the
 * output's own path must be excluded first ({@link #excludeOutputFile}).</p>
 */
public class PageBakeRepository implements SceneAudioOrchestrator.PageBaker {

    private static final String TAG = "PageBakeRepository";

    /** Sample rate (Hz) of the baked page — must match the rendered ambience bus. */
    public static final int TARGET_SAMPLE_RATE = 44_100;
    /** Channel count of the baked page (stereo) — must match the rendered ambience bus. */
    public static final int TARGET_CHANNELS = 2;
    /** AAC bitrate of the baked page. */
    private static final int BIT_RATE = 128_000;
    /** Report progress at most once per this many queued frames (1 s of page audio). */
    private static final int PROGRESS_INTERVAL_FRAMES = TARGET_SAMPLE_RATE;

    @SuppressWarnings("unused") // kept for repository-constructor parity; no context use yet
    private final Context context;

    public PageBakeRepository(Application application) {
        this.context = application.getApplicationContext();
    }

    /**
     * The inputs that are safe to feed the bake: {@code inputFiles} minus any entry at
     * the output's own absolute path. Constructing the {@link MediaMuxer} on the output
     * path TRUNCATES that file before any input is read — so a stale copy of the output
     * matched into the input list (a re-bake into the same folder) would become an
     * unreadable zero-byte input AND destroy the previously-good page.
     * Pure {@code java.io} logic so JVM unit tests cover it.
     */
    public static List<File> excludeOutputFile(List<File> inputFiles, File outputFile) {
        List<File> safeInputs = new ArrayList<>();
        if (inputFiles == null) {
            return safeInputs;
        }
        String outputPath = outputFile.getAbsolutePath();
        for (File file : inputFiles) {
            if (file != null && !file.getAbsolutePath().equals(outputPath)) {
                safeInputs.add(file);
            }
        }
        return safeInputs;
    }

    /**
     * Total duration (µs) of the longest track in {@code file}, via {@link MediaExtractor}
     * (a header parse — no decode). Used for the per-line duration capture that drives
     * scene-aligned ambience timing, and for the bake's progress denominator. Returns 0
     * on failure / unknown duration.
     */
    public long getDurationUs(File file) {
        if (file == null || !file.exists()) {
            return 0L;
        }
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getPath());
            long max = 0L;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    max = Math.max(max, format.getLong(MediaFormat.KEY_DURATION));
                }
            }
            return max;
        } catch (IOException ex) {
            Log.e(TAG, "getDurationUs failed: " + ex.getMessage());
            return 0L;
        } finally {
            extractor.release();
        }
    }

    /** Saturate an int sample sum to the 16-bit range — never a wrapping short cast. */
    static short clampToPcm16(int v) {
        if (v > 32767) {
            return 32767;
        }
        if (v < -32768) {
            return -32768;
        }
        return (short) v;
    }

    /**
     * Bake the page: decode {@code lineClips} in order, mix the streamed {@code ambienceWav}
     * underneath (may be {@code null} → narration only; a malformed/mismatched ambience
     * file is skipped gracefully, never fatal), encode once to {@code outputFile}.
     *
     * <p>Synchronous — blocks the calling thread until done (see class contract). Exactly
     * one of {@code onEnd}/{@code onError} fires; {@code onProgress} reports the fraction
     * of estimated narration frames queued (estimate from container durations, clamped
     * below 1.0 until completion).</p>
     */
    public void bakePage(List<File> lineClips, File ambienceWav, File outputFile,
                         MixingProcessListener listener) {
        List<File> inputs = excludeOutputFile(lineClips, outputFile);
        if (lineClips != null && inputs.size() < lineClips.size()) {
            Log.w(TAG, "bakePage: dropped stale output file from inputs: " + outputFile.getPath());
        }
        if (inputs.isEmpty()) {
            // The MediaMuxer would truncate the output; bail before it exists.
            Log.e(TAG, "bakePage: no inputs to bake into " + outputFile.getPath());
            listener.onError("No audio inputs to bake");
            return;
        }

        String error;
        try {
            error = doBake(inputs, ambienceWav, outputFile, listener);
        } catch (Exception ex) {
            // Codec/muxer failures surface as unchecked exceptions too; this runs on the
            // shared databaseWriteExecutor — an escape kills the process, while swallowing
            // without a callback would hang the pipeline.
            Log.e(TAG, "bakePage: failed", ex);
            error = "Baking failed: " + ex.getMessage();
        }
        if (error == null) {
            listener.onProgress(1.0);
            listener.onEnd();
        } else {
            if (outputFile.exists() && !outputFile.delete()) {
                Log.w(TAG, "bakePage: could not delete partial output " + outputFile);
            }
            listener.onError(error);
        }
    }

    /**
     * The bake body: returns {@code null} on success or a user-facing error message.
     * All native resources are released here; the partial-output cleanup lives in
     * {@link #bakePage}.
     */
    private String doBake(List<File> inputs, File ambienceWav, File outputFile,
                          MixingProcessListener listener) {
        // Progress denominator: container-duration estimate of the whole page. Cheap
        // header parses; 0 (unknown) just disables progress reporting.
        long totalFramesEstimate = 0;
        for (File clip : inputs) {
            totalFramesEstimate += getDurationUs(clip) * TARGET_SAMPLE_RATE / 1_000_000L;
        }

        WavStreamReader ambience = openAmbience(ambienceWav);
        MediaCodec encoder = null;
        MuxerSink sink = null;
        try {
            MediaFormat format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, TARGET_SAMPLE_RATE, TARGET_CHANNELS);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            // NOTE: this truncates outputFile — inputs were sanitized above.
            MediaMuxer muxer = new MediaMuxer(outputFile.getPath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            sink = new MuxerSink(encoder, muxer);

            long framesQueued = 0;
            long lastReportedFrames = 0;
            short[] ambienceBuf = new short[0];
            int stalledPasses = 0;

            for (File clip : inputs) {
                PcmSupport.Pcm raw = PcmSupport.decode(clip);
                if (raw == null) {
                    return "Could not decode line clip " + clip.getName();
                }
                PcmSupport.Pcm pcm = PcmSupport.convert(
                        raw, TARGET_SAMPLE_RATE, TARGET_CHANNELS, clip.getName());
                if (pcm == null) {
                    return "Could not convert line clip " + clip.getName();
                }
                int totalSamples = (pcm.samples.length / TARGET_CHANNELS) * TARGET_CHANNELS;
                int offset = 0;
                while (offset < totalSamples) {
                    boolean progressed = false;
                    int inIndex = encoder.dequeueInputBuffer(PcmSupport.CODEC_DEQUEUE_TIMEOUT_US);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = encoder.getInputBuffer(inIndex);
                        if (inBuf == null) {
                            return "Encoder returned no input buffer";
                        }
                        inBuf.clear();
                        inBuf.order(ByteOrder.LITTLE_ENDIAN);
                        int capacitySamples =
                                (inBuf.capacity() / 2 / TARGET_CHANNELS) * TARGET_CHANNELS;
                        int n = Math.min(capacitySamples, totalSamples - offset);
                        int frames = n / TARGET_CHANNELS;

                        boolean mixAmbience = false;
                        if (ambience != null) {
                            if (ambienceBuf.length < n) {
                                ambienceBuf = new short[n];
                            }
                            int got = ambience.readFrames(ambienceBuf, frames);
                            // Exhausted/short bus → the tail pads with silence.
                            Arrays.fill(ambienceBuf, got * TARGET_CHANNELS, n, (short) 0);
                            mixAmbience = true;
                        }
                        for (int s = 0; s < n; s++) {
                            int v = pcm.samples[offset + s];
                            if (mixAmbience) {
                                v += ambienceBuf[s];
                            }
                            inBuf.putShort(clampToPcm16(v));
                        }
                        long ptsUs = framesQueued * 1_000_000L / TARGET_SAMPLE_RATE;
                        encoder.queueInputBuffer(inIndex, 0, n * 2, ptsUs, 0);
                        framesQueued += frames;
                        offset += n;
                        progressed = true;

                        if (totalFramesEstimate > 0
                                && framesQueued - lastReportedFrames >= PROGRESS_INTERVAL_FRAMES) {
                            lastReportedFrames = framesQueued;
                            listener.onProgress(Math.min(0.99,
                                    framesQueued / (double) totalFramesEstimate));
                        }
                    }
                    int drained = sink.drain();
                    if (drained < 0) {
                        return "Could not write encoded audio to " + outputFile.getName();
                    }
                    progressed |= drained > 0;

                    if (progressed) {
                        stalledPasses = 0;
                    } else if (++stalledPasses > PcmSupport.MAX_STALLED_PASSES) {
                        return "Audio encoder made no progress — aborting";
                    }
                }
            }

            // End of stream: queue the EOS input, then drain until the encoder echoes it.
            int stalledEosPasses = 0;
            while (true) {
                int inIndex = encoder.dequeueInputBuffer(PcmSupport.CODEC_DEQUEUE_TIMEOUT_US);
                if (inIndex >= 0) {
                    long ptsUs = framesQueued * 1_000_000L / TARGET_SAMPLE_RATE;
                    encoder.queueInputBuffer(inIndex, 0, 0, ptsUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    break;
                }
                int drained = sink.drain();
                if (drained < 0) {
                    return "Could not write encoded audio to " + outputFile.getName();
                }
                if (drained > 0) {
                    stalledEosPasses = 0;
                } else if (++stalledEosPasses > PcmSupport.MAX_STALLED_PASSES) {
                    return "Audio encoder made no progress at end of stream — aborting";
                }
            }
            stalledEosPasses = 0;
            while (!sink.eosSeen) {
                int drained = sink.drain();
                if (drained < 0) {
                    return "Could not write encoded audio to " + outputFile.getName();
                }
                if (drained > 0) {
                    stalledEosPasses = 0;
                } else if (++stalledEosPasses > PcmSupport.MAX_STALLED_PASSES) {
                    return "Audio encoder never signalled end of stream — aborting";
                }
            }
            if (!sink.finish()) {
                return "Could not finalize " + outputFile.getName();
            }
            Log.d(TAG, "bakePage: " + inputs.size() + " clip(s), " + framesQueued
                    + " frames -> " + outputFile.getName()
                    + (ambienceWav != null ? " (with ambience)" : " (narration only)"));
            return null;
        } catch (Exception ex) {
            Log.e(TAG, "bakePage: failed", ex);
            return "Baking failed: " + ex.getMessage();
        } finally {
            if (ambience != null) {
                try {
                    ambience.close();
                } catch (IOException ignored) {
                    // Read-only stream; nothing to recover.
                }
            }
            if (encoder != null) {
                try {
                    encoder.stop();
                } catch (Exception ignored) {
                    // Codec may already be in an error state — release regardless.
                }
                encoder.release();
            }
            if (sink != null) {
                sink.release();
            }
        }
    }

    /**
     * Open the pre-rendered ambience bus for streaming, or {@code null} when there is
     * none / it is unreadable / its format doesn't match the bake target. Never fatal:
     * the page then bakes narration-only (mirrors the render side, where a failed
     * ambience render also degrades to narration-only).
     */
    private WavStreamReader openAmbience(File ambienceWav) {
        if (ambienceWav == null) {
            return null;
        }
        try {
            WavStreamReader reader = WavStreamReader.open(ambienceWav);
            if (reader.getSampleRate() != TARGET_SAMPLE_RATE
                    || reader.getChannelCount() != TARGET_CHANNELS) {
                Log.e(TAG, "openAmbience: unexpected format " + reader.getChannelCount()
                        + " ch @ " + reader.getSampleRate() + " Hz — baking without ambience");
                reader.close();
                return null;
            }
            return reader;
        } catch (IOException ex) {
            Log.e(TAG, "openAmbience: unreadable ambience " + ambienceWav + " — baking without ambience: "
                    + ex.getMessage());
            return null;
        }
    }

    /**
     * Drains the encoder into the muxer. The muxer track is added (and the muxer started)
     * when the encoder announces its output format — guaranteed before the first encoded
     * buffer. {@code drain()} returns the number of buffers consumed this call, or -1 on
     * a write failure; {@link #eosSeen} flips when the encoder echoes the EOS flag.
     */
    private static final class MuxerSink {

        private final MediaCodec encoder;
        private final MediaMuxer muxer;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private int trackIndex = -1;
        private boolean muxerStarted;
        boolean eosSeen;

        MuxerSink(MediaCodec encoder, MediaMuxer muxer) {
            this.encoder = encoder;
            this.muxer = muxer;
        }

        int drain() {
            int consumed = 0;
            try {
                while (true) {
                    int outIndex = encoder.dequeueOutputBuffer(info, 0L);
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIndex = muxer.addTrack(encoder.getOutputFormat());
                        muxer.start();
                        muxerStarted = true;
                        consumed++;
                    } else if (outIndex >= 0) {
                        boolean isConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        if (!isConfig && info.size > 0) {
                            if (!muxerStarted) {
                                Log.e(TAG, "drain: encoded data before output format — dropping job");
                                return -1;
                            }
                            ByteBuffer outBuf = encoder.getOutputBuffer(outIndex);
                            if (outBuf == null) {
                                return -1;
                            }
                            muxer.writeSampleData(trackIndex, outBuf, info);
                        }
                        boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        encoder.releaseOutputBuffer(outIndex, false);
                        consumed++;
                        if (eos) {
                            eosSeen = true;
                            return consumed;
                        }
                    } else {
                        // INFO_TRY_AGAIN_LATER (or legacy buffers-changed): nothing pending.
                        return consumed;
                    }
                }
            } catch (Exception ex) {
                Log.e(TAG, "drain: failed", ex);
                return -1;
            }
        }

        /** Stop the muxer cleanly (finalizes the MP4 moov box). */
        boolean finish() {
            if (!muxerStarted) {
                Log.e(TAG, "finish: muxer never started — no encoded output?");
                return false;
            }
            try {
                muxer.stop();
                muxerStarted = false;
                return true;
            } catch (Exception ex) {
                Log.e(TAG, "finish: muxer stop failed", ex);
                return false;
            }
        }

        void release() {
            if (muxerStarted) {
                try {
                    muxer.stop();
                } catch (Exception ignored) {
                    // Failure path — the partial output is deleted by the caller anyway.
                }
            }
            try {
                muxer.release();
            } catch (Exception ex) {
                Log.w(TAG, "release: muxer release failed", ex);
            }
        }
    }
}
