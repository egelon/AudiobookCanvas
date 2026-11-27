package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.util.KittenVoices;
import com.nimbusbg.kittentts.KittenEngine;
import com.nimbusbg.kittentts.KittenSupport;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/**
 * On-device expressive TTS: synthesizes a line with KittenTTS 2 into a 24 kHz mono 16-bit
 * WAV clip that the page bake consumes unchanged. Sibling of {@link LocalTtsRepository}.
 *
 * <p><b>Threading contract:</b> ONE static single-thread executor owns the native engine.
 * Every load, generate and release runs on it (the engine is not thread-safe, and synthesis
 * is CPU-bound). Results come back through {@link TtsUtteranceListener} on that thread.</p>
 *
 * <p><b>Device gate:</b> the native library is built for ARMv8.6 dotprod + i8mm — it is never
 * loaded unless {@link KittenSupport#isDeviceSupported} passed first.</p>
 *
 * <p>Long lines are split by {@link KittenTextChunker} (the engine has no long-text chunking),
 * each piece synthesized separately, and the pieces joined with a short silence into ONE
 * clip. The engine is loaded lazily on first use and kept until {@link #releaseEngine}
 * (model delete, or {@code SceneAudioOrchestrator} going idle after a Kitten job) or
 * {@link #releaseEngineBlocking} (the sound generator taking the {@link BigModelGate} lease).</p>
 *
 * <p><b>Big-model lease:</b> the load, and only the load, is bracketed by
 * {@link BigModelGate#beforeOtherModelLoad} / {@link BigModelGate#afterOtherModelLoad}, so it waits
 * ON the engine thread while a sound-generation batch runs. Any old engine is closed BEFORE that
 * wait: an engine thread blocked there never holds an engine (the gate's deadlock rule).</p>
 */
public class KittenTtsRepository
{
    private static final String TAG = "KittenTts";

    /** Fixed seed: the engine samples randomly per call, which would make clips unstable. */
    static final int SEED = 42;
    /** Native inference threads (llama.cpp LM + decoder). */
    static final int THREADS = 8;
    /** Longest piece handed to the engine in one call (its token cap is 1000 per call). */
    static final int MAX_CHARS = 380;
    /** Silence between the pieces of one split line. */
    static final int GAP_MS = 120;

    /**
     * Everything besides voice/lang/text that changes how a clip sounds. Part of the clip
     * cache key (see {@code SceneAudioOrchestrator.clipModeKey}): a new decoder, seed, thread
     * count or line-splitting setting (piece length, gap) re-keys every Kitten clip by
     * construction.
     */
    public static final String CLIP_KEY = "kitten-tts-2/"
            + KittenModelRepository.DECODER_SHA256.substring(0, 12) + "/seed" + SEED + "/t" + THREADS
            + "/c" + MAX_CHARS + "/g" + GAP_MS;

    /** The voice name becomes a file path under {@code voices/}: nothing else may pass. */
    private static final Pattern SAFE_VOICE_NAME = Pattern.compile("[A-Za-z0-9_-]+");

    /**
     * How long {@link #releaseEngineBlocking} waits for the engine thread to reach the release. An
     * idle engine is gone well within it; a busy one is the caller's (longer) wait.
     */
    private static final long RELEASE_WAIT_MS = 2_000;
    /** How often that wait looks whether the engine is gone already. */
    private static final long RELEASE_POLL_MS = 100;

    private static final ExecutorService engineExecutor = Executors.newSingleThreadExecutor();
    // Written and used ONLY on engineExecutor; volatile so isEngineLoaded can read it elsewhere.
    private static volatile KittenEngine engine;
    private static File engineModelDir;        // ditto

    private final Context context;
    private final KittenModelRepository modelRepository;

    public KittenTtsRepository(Context context)
    {
        this.context = context.getApplicationContext();
        this.modelRepository = new KittenModelRepository(context);
    }

    /** Device supported, model installed, and the speech language is English. */
    public boolean isReady(@Nullable String appLang)
    {
        return KittenSupport.isDeviceSupported(context) && modelRepository.isInstalled()
                && KittenVoices.supportsLanguage(appLang);
    }

