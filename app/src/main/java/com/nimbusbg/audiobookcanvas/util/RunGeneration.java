package com.nimbusbg.audiobookcanvas.util;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Process-wide token identifying the current processing-service run. A deferred stop
 * captures the token at registration and only acts if no newer run has started since.
 */
public final class RunGeneration
{
    private static final AtomicInteger CURRENT = new AtomicInteger();

    private RunGeneration() {}

    /** Begin a new run; invalidates every earlier token. */
    public static int next()
    {
        return CURRENT.incrementAndGet();
    }

    public static int current()
    {
        return CURRENT.get();
    }

    public static boolean isCurrent(int token)
    {
        return CURRENT.get() == token;
    }
}
