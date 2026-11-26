package com.nimbusbg.kittentts;

/**
 * JNI surface of {@code libkittenjni.so}: the KittenTTS 2 speech language model
 * (llama.cpp/GGML, CPU) plus the ONNX waveform decoder (the APK's ONNX Runtime).
 *
 * <p>Deliberately has NO static initializer: the library is built for ARMv8.6 dotprod + i8mm
 * and is loaded only by {@link KittenSupport#loadNative()} after the device check passed.
 * Not thread-safe: one caller at a time per handle.</p>
 */
final class KittenNative
{
    private KittenNative()
    {
    }

    /**
     * Loads the GGUF language model and the ONNX decoder.
     *
     * @return an engine handle; throws IllegalStateException if either can't be loaded
     */
    static native long nativeLoad(byte[] modelPathUtf8, byte[] decoderPathUtf8, byte[] configJsonUtf8,
                                  int threads);

    /**
     * Speaks one line: language model, then decoder, both native.
     *
     * @param voiceJsonUtf8 one voice entry (speaker, transcript, reference_tokens for the LM;
     *                      prompt_token, prompt_feat, embedding for the decoder)
     * @param expressive    use the expressive sampling preset + emotion-control prompt
     * @return 24 kHz mono float audio; throws IllegalStateException on failure
     */
    static native float[] nativeSynthesize(long handle, byte[] textUtf8, byte[] voiceJsonUtf8,
                                           int seed, boolean expressive, int maxTokens);

    static native void nativeFree(long handle);

    /** Compares the patched-in NEON TQ2_1 kernel with upstream's scalar reference. */
    static native String nativeKernelSelfTest();
}
