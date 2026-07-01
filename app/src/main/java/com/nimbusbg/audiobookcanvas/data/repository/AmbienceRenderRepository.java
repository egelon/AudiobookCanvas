package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.analysis.BedSegmentPlanner;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Composes a page's WHOLE ambience bus — every planned bed segment
 * ({@link BedSegmentPlanner.BedSegment}) plus every scheduled one-shot firing
 * ({@link SoundscapeInput} with role {@code "ONESHOT"}) — into ONE exact-page-length
 * 16-bit PCM WAV that {@code AudioMixingRepository.mixSoundscape} mixes with the narration.
 *
 * <p><b>Why one pre-mixed track:</b> the bundled {@code zeroonezero.android.audio_mixer}
 * library divides EVERY sample by the TOTAL number of inputs, and it casts each input's
 * volume-scaled sample to {@code short} BEFORE that division (so per-input volume must stay
 * &le; 1.0 or the cast wraps). Feeding it narration + N ambience inputs therefore plays the
 * narration at 1/N of its level — inaudible on dense pages and inconsistent from block to
 * block as N changes. The fix lives at this altitude: bake placement, loop-fill, gain
 * envelopes, one-shot scheduling and PROPER CLIPPING (accumulate in {@code int}, clamp to
 * the 16-bit range — never a wrapping {@code short} cast) into a single ambience WAV here,
 * so the mixer always mixes exactly 2 inputs (narration + ambience track) — constant
 * loudness, identical to the legacy two-input background-music behavior.</p>
 *
 * <p>Rendering is fully deterministic — the same plan always yields a byte-identical WAV
 * (no clocks, no randomness), and the output name is derived from the page duration, so a
 * re-bake overwrites its previous render instead of accumulating files.</p>
 *
 * <p>Everything here is synchronous and blocking; the caller owns threading (the soundscape
 * bake already runs on the DB write executor). No Room/DB access happens in this class.</p>
 */
public class AmbienceRenderRepository {

    private static final String TAG = "AmbienceRender";

    /** Timeout (µs) for each {@link MediaCodec} dequeue in the synchronous decode loop. */
    private static final long CODEC_DEQUEUE_TIMEOUT_US = 10_000L;
    /** Abort a decode after this many consecutive no-progress codec passes (hung-codec guard). */
    private static final int MAX_STALLED_PASSES = 1000;
    /** Sample rate (Hz) of the composed ambience track. */
    private static final int TARGET_SAMPLE_RATE = 44_100;
    /** Channel count of the composed ambience track (stereo). */
    private static final int TARGET_CHANNELS = 2;
    /** Frames per composition chunk (128 KiB of output bytes, 256 KiB of int accumulator). */
    private static final int FRAMES_PER_CHUNK = 32_768;
    /** Size of the RIFF/WAVE header written ahead of the PCM data. */
    private static final int WAV_HEADER_BYTES = 44;
    /** RIFF sizes are unsigned 32-bit — a single WAV cannot describe more data than this. */
    private static final long MAX_WAV_DATA_BYTES = 0xFFFFFFFFL - 36L;

    private final Context appContext;

    public AmbienceRenderRepository(Application application) {
        this.appContext = application.getApplicationContext();
    }

