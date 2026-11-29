package com.nimbusbg.audiobookcanvas.data.repository;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;

/**
 * The process-wide big-model lease. An 8 GB phone cannot hold the sound generator (about 1.9 GB at its
 * peak) beside another big model, so sound generation never runs while the on-device analysis model
 * (about 5 GB) or the Kitten voice engine (about 1.9 GB) is in memory, and neither of them is loaded
 * while a generation batch runs.
 *
 * <p><b>Who calls what.</b></p>
 * <ul>
 *   <li><b>The sound generator</b>, around each batch: {@link #acquireGenerator} BEFORE the
 *       {@code try}, {@link #releaseGenerator} in its {@code finally} (the pattern is below; the
 *       order matters). It WAITS for the analysis model to be released
 *       (that model is kept across a book's chunks, so it is never unloaded for a sound) and for a model
 *       that is mid-load. Then it takes the lease, asks a loaded Kitten to release, and waits until
 *       Kitten is gone, however long the lines already queued on Kitten's thread take; Kitten reloads
 *       lazily at its next line.</li>
 *   <li><b>The two loaders</b> ({@code CloudLlmRepository.clientFor} for the analysis model,
 *       {@code KittenTtsRepository.ensureEngine} for Kitten), around the load itself and nothing else:
 *       {@link #beforeOtherModelLoad}, then {@link #afterOtherModelLoad} in a {@code finally}. A load
 *       that arrives during a batch waits for the batch to end. While no batch runs this is one
 *       uncontended monitor entry.</li>
 * </ul>
 *
 * <p><b>The generator's calling pattern.</b></p>
 * <pre>{@code
 * BigModelGate.acquireGenerator(probe, listener);   // outside the try: when it throws, nothing is held
 * try {
 *     // generate the batch
 * } finally {
 *     BigModelGate.releaseGenerator();
 * }
 * }</pre>
 * <p>Never put the acquire inside the {@code try}. {@link #releaseGenerator} has no owner check, so a
 * {@code finally} reached after a FAILED acquire (interrupted while it waited for another batch, say)
 * would give away the lease that the other batch still holds.</p>
 *
 * <p><b>Locking.</b> One monitor guards the lease flag and the count of loads in progress, and it is
 * held only to read or change them. The {@link Probe} and the {@link WaitListener} are always called
 * OUTSIDE it: they are other components' code, and nothing they do (an engine answering under its own
 * lock, a listener posting to the UI) may stall a Kitten load that only wants to enter the gate.
 * Because the probe runs unlocked, its "not loaded" can be stale by the time the lease is taken: the
 * model may have been mid-load when asked (not resident yet) or a load may have started afterwards,
 * and either can finish before the gate looks again. So the probe's answer counts only when no load
 * was in progress at any moment between asking and deciding: the gate does not ask at all while a
 * load is in flight (it waits for it), and it asks again when a load has started since
 * ({@code loadsStarted} moved).</p>
 *
 * <p><b>Deadlock rules.</b></p>
 * <ol>
 *   <li><b>Never call {@link #acquireGenerator} on Kitten's engine thread or on
 *       {@code CloudLlmRepository}'s thread.</b> It waits for work that only those threads can do (the
 *       Kitten release is a task on Kitten's thread; the analysis model is released on the cloud
 *       thread).</li>
 *   <li><b>A loader blocked in {@link #beforeOtherModelLoad} must hold no big model.</b> Kitten's
 *       loader blocks ON its engine thread, so a release queued behind it cannot run until the
 *       generator lets go. That is harmless only because {@code ensureEngine} closes any old engine
 *       BEFORE it enters the gate: a blocked Kitten thread has nothing loaded, the generator sees
 *       "not loaded" and asks for no release, and {@code KittenTtsRepository.releaseEngineBlocking}
 *       stops waiting as soon as the engine is gone, even if its own release task never ran.</li>
 *   <li><b>{@link Probe#releaseKittenBlocking} must be short and is called once per acquire.</b> It
 *       queues the release and may wait briefly for it. The long wait for a busy Kitten is the
 *       gate's own, so that it stays interruptible and reported.</li>
 *   <li>{@link #beforeOtherModelLoad} and {@link #afterOtherModelLoad} bracket the load only. Never
 *       hold them across a synthesis or a model call: the generator waits for them.</li>
 * </ol>
 *
 * <p><b>Why waiting for a busy Kitten cannot deadlock.</b> The generator holds the lease and waits
 * until Kitten's engine is gone, with no time limit. Kitten's thread meanwhile works through its
 * queue. A line that finds the engine loaded never touches the gate: it synthesizes and ends. The only
 * place Kitten's thread waits for the lease is its load path, which it enters with NO engine loaded
 * (rule 2), and "no engine loaded" is exactly what ends the generator's wait. So the generator never
 * waits for a thread that waits for the generator: either the queue reaches the release task, or the
 * engine is closed on the way to a load. Both make {@link Probe#kittenLoaded} false. What the wait
 * does cost is time: an analysis-model load that arrives meanwhile waits for Kitten's queue and then
 * for the batch.</p>
 */
