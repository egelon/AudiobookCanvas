package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.util.BgTtsVoices;
import com.nimbusbg.bgtts.BgData;
import com.nimbusbg.bgtts.BgTtsEngine;
import com.nimbusbg.bgtts.BgTtsSupport;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * On-device Bulgarian TTS: synthesizes a line with bgmtts2 ({@code :bgtts}) into a 24 kHz mono 16-bit
 * WAV clip that the page bake consumes unchanged. Sibling of {@link KittenTtsRepository} and
 * {@link LocalTtsRepository}.
 *
 * <p><b>Threading contract:</b> ONE static single-thread executor owns the engine and its word tables.
 * Every load, synthesis and release runs on it (the engine is not thread-safe). Results come back
 * through {@link TtsUtteranceListener} on that thread. The engine is loaded lazily on first use and
 * kept until {@link #releaseEngine} (model delete, or {@code SceneAudioOrchestrator} going idle after a
 * Bulgarian job).</p>
 *
 * <p>Bulgarian speech only ({@link BgTtsVoices#supportsLanguage}); a line's own voice tags
 * ({@code [мъж]} …) are neutralized, so a line is always spoken in the character's voice.</p>
 */
public class BgTtsRepository
{
    private static final String TAG = "BgTts";

    /** ONNX Runtime intra-op threads per graph (0.09 real-time factor at 4 on a desktop VM). */
    static final int THREADS = 4;
    /**
     * Version of the app's Java frontend (normalizer, stress, g2p). Bump it when a frontend change
     * makes a line sound different: it re-keys every Bulgarian clip.
     */
    static final int FRONTEND_VERSION = 1;

    /**
     * Everything besides voice/lang/text that changes how a clip sounds. Part of the clip cache key
     * ({@code SceneAudioOrchestrator.clipModeKey}): new graphs or a new frontend re-key every clip.
     */
    public static final String CLIP_KEY = BgTtsModelRepository.MODEL_DIR_NAME + "/"
            + BgTtsModelRepository.FILES[0].sha256.substring(0, 8) + "-"
            + BgTtsModelRepository.FILES[1].sha256.substring(0, 8) + "-"
            + BgTtsModelRepository.FILES[2].sha256.substring(0, 8) + "/fe" + FRONTEND_VERSION;

    private static final ExecutorService engineExecutor = Executors.newSingleThreadExecutor();
    // Written and used ONLY on engineExecutor.
    private static BgData data;
    private static BgTtsEngine engine;
    private static File engineModelDir;

    private final Context context;
    private final BgTtsModelRepository modelRepository;

    public BgTtsRepository(Context context)
    {
        this.context = context.getApplicationContext();
        this.modelRepository = new BgTtsModelRepository(context);
    }

    /** Device supported, model installed, and the speech language is Bulgarian. Reads files: any thread. */
    public boolean isReady(@Nullable String appLang)
    {
        return BgTtsVoices.supportsLanguage(appLang) && BgTtsSupport.isDeviceSupported()
                && modelRepository.isInstalled();
    }

    /**
     * SYNCHRONOUS: must run on a background thread (blocks until the engine is loaded on the engine
     * thread). False if the device is unsupported or the model is missing or fails to load.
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
            Log.e(TAG, "engine load failed", e);
            return false;
        }
    }

    /**
     * Queues one line. On success {@code out} exists as a complete WAV and
     * {@link TtsUtteranceListener#OnUtteranceDone} fires; on any failure nothing is left at {@code out}
     * and {@link TtsUtteranceListener#OnUtteranceError} fires. The utterance id is {@code out}'s name.
     */
    public void synthesizeToFile(String text, String voice, String appLang, File out,
                                 TtsUtteranceListener listener)
    {
        engineExecutor.execute(() -> {
            String id = out.getName();
            try
            {
                int voiceIndex = BgTtsVoices.isBgVoice(voice)
                        ? BgTtsEngine.voiceIndex(BgTtsVoices.voiceName(voice)) : -1;
                if (voiceIndex < 0)
                {
                    Log.e(TAG, "refusing voice " + voice + " for " + id);
                    listener.OnUtteranceError(id);
                    return;
                }
                if (!BgTtsVoices.supportsLanguage(appLang) || !ensureEngine())
                {
                    Log.e(TAG, "cannot synthesize " + id + " (lang=" + appLang + ", voice=" + voice + ")");
                    listener.OnUtteranceError(id);
                    return;
                }
                listener.OnUtteranceStart(id);
                long t0 = SystemClock.elapsedRealtime();
                float[] samples = engine.synthesize(BgTtsEngine.withoutVoiceTags(text), voiceIndex);
                WavWriter.writePcm16Mono(out, samples, BgTtsEngine.SAMPLE_RATE);
                Log.d(TAG, id + ": " + samples.length + " samples in " + (SystemClock.elapsedRealtime() - t0) + " ms");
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

    /** Frees the engine (on the engine thread; the word tables stay), then runs {@code then} there. */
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

    // ---- engine thread only ------------------------------------------------------------

    private boolean ensureEngine()
    {
        if (!BgTtsSupport.isDeviceSupported())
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
        try
        {
            long t0 = SystemClock.elapsedRealtime();
            if (data == null)
            {
                data = BgTtsEngine.loadData(context.getAssets());
            }
            engine = BgTtsEngine.load(dir, THREADS, data);
            engineModelDir = dir;
            Log.i(TAG, "bgmtts2 loaded from " + dir + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
            return true;
        }
        catch (Throwable t)
        {
            Log.e(TAG, "bgmtts2 failed to load from " + dir, t);
            engine = null;
            engineModelDir = null;
            return false;
        }
    }
}