    /**
     * Compose the page's whole ambience bus into one WAV: every planned bed segment
     * (placed at its absolute {@code startUs}, loop-filled to its exact duration, its
     * piecewise-linear gain envelope baked into the samples) plus every scheduled
     * one-shot firing (played ONCE per firing time at {@code volume/100}, truncated at
     * page end), summed per sample in {@code int} and saturated to the 16-bit range,
     * streamed out as a {@value #TARGET_SAMPLE_RATE} Hz stereo PCM WAV of EXACTLY the
     * page length (silence wherever nothing plays).
     *
     * <p>Returns the rendered file, or {@code null} when there is nothing audible to
     * render or rendering failed — the caller then mixes narration only. No file is
     * created in the nothing-to-render case; a partial file is deleted on failure.
     * Unusable segments, one-shot inputs and firings are logged and skipped; this
     * method never throws.</p>
     *
     * <p>Deterministic: the output is {@code "ambience_" + pageDurationUs + ".wav"}
     * inside {@code workDir} (a stale file of that name is deleted first), and the same
     * inputs always yield a byte-identical WAV. Blocking; the caller owns threading
     * (the bake runs on the DB executor).</p>
     */
    public File renderAmbienceTrack(List<BedSegmentPlanner.BedSegment> segments,
                                    List<SoundscapeInput> oneshots,
                                    long pageDurationUs, File workDir) {
        final long totalFrames = pageDurationUs * TARGET_SAMPLE_RATE / 1_000_000L;
        if (totalFrames <= 0) {
            Log.e(TAG, "renderAmbienceTrack: non-positive page duration ("
                    + pageDurationUs + " µs) — no ambience");
            return null;
        }
        final long dataBytes = totalFrames * TARGET_CHANNELS * 2L;
        if (dataBytes > MAX_WAV_DATA_BYTES) {
            Log.e(TAG, "renderAmbienceTrack: page too long for a RIFF WAV (" + dataBytes
                    + " bytes) — no ambience");
            return null;
        }
        if (workDir == null) {
            Log.e(TAG, "renderAmbienceTrack: null workDir — no ambience");
            return null;
        }

        // Decode + convert each DISTINCT source path exactly once; a failed source is
        // remembered as null so it is not re-attempted per user.
        Map<String, Pcm> sources = new HashMap<>();
        List<BedEntry> beds = planBeds(segments, totalFrames, sources);
        List<ShotEntry> shots = planShots(oneshots, totalFrames, sources);
        if (beds.isEmpty() && shots.isEmpty()) {
            // Nothing audible — per contract, create no file; the caller mixes narration only.
            Log.d(TAG, "renderAmbienceTrack: no renderable contributions — no ambience");
            return null;
        }

        if (!workDir.exists() && !workDir.mkdirs() && !workDir.exists()) {
            Log.e(TAG, "renderAmbienceTrack: could not create work dir " + workDir);
            return null;
        }
        // Deterministic name: a re-bake of the same page hits the same file, so stale
        // renders never pile up in workDir.
        File out = new File(workDir, "ambience_" + pageDurationUs + ".wav");
        if (out.exists() && !out.delete()) {
            // Stale render we could not remove — the FileOutputStream below truncates
            // on open, so this is only worth a warning.
            Log.w(TAG, "renderAmbienceTrack: could not delete stale render " + out + " — overwriting");
        }
        if (!composeTrack(beds, shots, totalFrames, dataBytes, out)) {
            return null;
        }
        Log.d(TAG, "renderAmbienceTrack: " + beds.size() + " bed segment(s) + " + shots.size()
                + " one-shot firing(s) -> " + out.getName());
        return out;
    }