public final class BigModelGate
{
    /** What the generator needs to know about the other big models. */
    public interface Probe
    {
        /** The on-device analysis model is in memory. Called outside the gate's monitor. */
        boolean analysisModelLoaded();

        /** The Kitten voice engine is in memory. Must not block. */
        boolean kittenLoaded();

        /**
         * Asks Kitten to free its engine, once, and may wait a short time for it. Called once per
         * acquire, with the lease held. A busy Kitten is still loaded when this returns: the gate then
         * waits on {@link #kittenLoaded} itself. It cannot throw {@link InterruptedException}: when
         * interrupted it returns with the thread's interrupt flag set, and {@link #acquireGenerator}
         * then gives the lease back and throws.
         */
        void releaseKittenBlocking();
    }

    /** Why the generator is waiting before a batch. */
    public enum WaitReason
    {
        /** The on-device analysis model is loaded; generation starts after it is released. */
        ANALYSIS_MODEL,
        /** Another big model is being loaded right now, or another generation batch holds the lease. */
        OTHER_MODEL_LOADING,
        /** The Kitten voice engine is still speaking queued lines; it releases right after them. */
        VOICE_ENGINE,
        /**
         * The phone is too hot to start a batch, or to go on with one. Not a wait of this gate:
         * {@code SoundGenRepository} waits for it BEFORE it asks for the lease (a generator that only
         * cools down keeps no model out of memory), gives the lease back to cool when the phone got hot
         * during the wait for it, and pauses a running batch. It reports all three through the same
         * listener, so the UI words every wait alike.
         */
        COOLING
    }

    public interface WaitListener
    {
        /** Called on the acquiring thread before each wait, so again at every re-check. Must not block. */
        void onWaiting(WaitReason reason);
    }

    private static final long DEFAULT_RECHECK_MILLIS = 2000;

    private static final Object LOCK = new Object();
    /** Written under LOCK; volatile so the UI can read it without the monitor. */
    private static volatile boolean generatorActive;
    /** Loads between "before" and "after". Guarded by LOCK. */
    private static int loadsInProgress;
    /** Every load ever counted. Guarded by LOCK. Tells the generator that a load started since it looked. */
    private static long loadsStarted;
    /** How often a waiting generator asks the analysis model again (its release is not signalled). */
    private static volatile long recheckMillis = DEFAULT_RECHECK_MILLIS;

    private BigModelGate() { }

