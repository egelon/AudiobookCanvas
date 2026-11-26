package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.GenerationConfig;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.util.SupertonicVoices;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * On-device neural TTS: synthesizes a line with Supertonic 3 (via sherpa-onnx) into a
 * 16-bit WAV clip that the page bake consumes unchanged.
 *
 * <p><b>Threading contract:</b> ONE static single-thread executor owns the engine. Every
 * load, generate and release runs on it — that's what makes the shared, non-thread-safe
 * {@link OfflineTts} safe, and it serializes CPU-bound synthesis from all scene jobs and
 * previews. Results come back through {@link TtsUtteranceListener} (on the executor thread).</p>
 *
 * <p>The engine is loaded lazily on first use (seconds, ~0.5 GB RAM) and kept until
 * {@link #releaseEngine} (model delete).</p>
 */
public class LocalTtsRepository
{
    private static final String TAG = "LocalTts";

    /** Denoising steps: quality collapses below 5; 8 measured RTF ~0.4 on a 2025 flagship. */
    static final int NUM_STEPS = 8;
    /** Fixed seed: the engine is otherwise random per call, which would make clips unstable. */
    static final String SEED = "42";
    private static final int MAX_THREADS = 4;

    /**
     * Everything besides voice/lang/text that changes how a clip sounds. Part of the clip
     * cache key (see {@code SceneAudioOrchestrator.clipModeKey}), so changing the model,
     * step count or seed re-keys every local clip by construction.
     */
    public static final String CLIP_KEY = SupertonicModelRepository.BUNDLE + "/s" + NUM_STEPS + "/seed" + SEED;

    private static final ExecutorService engineExecutor = Executors.newSingleThreadExecutor();
    private static OfflineTts engine;          // touched ONLY on engineExecutor
    private static File engineModelDir;        // ditto

    private final SupertonicModelRepository modelRepository;

    public LocalTtsRepository(Context context)
    {
        this.modelRepository = new SupertonicModelRepository(context);
    }

    /** True when the model is installed and supports the speech language (e.g. {@code bg_BG}). */
    public boolean isReady(@Nullable String appLang)
    {
        return modelRepository.isInstalled() && SupertonicVoices.langFor(appLang) != null;
    }

    /**
     * SYNCHRONOUS — must run on a background thread (blocks until the engine is loaded on
     * the engine thread). Returns false if the model is missing or fails to load.
     */
    public boolean awaitEngineLoaded()
    {
        java.util.concurrent.Future<Boolean> loaded = engineExecutor.submit(this::ensureEngine);
        try
        {
            return loaded.get();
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
                String lang = SupertonicVoices.langFor(appLang);
                int sid = SupertonicVoices.sidFor(voice);
                if (lang == null || sid < 0 || !ensureEngine())
                {
                    Log.e(TAG, "cannot synthesize " + id + " (lang=" + appLang + ", voice=" + voice + ")");
                    listener.OnUtteranceError(id);
                    return;
                }
                listener.OnUtteranceStart(id);
                long t0 = SystemClock.elapsedRealtime();
                GeneratedAudio audio = engine.generateWithConfig(text, generationConfig(sid, lang));
                WavWriter.writePcm16Mono(out, audio.getSamples(), audio.getSampleRate());
                Log.d(TAG, id + ": " + audio.getSamples().length + " samples in "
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
                engine.release();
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
            engine.release();
            engine = null;
        }
        try
        {
            long t0 = SystemClock.elapsedRealtime();
            engine = new OfflineTts(null, engineConfig(dir));   // null AssetManager → file paths
            engineModelDir = dir;
            Log.i(TAG, "Supertonic loaded from " + dir + " in " + (SystemClock.elapsedRealtime() - t0)
                    + " ms (" + engine.numSpeakers() + " voices, " + engine.sampleRate() + " Hz)");
            return true;
        }
        catch (Throwable t)
        {
            Log.e(TAG, "Supertonic failed to load from " + dir, t);
            engine = null;
            engineModelDir = null;
            return false;
        }
    }

    private static OfflineTtsConfig engineConfig(File dir)
    {
        OfflineTtsSupertonicModelConfig st = new OfflineTtsSupertonicModelConfig();
        st.setDurationPredictor(new File(dir, "duration_predictor.int8.onnx").getAbsolutePath());
        st.setTextEncoder(new File(dir, "text_encoder.int8.onnx").getAbsolutePath());
        st.setVectorEstimator(new File(dir, "vector_estimator.int8.onnx").getAbsolutePath());
        st.setVocoder(new File(dir, "vocoder.int8.onnx").getAbsolutePath());
        st.setTtsJson(new File(dir, "tts.json").getAbsolutePath());
        st.setUnicodeIndexer(new File(dir, "unicode_indexer.bin").getAbsolutePath());
        st.setVoiceStyle(new File(dir, "voice.bin").getAbsolutePath());

        OfflineTtsModelConfig model = new OfflineTtsModelConfig();
        model.setSupertonic(st);
        model.setNumThreads(Math.max(1, Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors())));
        model.setProvider("cpu");   // plain CPU EP: XNNPACK measured 2x slower for Supertonic

        OfflineTtsConfig config = new OfflineTtsConfig();
        config.setModel(model);
        return config;
    }

    private static GenerationConfig generationConfig(int sid, String lang)
    {
        GenerationConfig gen = new GenerationConfig();
        gen.setSid(sid);
        gen.setNumSteps(NUM_STEPS);
        gen.setSpeed(1.0f);
        Map<String, String> extra = new HashMap<>();
        extra.put("lang", lang);
        extra.put("seed", SEED);
        gen.setExtra(extra);
        return gen;
    }
}
