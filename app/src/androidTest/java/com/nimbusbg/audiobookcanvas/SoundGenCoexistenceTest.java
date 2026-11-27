package com.nimbusbg.audiobookcanvas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.util.Log;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.nimbusbg.kittentts.KittenSupport;
import com.nimbusbg.soundgen.Sa3Engine;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * Proves the three native stacks can live in one process: sherpa-onnx (with its ONNX Runtime),
 * {@code libkittenjni} (llama.cpp/ggml) and LiteRT, which {@code :soundgen} generates with.
 *
 * <p>Skipped unless the engine's model files are side-loaded into
 * {@code /sdcard/Android/data/com.nimbusbg.audiobookcanvas/files/sound_models/sa3-sm-sfx-v1/}
 * (layout: {@link Sa3Engine#FILES}). A skipped run proves nothing: check that the test executed.
 */
@RunWith(AndroidJUnit4.class)
public class SoundGenCoexistenceTest {
    private static final String TAG = "SoundGenCoexistence";
    /** One-shot length: exactly DiT rung 48. */
    private static final float SECONDS = 4.45f;
    private static final int STEPS = 8;
    private static final int THREADS = 4;

    @Test
    public void liteRtGeneratesWithSherpaAndKittenNativesLoaded() throws Exception {
        Context ctx = ApplicationProvider.getApplicationContext();
        File modelDir = new File(ctx.getExternalFilesDir("sound_models"), "sa3-sm-sfx-v1");
        try (Sa3Engine engine = new Sa3Engine(modelDir, THREADS, line -> Log.i(TAG, line))) {
            String missing = engine.missingFiles();
            assumeTrue("models not side-loaded into " + modelDir + ", missing: " + missing, missing.isEmpty());

            // The library sherpa-onnx's own classes load; it pulls in libonnxruntime.so.
            System.loadLibrary("sherpa-onnx-jni");
            boolean kitten = KittenSupport.isDeviceSupported(ctx);
            if (kitten) {
                // Same order as KittenSupport.loadNative(), which is package-private.
                System.loadLibrary("onnxruntime");
                System.loadLibrary("kittenjni");
            }
            Log.i(TAG, "natives loaded: sherpa-onnx-jni" + (kitten ? ", onnxruntime, kittenjni" : " (Kitten gate closed)"));

            List<float[][]> clips = engine.generateBatch(
                    Collections.singletonList(new Sa3Engine.Request("a wooden door creaks open", SECONDS, 42L)),
                    STEPS, null);

            assertEquals(1, clips.size());
            float[][] audio = clips.get(0);
            assertEquals("stereo", 2, audio.length);
            double sumSquares = 0;
            long samples = 0;
            for (float[] channel : audio) {
                for (float v : channel) {
                    assertFalse("NaN sample", Float.isNaN(v));
                    sumSquares += (double) v * v;
                }
                samples += channel.length;
            }
            assertTrue("no audio", samples > 0);
            double rms = Math.sqrt(sumSquares / samples);
            Log.i(TAG, "rms " + rms + " over " + samples + " samples");
            assertTrue("silent: rms " + rms, rms > 1e-4);
        }
    }
}
