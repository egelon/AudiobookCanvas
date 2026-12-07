package com.nimbusbg.bgtts;

/**
 * {@link OnnxModel} on the ONNX Runtime that sherpa-onnx ships in the APK, through
 * {@code libbgttsjni.so} (C API, dlopen'd; see README). Load the native code with
 * {@link BgTtsSupport#loadNative()} first.
 */
final class NativeOnnxModel implements OnnxModel
{
    static final Factory FACTORY = (path, threads) -> {
        BgTtsSupport.loadNative();
        return new NativeOnnxModel(nativeOpen(path, threads));
    };

    private long handle;

    private NativeOnnxModel(long handle)
    {
        this.handle = handle;
    }

    @Override
    public Tensor[] run(String[] inNames, Tensor[] inputs, String[] outNames)
    {
        if (handle == 0)
        {
            throw new IllegalStateException("model closed");
        }
        int n = inputs.length;
        int[] types = new int[n];
        long[][] shapes = new long[n][];
        Object[] data = new Object[n];
        for (int i = 0; i < n; i++)
        {
            Tensor t = inputs[i];
            types[i] = t.type;
            shapes[i] = t.shape;
            data[i] = t.type == Tensor.INT64 ? t.longs : t.type == Tensor.FLOAT ? t.floats : t.bools;
        }
        long[][] outShapes = new long[outNames.length][];
        float[][] out = nativeRun(handle, inNames, types, shapes, data, outNames, outShapes);
        Tensor[] res = new Tensor[out.length];
        for (int i = 0; i < out.length; i++)
        {
            res[i] = Tensor.ofFloats(out[i], outShapes[i]);
        }
        return res;
    }

    @Override
    public void close()
    {
        if (handle != 0)
        {
            nativeClose(handle);
            handle = 0;
        }
    }

    /** Creates a session (intra-op {@code threads}, graph optimisation ALL). Throws RuntimeException. */
    private static native long nativeOpen(String path, int threads);

    /**
     * Runs the session. {@code data[i]} is a long[] (INT64), float[] (FLOAT) or boolean[] (BOOL);
     * every output must be float. {@code outShapes[i]} receives each output's shape.
     */
    private static native float[][] nativeRun(long handle, String[] inNames, int[] types, long[][] shapes,
                                              Object[] data, String[] outNames, long[][] outShapes);

    private static native void nativeClose(long handle);
}