    /**
     * Precompute the page-frame placement of every renderable bed segment: start frame from
     * the segment's absolute {@code startUs}, exclusive end frame from its duration clipped
     * to the page, the shared target-format source, and ONE {@link EnvelopeCursor} kept for
     * the segment across the whole composition pass (frames are visited in global order, so
     * per-segment envelope queries stay monotone). Unusable segments are logged and skipped.
     */
    private List<BedEntry> planBeds(List<BedSegmentPlanner.BedSegment> segments,
                                    long totalFrames, Map<String, Pcm> sources) {
        List<BedEntry> beds = new ArrayList<>();
        if (segments == null) {
            return beds;
        }
        for (int i = 0; i < segments.size(); i++) {
            BedSegmentPlanner.BedSegment seg = segments.get(i);
            try {
                if (seg == null || seg.getSourceFilePath() == null) {
                    Log.e(TAG, "renderAmbienceTrack: segment " + i + " has no source path — skipped");
                    continue;
                }
                long segFrames = usToFrames(seg.getDurationUs());
                if (segFrames <= 0) {
                    Log.e(TAG, "renderAmbienceTrack: segment " + i + " has no audible frame — skipped");
                    continue;
                }
                Pcm src = targetSource(sources, seg.getSourceFilePath());
                if (src == null) {
                    Log.e(TAG, "renderAmbienceTrack: unusable source for segment " + i
                            + " (" + seg.getSourceFilePath() + ") — skipped");
                    continue;
                }
                long startFrame = usToFrames(seg.getStartUs());
                long endFrame = Math.min(startFrame + segFrames, totalFrames);
                if (endFrame <= Math.max(startFrame, 0L)) {
                    Log.e(TAG, "renderAmbienceTrack: segment " + i + " lies outside the page — skipped");
                    continue;
                }
                beds.add(new BedEntry(startFrame, endFrame, src, new EnvelopeCursor(seg.getEnvelope())));
            } catch (Exception ex) {
                Log.e(TAG, "renderAmbienceTrack: segment " + i + " failed — skipped", ex);
            }
        }
        return beds;
    }

    /**
     * Precompute the page-frame placement of every renderable one-shot firing: each firing
     * time becomes one entry playing the target-format source ONCE (no loop) from that
     * frame, truncated at page end, at the input's {@code volume/100}. Inputs that are not
     * role {@code "ONESHOT"}, have no file, no scheduled times, a zero volume, or an
     * unusable source are logged (where surprising) and skipped.
     */
    private List<ShotEntry> planShots(List<SoundscapeInput> oneshots,
                                      long totalFrames, Map<String, Pcm> sources) {
        List<ShotEntry> shots = new ArrayList<>();
        if (oneshots == null) {
            return shots;
        }
        for (int i = 0; i < oneshots.size(); i++) {
            SoundscapeInput input = oneshots.get(i);
            try {
                if (input == null || !"ONESHOT".equals(input.getRole())) {
                    Log.w(TAG, "renderAmbienceTrack: input " + i + " is not a one-shot — skipped");
                    continue;
                }
                if (input.getFile() == null) {
                    Log.e(TAG, "renderAmbienceTrack: one-shot " + i + " has no file — skipped");
                    continue;
                }
                long[] timesUs = input.getOneShotTimesUs();
                if (timesUs == null || timesUs.length == 0) {
                    continue; // nothing scheduled — nothing to render
                }
                float volumeFrac = Math.max(0, Math.min(100, input.getVolume())) / 100f;
                if (volumeFrac <= 0f) {
                    continue; // inaudible by construction
                }
                Pcm src = targetSource(sources, input.getFile().getAbsolutePath());
                if (src == null) {
                    Log.e(TAG, "renderAmbienceTrack: unusable source for one-shot " + i
                            + " (" + input.getFile() + ") — skipped");
                    continue;
                }
                int srcFrames = src.samples.length / TARGET_CHANNELS;
                for (long tUs : timesUs) {
                    long startFrame = usToFrames(tUs);
                    // Play ONCE from the firing time, truncated at the page end.
                    long endFrame = Math.min(startFrame + srcFrames, totalFrames);
                    if (endFrame <= Math.max(startFrame, 0L)) {
                        continue; // fires outside the page — inaudible
                    }
                    shots.add(new ShotEntry(startFrame, endFrame, src, volumeFrac));
                }
            } catch (Exception ex) {
                Log.e(TAG, "renderAmbienceTrack: one-shot " + i + " failed — skipped", ex);
            }
        }
        return shots;
    }

