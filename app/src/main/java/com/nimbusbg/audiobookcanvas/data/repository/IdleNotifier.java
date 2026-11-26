package com.nimbusbg.audiobookcanvas.data.repository;

import java.util.ArrayList;
import java.util.List;

/**
 * Counts running jobs and fires one-shot callbacks when the count returns to zero.
 * Android-free and synchronized; callbacks always run OUTSIDE the lock so they may
 * freely call back into the notifier.
 */
final class IdleNotifier
{
    private final Object lock = new Object();
    private int running;
    private final List<Runnable> waiters = new ArrayList<>();

    void jobStarted()
    {
        synchronized (lock)
        {
            running++;
        }
    }

    void jobFinished()
    {
        List<Runnable> toRun = null;
        synchronized (lock)
        {
            if (running > 0)
            {
                running--;
            }
            if (running == 0 && !waiters.isEmpty())
            {
                toRun = new ArrayList<>(waiters);
                waiters.clear();
            }
        }
        if (toRun != null)
        {
            for (Runnable r : toRun)
            {
                r.run();
            }
        }
    }

    /** Run {@code r} now (caller thread) if no job is running, else once when the count hits 0. */
    void runWhenIdle(Runnable r)
    {
        synchronized (lock)
        {
            if (running > 0)
            {
                waiters.add(r);
                return;
            }
        }
        r.run();
    }
}