    /**
     * SYNCHRONOUS — must run on a background thread (blocks until the engine is loaded on
     * the engine thread). False if the device is unsupported or the model is missing or fails
     * to load.
     */
    public boolean awaitEngineLoaded()
    {
        Future<Boolean> loaded = engineExecutor.submit(this::ensureEngine);
        try
        {
            return loaded.get();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            Log.e(TAG, "engine load interrupted", e);
            return false;
        }
        catch (Exception e)
        {
            Log.e(TAG, "engine load interrupted", e);
            return false;
        }
    }

    /**
     * Queues one line. On success {@code out} exists as a complete WAV and
     * {@link TtsUtteranceListener#OnUtteranceDone} fires; on any failure nothing is left at
     * {@code out} and {@link TtsUtteranceListener#OnUtteranceError} fires. The utterance id
     * passed back is {@code out}'s name.
     */
    public void synthesizeToFile(String text, String voice, String appLang, File out,
                                 TtsUtteranceListener listener)
    {
        engineExecutor.execute(() -> {
            String id = out.getName();
            try
            {
                String voiceName = KittenVoices.isKittenVoice(voice) ? KittenVoices.voiceName(voice) : null;
                if (voiceName == null || !SAFE_VOICE_NAME.matcher(voiceName).matches())
                {
                    Log.e(TAG, "refusing voice " + voice + " for " + id);
                    listener.OnUtteranceError(id);
                    return;
                }
                if (!KittenVoices.supportsLanguage(appLang) || !ensureEngine())
                {
                    Log.e(TAG, "cannot synthesize " + id + " (lang=" + appLang + ", voice=" + voice + ")");
                    listener.OnUtteranceError(id);
                    return;
                }
                listener.OnUtteranceStart(id);
                long t0 = SystemClock.elapsedRealtime();
                List<String> chunks = KittenTextChunker.split(text, MAX_CHARS);
                // A long line takes minutes: report each finished piece so callers' stall
                // clocks (SceneAudioOrchestrator) see progress inside one utterance.
                float[] samples = synthesizeAll(chunks, chunk -> {
                    Log.d(TAG, id + " -> Kitten [" + voiceName + "]: " + chunk);
                    return engine.synthesize(chunk, voiceName, SEED);
                }, piecesDone -> listener.OnUtteranceProgress(id, piecesDone, chunks.size()),
                        KittenEngine.SAMPLE_RATE * GAP_MS / 1000);
                WavWriter.writePcm16Mono(out, samples, KittenEngine.SAMPLE_RATE);
                Log.d(TAG, id + ": " + samples.length + " samples (" + chunks.size() + " piece(s)) in "
                        + (SystemClock.elapsedRealtime() - t0) + " ms");
                listener.OnUtteranceDone(id);
            }
            catch (Throwable t)
            {
                // WavWriter never leaves a partial file at out (existence == validity).
                Log.e(TAG, "synthesis failed for " + id, t);
                listener.OnUtteranceError(id);
            }
        });
    }

    /** Frees the engine (on the engine thread), then runs {@code then} there. */
    static void releaseEngine(@Nullable Runnable then)
    {
        engineExecutor.execute(() -> {
            if (engine != null)
            {
                engine.close();
                engine = null;
                engineModelDir = null;
            }
            if (then != null)
            {
                then.run();
            }
        });
    }

    /** An engine is in memory right now. Any thread; never blocks. */
    static boolean isEngineLoaded()
    {
        return engine != null;
    }

    /**
     * Asks the engine thread to free the engine and waits until it is gone, at most
     * {@value #RELEASE_WAIT_MS} ms. Returns at once when nothing is loaded. The release is a task on
     * the engine thread, so it runs after the lines already queued there: a BUSY engine is still
     * loaded when this returns, and is released when its queue reaches the task. A caller that needs
     * the engine gone then waits on {@link #isEngineLoaded} ({@link BigModelGate#acquireGenerator}
     * does); it must not call this again, or every call would queue another release. An interrupt
     * ends the wait and stays set on the thread. Never call it on the engine thread.
     */
    static void releaseEngineBlocking()
    {
        if (!isEngineLoaded())
        {
            return;
        }
        CountDownLatch released = new CountDownLatch(1);
        releaseEngine(released::countDown);
        if (!awaitReleased(released, KittenTtsRepository::isEngineLoaded, RELEASE_WAIT_MS, RELEASE_POLL_MS))
        {
            Log.i(TAG, "the engine is busy: its release is queued behind the lines it still has to speak");
        }
    }