    /**
     * Stream the composed bus to {@code out}: WAV header first, then the page in
     * {@value #FRAMES_PER_CHUNK}-frame chunks (the page itself is never held in memory).
     * Every overlapping contribution is summed into an {@code int} accumulator and each
     * sample is clamped to {@code [-32768, 32767]} only on write — simultaneous loud
     * layers saturate cleanly instead of short-wrapping. Frames no contribution touches
     * stay silent, so the track is always exactly page-length.
     *
     * @return {@code true} on success; on failure the partial file is deleted and
     *         {@code false} is returned (already logged).
     */
    private boolean composeTrack(List<BedEntry> beds, List<ShotEntry> shots,
                                 long totalFrames, long dataBytes, File out) {
        BufferedOutputStream bos = null;
        boolean ok = false;
        try {
            bos = new BufferedOutputStream(new FileOutputStream(out));
            bos.write(buildWavHeader(TARGET_SAMPLE_RATE, TARGET_CHANNELS, dataBytes));

            int[] acc = new int[FRAMES_PER_CHUNK * TARGET_CHANNELS];
            byte[] bytes = new byte[FRAMES_PER_CHUNK * TARGET_CHANNELS * 2];
            long chunkStart = 0;
            while (chunkStart < totalFrames) {
                int chunkFrames = (int) Math.min(FRAMES_PER_CHUNK, totalFrames - chunkStart);
                long chunkEnd = chunkStart + chunkFrames;
                int samplesInChunk = chunkFrames * TARGET_CHANNELS;
                Arrays.fill(acc, 0, samplesInChunk, 0);

                for (BedEntry bed : beds) {
                    long from = Math.max(chunkStart, bed.startFrame);
                    long to = Math.min(chunkEnd, bed.endFrame);
                    for (long f = from; f < to; f++) {
                        long local = f - bed.startFrame;
                        // Loop-fill: past the source's end the bed wraps back to its start.
                        int srcBase = (int) (local % bed.srcFrames) * TARGET_CHANNELS;
                        float gain = bed.cursor.gainAt(local * 1_000_000L / TARGET_SAMPLE_RATE);
                        int accBase = (int) (f - chunkStart) * TARGET_CHANNELS;
                        for (int c = 0; c < TARGET_CHANNELS; c++) {
                            acc[accBase + c] += Math.round(bed.pcm.samples[srcBase + c] * gain);
                        }
                    }
                }
                for (ShotEntry shot : shots) {
                    long from = Math.max(chunkStart, shot.startFrame);
                    long to = Math.min(chunkEnd, shot.endFrame);
                    for (long f = from; f < to; f++) {
                        // One-shots play once: endFrame caps local below the source length.
                        int srcBase = (int) (f - shot.startFrame) * TARGET_CHANNELS;
                        int accBase = (int) (f - chunkStart) * TARGET_CHANNELS;
                        for (int c = 0; c < TARGET_CHANNELS; c++) {
                            acc[accBase + c] += Math.round(shot.pcm.samples[srcBase + c] * shot.volumeFrac);
                        }
                    }
                }

                for (int s = 0; s < samplesInChunk; s++) {
                    int v = acc[s];
                    // Proper clipping: saturate the int sum at the 16-bit range; a bare
                    // short cast of an overflowing sum would wrap and crackle.
                    if (v > 32767) {
                        v = 32767;
                    } else if (v < -32768) {
                        v = -32768;
                    }
                    // Little-endian 16-bit sample bytes.
                    bytes[s * 2] = (byte) (v & 0xFF);
                    bytes[s * 2 + 1] = (byte) ((v >> 8) & 0xFF);
                }
                bos.write(bytes, 0, samplesInChunk * 2);
                chunkStart = chunkEnd;
            }
            bos.flush();
            ok = true;
        } catch (Exception ex) {
            Log.e(TAG, "renderAmbienceTrack: failed writing " + out, ex);
        } finally {
            if (bos != null) {
                try {
                    bos.close();
                } catch (IOException ignored) {
                    // Nothing left to do — the ok flag decides the outcome below.
                }
            }
            if (!ok && out.exists() && !out.delete()) {
                Log.w(TAG, "renderAmbienceTrack: could not delete partial file " + out);
            }
        }
        return ok;
    }

