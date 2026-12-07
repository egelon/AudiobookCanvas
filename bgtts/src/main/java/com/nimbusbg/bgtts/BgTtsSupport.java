package com.nimbusbg.bgtts;

import android.os.Build;

import java.util.Arrays;

/**
 * Where the Bulgarian engine can run, and its native loader. Unlike KittenTTS it needs no special
 * CPU features (the library is built for plain arm64-v8a / x86_64), only an ABI the app ships the
 * ONNX Runtime for.
 */
public final class BgTtsSupport
{
    private static boolean nativeLoaded;

    private BgTtsSupport()
    {
    }

    /** True on an arm64-v8a or x86_64 device (the ABIs this module is built for). */
    public static boolean isDeviceSupported()
    {
        return isSupported(Build.SUPPORTED_ABIS);
    }

    /** Pure form of {@link #isDeviceSupported()}. */
    public static boolean isSupported(String[] abis)
    {
        return abis != null && (Arrays.asList(abis).contains("arm64-v8a") || Arrays.asList(abis).contains("x86_64"));
    }

    /** Loads sherpa-onnx's ONNX Runtime, then {@code libbgttsjni.so} (once). */
    static synchronized void loadNative()
    {
        if (nativeLoaded)
        {
            return;
        }
        if (!isDeviceSupported())
        {
            throw new IllegalStateException("the Bulgarian voices need an arm64-v8a or x86_64 device");
        }
        // The runner dlopen()s this library: make sure the APK's copy is the resident one.
        System.loadLibrary("onnxruntime");
        System.loadLibrary("bgttsjni");
        nativeLoaded = true;
    }
}
