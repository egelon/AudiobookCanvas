package com.nimbusbg.bgtts;

import java.io.Closeable;

/**
 * One loaded ONNX graph. On the phone it is {@link NativeOnnxModel} (ONNX Runtime through JNI); a
 * PC parity harness can supply another implementation. Not thread-safe.
 */
public interface OnnxModel extends Closeable
{
    /** Runs the graph and returns the named float outputs, in {@code outNames} order. */
    Tensor[] run(String[] inNames, Tensor[] inputs, String[] outNames);

    @Override
    void close();

    /** Opens a graph file. */
    interface Factory
    {
        OnnxModel open(String path, int threads);
    }

    /** A dense tensor: int64, float or bool data with its shape. */
    final class Tensor
    {
        public static final int INT64 = 7;
        public static final int FLOAT = 1;
        public static final int BOOL = 9;

        public final int type;
        public final long[] shape;
        public final long[] longs;
        public final float[] floats;
        public final boolean[] bools;

        private Tensor(int type, long[] shape, long[] longs, float[] floats, boolean[] bools)
        {
            this.type = type;
            this.shape = shape;
            this.longs = longs;
            this.floats = floats;
            this.bools = bools;
        }

        public static Tensor ofLongs(long[] data, long... shape)
        {
            return new Tensor(INT64, shape, data, null, null);
        }

        public static Tensor ofFloats(float[] data, long... shape)
        {
            return new Tensor(FLOAT, shape, null, data, null);
        }

        public static Tensor ofBools(boolean[] data, long... shape)
        {
            return new Tensor(BOOL, shape, null, null, data);
        }
    }
}
