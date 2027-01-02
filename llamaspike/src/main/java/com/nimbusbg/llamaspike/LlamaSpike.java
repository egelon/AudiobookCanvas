package com.nimbusbg.llamaspike;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DEBUG-ONLY: one GGUF chat model loaded through upstream llama.cpp, on the processor or on the AI chip. See
 * {@code llamaspike/README.md}.
 *
 * <p>NOT thread-safe: confine an instance to one thread ({@link #cancel()} is the exception).
 * The native library is built for ARMv8.6 dotprod + i8mm, so callers must pass the same CPU
 * gate as KittenTTS ({@code KittenSupport.isDeviceSupported}) BEFORE the first {@link #load}.</p>
 */
public final class LlamaSpike implements AutoCloseable
{
    /** Called on the generating thread; return false to stop early. */
    public interface Progress
    {
        /** {@code piece} is the newest token's UTF-8 bytes (may split a character); null while the prompt is read. */
        boolean onProgress(int promptDone, int promptTotal, int generated, byte[] piece);
    }

    public static final class Result
    {
        /** The reply with any thinking block removed; the JSON when a schema was given. */
        public String content;
        public String reasoning;
        /** Everything the model emitted, unparsed. */
        public String raw;
        /** The fully rendered prompt (chat template applied). */
        public String prompt;
        public int promptTokens;
        public int genTokens;
        public long promptMs;
        public long genMs;
        /** eos, max_tokens, context_full, stop_string or cancelled. */
        public String stop;
        public String chatFormat;

        public double promptTokensPerSec()
        {
            return promptMs <= 0 ? 0 : promptTokens * 1000.0 / promptMs;
        }

        public double genTokensPerSec()
        {
            return genMs <= 0 ? 0 : genTokens * 1000.0 / genMs;
        }
    }

    /** This build carries the code for the phone's AI chip (Qualcomm Hexagon NPU). Says nothing about the phone. */
    public static final boolean CHIP_IN_BUILD = BuildConfig.CHIP;

    private static boolean libraryLoaded;

    private long handle;

    private LlamaSpike(long handle)
    {
        this.handle = handle;
    }

    private static synchronized void ensureLibrary()
    {
        if (!libraryLoaded)
        {
            System.loadLibrary("llamaspike");
            libraryLoaded = true;
        }
    }

    /** The engine finds an AI chip it can open on this phone. Opens the chip's driver. */
    public static boolean hasChip()
    {
        ensureLibrary();
        return nativeHasChip();
    }

    public static String systemInfo()
    {
        ensureLibrary();
        return nativeSystemInfo();
    }

    /** Loads the model and allocates a context of {@code contextTokens}. Throws IllegalStateException on failure. */
    public static LlamaSpike load(File gguf, int contextTokens, int threads)
    {
        return load(gguf, contextTokens, threads, threads);
    }

    /**
     * As {@link #load(File, int, int)}, with a separate thread count for reading the prompt
     * ({@code threadsBatch}, compute-bound) and for generating ({@code threads}, memory-bound).
     */
    public static LlamaSpike load(File gguf, int contextTokens, int threads, int threadsBatch)
    {
        return load(gguf, contextTokens, threads, threadsBatch, Collections.emptyList());
    }

    /**
     * As {@link #load(File, int, int, int)}, with the model's add-ons (LoRA {@code .gguf} files made for exactly
     * this model) in memory beside it. None is on until {@link #useAddOn}. One that cannot be read does not fail
     * the load.
     */
    public static LlamaSpike load(File gguf, int contextTokens, int threads, int threadsBatch, List<File> addOns)
    {
        return load(gguf, contextTokens, threads, threadsBatch, addOns, false);
    }

    /**
     * As {@link #load(File, int, int, int, List)}; {@code onChip} puts the whole model on the phone's AI chip.
     * Throws IllegalStateException when this build or this phone has none the engine can open. The chip code is
     * marked experimental upstream: check its answers ({@link #expectations}) and expect that a driver
     * fault can end the process.
     */
    public static LlamaSpike load(File gguf, int contextTokens, int threads, int threadsBatch, List<File> addOns,
                                  boolean onChip)
    {
        ensureLibrary();
        String[] paths = new String[addOns.size()];
        for (int i = 0; i < paths.length; i++) { paths[i] = addOns.get(i).getAbsolutePath(); }
        return new LlamaSpike(nativeLoad(gguf.getAbsolutePath(), contextTokens, threads, threadsBatch, paths, onChip));
    }

    /**
     * Switches one add-on on for the following {@link #generate} calls and the others off: {@code index} in the
     * list given to {@link #load}, -1 = the model alone. Instant. Returns false, and uses the model alone, when
     * that add-on did not load.
     */
    public boolean useAddOn(int index)
    {
        return nativeUseAddOn(handle, index);
    }

    /**
     * Reads {@code text} from an empty context, with the add-on in use, and returns what the model expects at its
     * last {@code places} positions: for each the most likely next token's number, then the probability it gives
     * the token that really follows. The same model in two places (processor, AI chip) must agree in both.
     */
    public float[] expectations(String text, int places)
    {
        return nativeExpectations(handle, utf8(text), places);
    }

    public String modelInfo()
    {
        return nativeModelInfo(handle);
    }

    /**
     * One chat completion. {@code schemaJson} (a plain JSON Schema object, or null/empty) is
     * compiled to a grammar that the sampler cannot leave, so the reply always matches it
     * unless generation stops early ({@link Result#stop} other than {@code eos}).
     */
    public Result generate(String[] roles, String[] contents, String schemaJson, boolean thinking,
                           int maxTokens, float temperature, int seed, Progress progress)
    {
        byte[][] r = new byte[roles.length][];
        byte[][] c = new byte[contents.length][];
        for (int i = 0; i < roles.length; i++)
        {
            r[i] = utf8(roles[i]);
            c[i] = utf8(contents[i]);
        }
        byte[][] out = nativeGenerate(handle, r, c, utf8(schemaJson == null ? "" : schemaJson),
                thinking, maxTokens, temperature, seed, progress);

        Result result = new Result();
        result.content = text(out[0]);
        result.reasoning = text(out[1]);
        result.raw = text(out[2]);
        result.prompt = text(out[4]);
        Map<String, String> stats = new HashMap<>();
        for (String pair : text(out[3]).split(";"))
        {
            int eq = pair.indexOf('=');
            if (eq > 0)
            {
                stats.put(pair.substring(0, eq), pair.substring(eq + 1));
            }
        }
        result.promptTokens = Integer.parseInt(stats.get("prompt_tokens"));
        result.genTokens = Integer.parseInt(stats.get("gen_tokens"));
        result.promptMs = Long.parseLong(stats.get("prompt_ms"));
        result.genMs = Long.parseLong(stats.get("gen_ms"));
        result.stop = stats.get("stop");
        result.chatFormat = stats.get("format");
        return result;
    }

    /** Safe from any thread: asks the running {@link #generate} to stop at the next token. */
    public static void cancel()
    {
        if (libraryLoaded)
        {
            nativeCancel();
        }
    }

    /**
     * Restricts the CALLING thread to the CPUs in {@code cpuMask} (bit n = cpu n; 0 = every CPU). The
     * engine's worker threads are spawned from the thread that loads / generates and inherit this, so call
     * it on that thread before {@link #load} and {@link #generate} (e.g. to keep the work on the slower,
     * cooler core cluster). Loads the native library (same CPU gate as {@link #load}). Returns false when
     * the kernel refused.
     */
    public static boolean pinCurrentThread(long cpuMask)
    {
        ensureLibrary();
        return nativePinCurrentThread(cpuMask) == 0;
    }

    @Override
    public void close()
    {
        if (handle != 0)
        {
            nativeFree(handle);
            handle = 0;
        }
    }

    private static byte[] utf8(String s)
    {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(byte[] b)
    {
        return new String(b, StandardCharsets.UTF_8);
    }

    private static native String nativeSystemInfo();

    private static native long nativeLoad(String path, int contextTokens, int threads, int threadsBatch,
                                          String[] addOnPaths, boolean onChip);

    private static native boolean nativeHasChip();

    private static native float[] nativeExpectations(long handle, byte[] text, int places);

    private static native boolean nativeUseAddOn(long handle, int index);

    private static native String nativeModelInfo(long handle);

    private static native void nativeCancel();

    private static native int nativePinCurrentThread(long cpuMask);

    private static native void nativeFree(long handle);

    private static native byte[][] nativeGenerate(long handle, byte[][] roles, byte[][] contents, byte[] schema,
                                                  boolean thinking, int maxTokens, float temperature, int seed,
                                                  Progress progress);
}