    /**
     * Source-cache lookup: each DISTINCT path is decoded and converted to the target
     * format exactly once per render; a failed source is cached as {@code null} so it is
     * not re-attempted for every segment/firing that uses it.
     */
    private Pcm targetSource(Map<String, Pcm> sources, String path) {
        if (sources.containsKey(path)) {
            return sources.get(path);
        }
        Pcm decoded = decode(new File(path));
        Pcm converted = decoded == null ? null : toTargetFormat(decoded, path);
        sources.put(path, converted);
        return converted;
    }

    /**
     * Convert decoded PCM to the composition format ({@value #TARGET_SAMPLE_RATE} Hz
     * stereo): mono duplicates its sample to both channels, stereo passes through per
     * channel, any other channel count is rejected. Resampling is linear — output frame
     * {@code i} reads source position {@code i * srcRate / TARGET_SAMPLE_RATE},
     * interpolating between the floor/ceil source frames per channel, clamped at the last
     * frame. Already-target-format input passes through untouched.
     *
     * @return the target-format PCM, or {@code null} when the source is unusable (logged).
     */
    private static Pcm toTargetFormat(Pcm src, String sourceLabel) {
        if (src.channelCount != 1 && src.channelCount != TARGET_CHANNELS) {
            Log.e(TAG, "toTargetFormat: unsupported channel count " + src.channelCount
                    + " for " + sourceLabel);
            return null;
        }
        int srcFrames = src.samples.length / src.channelCount;
        if (srcFrames <= 0) {
            Log.e(TAG, "toTargetFormat: no complete frame in " + sourceLabel);
            return null;
        }
        if (src.sampleRate == TARGET_SAMPLE_RATE && src.channelCount == TARGET_CHANNELS) {
            return src;
        }
        long outFramesLong = Math.max(1L,
                Math.round(srcFrames * (double) TARGET_SAMPLE_RATE / src.sampleRate));
        if (outFramesLong > Integer.MAX_VALUE / TARGET_CHANNELS) {
            Log.e(TAG, "toTargetFormat: source too long to convert: " + sourceLabel);
            return null;
        }
        int outFrames = (int) outFramesLong;
        short[] outSamples = new short[outFrames * TARGET_CHANNELS];
        for (int i = 0; i < outFrames; i++) {
            double pos = i * (double) src.sampleRate / TARGET_SAMPLE_RATE;
            int i0 = (int) pos;
            if (i0 > srcFrames - 1) {
                i0 = srcFrames - 1; // the rounded output length may overshoot the tail slightly
            }
            int i1 = Math.min(i0 + 1, srcFrames - 1);
            double frac = pos - i0; // in [0, 1) whenever i1 > i0; irrelevant once clamped
            int b0 = i0 * src.channelCount;
            int b1 = i1 * src.channelCount;
            for (int c = 0; c < TARGET_CHANNELS; c++) {
                int sc = src.channelCount == 1 ? 0 : c;
                double s0 = src.samples[b0 + sc];
                double s1 = src.samples[b1 + sc];
                // Linear interpolation between two shorts stays within short range.
                outSamples[i * TARGET_CHANNELS + c] = (short) Math.round(s0 + (s1 - s0) * frac);
            }
        }
        return new Pcm(outSamples, TARGET_SAMPLE_RATE, TARGET_CHANNELS);
    }

    /** µs on the page timeline → frames at {@value #TARGET_SAMPLE_RATE} Hz (floor). */
    private static long usToFrames(long us) {
        return us * TARGET_SAMPLE_RATE / 1_000_000L;
    }

