package com.nimbusbg.kittentts;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Pattern;

/**
 * KittenTTS 2 on-device: text → (GGML language model) → S3 codec tokens → (ONNX decoder)
 * → 24 kHz mono float audio. Both stages run natively in one JNI call.
 *
 * <p>Model folder layout: {@code config.json}, {@code model-tq2_1.gguf}, {@code decoder.onnx},
 * {@code voices/<Name>.json} (one voice per file — the 41–97 MB voices.json parsed at once
 * would exhaust memory).</p>
 *
 * <p>NOT thread-safe: confine one instance to one thread.</p>
 */
public final class KittenEngine implements AutoCloseable
{
    public static final int SAMPLE_RATE = 24_000;
    /** Codec-token cap per line (upstream's default; ~40 s of speech). */
    private static final int MAX_TOKENS = 1000;

    /** Upstream's recognised markup: a leading emotion, inline events, (((emphasis))). */
    private static final Pattern MARKUP = Pattern.compile(
            "\\[(mundane|nervous|tender|angry|excited|stern|sad|contemplative|surprised|joyful)\\]"
                    + "|<(pause|sigh|gasp|laugh|giggle|sob|scoff|growl|um|gulp)>"
                    + "|\\(\\(\\([^()\\n]{1,80}\\)\\)\\)",
            Pattern.CASE_INSENSITIVE);

    private static boolean kernelChecked;

    private final File dir;
    private long handle;

    private KittenEngine(File dir)
    {
        this.dir = dir;
    }

    /** True if {@code dir} holds everything {@link #load} needs. */
    public static boolean looksLikeModelDir(File dir)
    {
        return new File(dir, "config.json").isFile() && new File(dir, "model-tq2_1.gguf").isFile()
                && new File(dir, "decoder.onnx").isFile() && new File(dir, "voices").isDirectory();
    }

    /**
     * Loads the language model and the decoder (seconds; ~1.3 GB of files). Requires
     * {@link KittenSupport#isDeviceSupported} to have passed; the first load per process also
     * verifies the patched NEON kernel and throws {@link IllegalStateException} if it is wrong.
     */
    public static KittenEngine load(File dir, int threads) throws IOException
    {
        KittenSupport.loadNative();
        checkKernelOnce();
        byte[] config = Files.readAllBytes(new File(dir, "config.json").toPath());
        KittenEngine engine = new KittenEngine(dir);
        engine.handle = KittenNative.nativeLoad(utf8(new File(dir, "model-tq2_1.gguf").getAbsolutePath()),
                utf8(new File(dir, "decoder.onnx").getAbsolutePath()), config, threads);
        return engine;
    }

    private static synchronized void checkKernelOnce()
    {
        if (kernelChecked)
        {
            return;
        }
        String result = KittenNative.nativeKernelSelfTest();
        if (result == null || !result.contains("PASSED"))
        {
            throw new IllegalStateException("Kitten NEON kernel self-test failed: " + result);
        }
        kernelChecked = true;
    }

    public static boolean hasMarkup(String text)
    {
        return MARKUP.matcher(text).find();
    }

    /**
     * Speaks one short line (no long-text chunking — keep lines under ~380 characters).
     * Kitten markup in {@code text} switches on the expressive preset, like upstream.
     *
     * @param voiceName a {@code voices/<voiceName>.json} file in the model folder
     * @return 24 kHz mono float audio
     */
    public float[] synthesize(String text, String voiceName, int seed) throws IOException
    {
        if (handle == 0)
        {
            throw new IllegalStateException("engine closed");
        }
        String spoken = text.trim().replaceAll("\\s+", " ");
        if (spoken.isEmpty())
        {
            throw new IllegalArgumentException("nothing to speak");
        }
        byte[] voiceJson = Files.readAllBytes(new File(new File(dir, "voices"), voiceName + ".json").toPath());
        return KittenNative.nativeSynthesize(handle, utf8(spoken), voiceJson, seed, hasMarkup(spoken), MAX_TOKENS);
    }

    @Override
    public void close()
    {
        if (handle != 0)
        {
            KittenNative.nativeFree(handle);
            handle = 0;
        }
    }

    private static byte[] utf8(String s)
    {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