    /**
     * Waits until {@code released} opens or {@code loaded} turns false, whichever is first; false
     * after {@code timeoutMs} or on an interrupt (which stays set). {@code loaded} is asked every
     * {@code pollMs} because the release task may never run: when the engine thread closed the
     * engine itself and is now waiting in {@link BigModelGate#beforeOtherModelLoad} for the very
     * caller of this method, the task sits behind that wait. The engine being gone is all the
     * caller needs.
     */
    static boolean awaitReleased(CountDownLatch released, BooleanSupplier loaded, long timeoutMs, long pollMs)
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try
        {
            while (loaded.getAsBoolean())
            {
                long left = deadline - System.nanoTime();
                if (left <= 0)
                {
                    return false;
                }
                if (released.await(Math.min(left, TimeUnit.MILLISECONDS.toNanos(pollMs)), TimeUnit.NANOSECONDS))
                {
                    return true;
                }
            }
            return true;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Speaks one piece of a line (the engine call; a seam for tests). */
    interface PieceSynthesizer
    {
        float[] synthesize(String piece) throws IOException;
    }

    /**
     * Synthesizes {@code chunks} in order, passing {@code afterPiece} the count of pieces
     * finished so far after EACH one (progress + liveness), and joins them with
     * {@code gapSamples} of silence.
     */
    static float[] synthesizeAll(List<String> chunks, PieceSynthesizer synth, IntConsumer afterPiece,
                                 int gapSamples) throws IOException
    {
        List<float[]> pieces = new ArrayList<>(chunks.size());
        for (String chunk : chunks)
        {
            pieces.add(synth.synthesize(chunk));
            afterPiece.accept(pieces.size());
        }
        return join(pieces, gapSamples);
    }

    /** Concatenates the pieces with {@code gapSamples} of silence between them. */
    static float[] join(List<float[]> pieces, int gapSamples)
    {
        int total = 0;
        for (float[] p : pieces)
        {
            total += p.length;
        }
        total += Math.max(0, pieces.size() - 1) * gapSamples;
        float[] out = new float[total];
        int pos = 0;
        for (int i = 0; i < pieces.size(); i++)
        {
            if (i > 0)
            {
                pos += gapSamples;  // already zero
            }
            float[] p = pieces.get(i);
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    // ---- engine thread only ------------------------------------------------------------

    private boolean ensureEngine()
    {
        // MUST pass before any native load (the library needs dotprod + i8mm).
        if (!KittenSupport.isDeviceSupported(context))
        {
            return false;
        }
        File dir = modelRepository.getModelDir();
        if (dir == null)
        {
            return false;
        }
        if (engine != null && dir.equals(engineModelDir))
        {
            return true;
        }
        if (engine != null)
        {
            engine.close();
            engine = null;
            engineModelDir = null;
        }
        // No engine is held from here until the load: this thread may now wait for a sound-generation
        // batch without anyone having to wait for it (BigModelGate's deadlock rule).
        try
        {
            BigModelGate.beforeOtherModelLoad();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            Log.e(TAG, "interrupted while waiting to load Kitten", e);
            return false;
        }
        try
        {
            long t0 = SystemClock.elapsedRealtime();
            engine = KittenEngine.load(dir, THREADS);
            engineModelDir = dir;
            Log.i(TAG, "Kitten loaded from " + dir + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
            return true;
        }
        catch (Throwable t)
        {
            Log.e(TAG, "Kitten failed to load from " + dir, t);
            engine = null;
            engineModelDir = null;
            return false;
        }
        finally
        {
            BigModelGate.afterOtherModelLoad();
        }
    }
}