    /**
     * Synchronously decode the FIRST audio track of {@code source} to interleaved 16-bit
     * PCM via {@link MediaExtractor} + {@link MediaCodec}.
     *
     * <p>Sample rate and channel count are captured from the codec's OUTPUT format when
     * {@code INFO_OUTPUT_FORMAT_CHANGED} fires (it can differ from the container format).
     * Anything but 16-bit PCM output (e.g. {@code ENCODING_PCM_FLOAT}) is treated as a
     * failure — Android's mp3 decoders emit 16-bit PCM. Bed sources are short (≤ ~30 s)
     * so holding the decoded SOURCE in memory is a few MB and fine; the rendered OUTPUT
     * is streamed to disk, never held.</p>
     *
     * @return the decoded PCM, or {@code null} on any failure or empty output (already logged).
     */
    private Pcm decode(File source) {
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
     * Standard 44-byte RIFF/WAVE header for 16-bit linear PCM, little-endian:
     * "RIFF", chunkSize = 36 + dataBytes, "WAVE", "fmt " 16 1 channels sampleRate
     * byteRate blockAlign 16, "data", dataBytes.
     */
    private static byte[] buildWavHeader(int sampleRate, int channelCount, long dataBytes) {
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

    /**
     * Walking cursor over a segment's piecewise-linear gain envelope. Frame times are
     * queried in monotonically non-decreasing order, so the cursor only advances forward —
     * O(points) over the whole render instead of a search per frame. Before the first
     * point the first gain applies; after the last point the last gain applies.
     */
    private static final class EnvelopeCursor {

        private final List<BedSegmentPlanner.GainPoint> points;
        private int idx = 0;

        EnvelopeCursor(List<BedSegmentPlanner.GainPoint> points) {
            this.points = points;
        }

        float gainAt(long tUs) {
            if (points == null || points.isEmpty()) {
                return 1.0f; // no envelope — pass the source through unchanged
            }
            while (idx + 1 < points.size() && tUs >= points.get(idx + 1).getTUs()) {
                idx++;
            }
            BedSegmentPlanner.GainPoint cur = points.get(idx);
            if (tUs <= cur.getTUs() || idx + 1 >= points.size()) {
                // Before the first point, exactly on the cursor point, or past the last
                // point — clamp to that point's gain.
                return cur.getGain();
            }
            BedSegmentPlanner.GainPoint next = points.get(idx + 1);
            long span = next.getTUs() - cur.getTUs();
            if (span <= 0) {
                return next.getGain(); // duplicate timestamps — take the later point
            }
            float frac = (float) (tUs - cur.getTUs()) / (float) span;
            return cur.getGain() + (next.getGain() - cur.getGain()) * frac;
        }
    }

    /** Decoded source audio: interleaved 16-bit samples plus the format they were decoded at. */
    private static final class Pcm {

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
     * One placed bed contribution in page-frame coordinates ({@code endFrame} exclusive,
     * clipped to the page). Holds the segment's single walking {@link EnvelopeCursor}.
     */
    private static final class BedEntry {

        final long startFrame;
        final long endFrame;
        final Pcm pcm;          // target-format source, shared via the render's source cache
        final int srcFrames;
        final EnvelopeCursor cursor;

        BedEntry(long startFrame, long endFrame, Pcm pcm, EnvelopeCursor cursor) {
            this.startFrame = startFrame;
            this.endFrame = endFrame;
            this.pcm = pcm;
            this.srcFrames = pcm.samples.length / TARGET_CHANNELS;
            this.cursor = cursor;
        }
    }

    /**
     * One scheduled one-shot firing in page-frame coordinates ({@code endFrame} exclusive
     * — at most one source length past {@code startFrame}, clipped to the page).
     */
    private static final class ShotEntry {

        final long startFrame;
        final long endFrame;
        final Pcm pcm;          // target-format source, shared via the render's source cache
        final float volumeFrac; // 0..1 from SoundscapeInput.getVolume()

        ShotEntry(long startFrame, long endFrame, Pcm pcm, float volumeFrac) {
            this.startFrame = startFrame;
            this.endFrame = endFrame;
            this.pcm = pcm;
            this.volumeFrac = volumeFrac;
        }
    }
}