    /**
     * Takes the lease for one generation batch. Blocks while the analysis model is loaded, while
     * another model is mid-load and while another batch holds the lease. Then marks the generator
     * active, asks a loaded Kitten to release and blocks until it is gone
     * ({@link WaitReason#VOICE_ENGINE}; no time limit, see the class comment). {@code listener} is
     * told why before each wait.
     *
     * <p>Returns with the lease held. Call it BEFORE the {@code try} whose {@code finally} calls
     * {@link #releaseGenerator}, never inside it: when this method throws (interrupted, or the probe
     * failed) the lease is NOT held and must not be released (see the class comment). Never call it on
     * Kitten's engine thread or on {@code CloudLlmRepository}'s thread.</p>
     */
    public static void acquireGenerator(Probe probe, @Nullable WaitListener listener) throws InterruptedException
    {
        for (;;)
        {
            if (Thread.interrupted())
            {
                throw new InterruptedException();
            }
            long loadsSeen;
            boolean busy;
            synchronized (LOCK)
            {
                busy = generatorActive || loadsInProgress > 0;
                loadsSeen = loadsStarted;
            }
            WaitReason reason;
            if (busy)
            {
                // Do not ask a model that may be mid-load: it says "not loaded" until the load ends,
                // and that answer would be stale the moment it does. Wait for the load instead.
                reason = WaitReason.OTHER_MODEL_LOADING;
            }
            else
            {
                boolean analysisLoaded = probe.analysisModelLoaded();   // unlocked: not this class's code
                synchronized (LOCK)
                {
                    if (analysisLoaded)
                    {
                        reason = WaitReason.ANALYSIS_MODEL;
                    }
                    else if (generatorActive || loadsInProgress > 0)
                    {
                        reason = WaitReason.OTHER_MODEL_LOADING;
                    }
                    else if (loadsStarted != loadsSeen)
                    {
                        continue;   // a load started and ended while the probe answered: ask again
                    }
                    else
                    {
                        // No load was in progress at the snapshot and none has started since, so the
                        // probe's "not loaded" still holds.
                        generatorActive = true;
                        break;
                    }
                }
            }
            if (listener != null)
            {
                listener.onWaiting(reason);
            }
            synchronized (LOCK)
            {
                // The analysis model's release is not signalled, so that wait is a timed re-check. The
                // other two end with a notifyAll; they are tested again here because it may have come
                // while the listener ran.
                if (reason == WaitReason.ANALYSIS_MODEL || generatorActive || loadsInProgress > 0)
                {
                    LOCK.wait(recheckMillis);
                }
            }
        }

        // The lease is held: from here no Kitten load can start, so a release cannot be undone.
        boolean acquired = false;
        try
        {
            if (probe.kittenLoaded())
            {
                probe.releaseKittenBlocking();   // asked once: the release is queued on Kitten's thread
                while (probe.kittenLoaded())     // busy: it is released after the lines queued before
                {
                    if (listener != null)
                    {
                        listener.onWaiting(WaitReason.VOICE_ENGINE);
                    }
                    synchronized (LOCK)
                    {
                        LOCK.wait(recheckMillis);   // nothing signals Kitten's release: a timed re-check
                    }
                }
            }
            if (Thread.interrupted())
            {
                throw new InterruptedException();
            }
            acquired = true;
        }
        finally
        {
            if (!acquired)
            {
                releaseGenerator();
            }
        }
    }

    /**
     * Gives the lease back and wakes the loads waiting for it. Call it only after an
     * {@link #acquireGenerator} that RETURNED, from that call's {@code finally}. There is no owner
     * check: called by anyone else it frees the lease under the batch that holds it.
     */
    public static void releaseGenerator()
    {
        synchronized (LOCK)
        {
            generatorActive = false;
            LOCK.notifyAll();
        }
    }

    /**
     * Call right before loading the analysis model or Kitten, on the loading thread, holding no big
     * model. Waits while a generation batch holds the lease, then counts this load as in progress.
     * When it throws, nothing was counted: do not call {@link #afterOtherModelLoad}.
     */
    public static void beforeOtherModelLoad() throws InterruptedException
    {
        synchronized (LOCK)
        {
            while (generatorActive)
            {
                LOCK.wait();
            }
            loadsInProgress++;
            loadsStarted++;
        }
    }

    /**
     * The load counted by {@link #beforeOtherModelLoad} is over, loaded or failed. Always call it in a
     * {@code finally}. An unmatched call is ignored: the count never goes below zero, where it would
     * hide a later load from the generator.
     */
    public static void afterOtherModelLoad()
    {
        synchronized (LOCK)
        {
            if (loadsInProgress > 0)
            {
                loadsInProgress--;
            }
            LOCK.notifyAll();
        }
    }

    /** A generation batch holds the lease (for the UI; any thread). */
    public static boolean isGeneratorActive()
    {
        return generatorActive;
    }

    /** The probe over the real engines. */
    public static Probe defaultProbe()
    {
        return new Probe()
        {
            @Override
            public boolean analysisModelLoaded()
            {
                LocalLlm.Factory f = LocalLlm.get();   // null when no build variant registered a model
                return f != null && f.isLoaded();
            }

            @Override
            public boolean kittenLoaded()
            {
                return KittenTtsRepository.isEngineLoaded();
            }

            @Override
            public void releaseKittenBlocking()
            {
                KittenTtsRepository.releaseEngineBlocking();
            }
        };
    }

    /** Tests only: the production re-check interval is {@value #DEFAULT_RECHECK_MILLIS} ms. */
    static void setRecheckMillisForTest(long millis)
    {
        recheckMillis = millis;
    }

    /** Tests only: no lease, no load in progress, the production re-check interval. */
    static void resetForTest()
    {
        synchronized (LOCK)
        {
            generatorActive = false;
            loadsInProgress = 0;
            recheckMillis = DEFAULT_RECHECK_MILLIS;
            LOCK.notifyAll();
        }
    }
}
