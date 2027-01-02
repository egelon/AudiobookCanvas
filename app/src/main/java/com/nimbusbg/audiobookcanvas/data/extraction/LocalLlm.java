package com.nimbusbg.audiobookcanvas.data.extraction;

import android.content.Context;

import com.nimbusbg.audiobookcanvas.util.LocalModelCheck;

import java.io.IOException;

/**
 * Registry for an ON-DEVICE model that can run the extraction chain. Main code never references an engine:
 * a build variant registers one at process start (debug builds: {@code debug/LocalGemmaRegistrar}, a
 * ContentProvider declared only in the debug manifest, backed by the debug-only {@code :llamaspike}).
 * When nothing is registered (release), the "On-device model" provider simply does not exist.
 */
public final class LocalLlm
{
    public interface Factory
    {
        /** The device can run it and the model file is present (cheap; never loads the model). */
        boolean isAvailable(Context ctx);

        /** Short human description, e.g. the model file name and why it is unavailable. */
        String describe(Context ctx);

        /** Loads the model on first use (seconds, gigabytes) and returns a client; must run off the main thread. */
        LlmClient open(Context ctx) throws IOException;

        /** Frees the loaded model (memory), if any. */
        void release();

        /**
         * Whether the model is in memory (the next {@link #open} is usually instant). Must NOT block,
         * and must be safe from any thread: the sound generator asks it while a step is running
         * ({@code BigModelGate}). It must stay true across a reload inside {@link #open} (a changed
         * setting), so that nobody takes the model for gone while gigabytes are being loaded again.
         */
        default boolean isLoaded() { return false; }

        /**
         * This build's engine can use the phone's AI chip, so Settings offers the switch ({@code util/LocalChip}).
         * Says nothing about the phone: that shows when the model is loaded there. Cheap, never touches the engine.
         */
        default boolean hasChip() { return false; }

        /** Human name for status lines, e.g. "On-device Gemma". */
        default String displayName() { return "On-device model"; }

        /** Stops a running generation as soon as possible (safe from any thread); the call then fails. */
        default void cancel() { }

        /**
         * Can this phone run the model, and how well? Cheap (no model load). Settings refuses
         * CANNOT_RUN / MISSING_MODEL and warns on STRUGGLES before the user switches to it.
         */
        default LocalModelCheck.Result check(Context ctx)
        {
            return LocalModelCheck.assess(true, true, Long.MAX_VALUE, isAvailable(ctx));
        }
    }

    private static volatile Factory factory;

    private LocalLlm() { }

    public static void register(Factory f)
    {
        factory = f;
    }

    /** The registered engine, or null (release builds). */
    public static Factory get()
    {
        return factory;
    }
}
