package com.nimbusbg.npuspike;

/** The native test ({@code native/npu_bench.cpp}). Blocks for about 10 minutes; one call at a time. */
final class NpuBench
{
    /** Called on the thread that runs the test. Text is UTF-8 bytes. */
    interface Listener
    {
        void say(byte[] line);

        boolean stop();

        /** Battery temperature, heat level and free memory, in words. */
        byte[] health();
    }

    static { System.loadLibrary("npuspike"); }

    private NpuBench() { }

    static void run(int fd, int threads, long cpus, Listener listener) { nativeRun(fd, threads, cpus, listener); }

    private static native void nativeRun(int fd, int threads, long cpus, Listener listener);
}
