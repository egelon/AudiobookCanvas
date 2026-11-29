package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.nimbusbg.audiobookcanvas.data.extraction.LlmClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The big-model lease: sound generation never runs beside the on-device analysis model or Kitten.
 * Plain JVM threads and latches; the re-check interval is shortened so every test is quick.
 */
public class BigModelGateTest
{
    /** "Still blocked" is asserted by a latch NOT opening within this long. */
    private static final long STILL_BLOCKED_MS = 300;
    private static final long SOON_MS = 2000;

    private final List<Thread> threads = Collections.synchronizedList(new ArrayList<>());

    @Before
    public void setUp()
    {
        BigModelGate.resetForTest();
        BigModelGate.setRecheckMillisForTest(50);
    }

    @After
    public void tearDown()
    {
        for (Thread t : threads)
        {
            t.interrupt();
        }
        BigModelGate.resetForTest();
        LocalLlm.register(null);
    }

    // ---- fakes ---------------------------------------------------------------------------------

    private static class FakeProbe implements BigModelGate.Probe
    {
        volatile boolean analysisLoaded;
        volatile boolean kittenLoaded;
        final AtomicInteger analysisProbes = new AtomicInteger();
        final AtomicInteger releases = new AtomicInteger();

        @Override
        public boolean analysisModelLoaded()
        {
            analysisProbes.incrementAndGet();
            return analysisLoaded;
        }

        @Override
        public boolean kittenLoaded()
        {
            return kittenLoaded;
        }

        @Override
        public void releaseKittenBlocking()
        {
            releases.incrementAndGet();
            kittenLoaded = false;
        }
    }

    /** Records every reason it is told. */
    private static final class Reasons implements BigModelGate.WaitListener
    {
        final List<BigModelGate.WaitReason> seen = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void onWaiting(BigModelGate.WaitReason reason)
        {
            seen.add(reason);
        }
    }

    /** A thread calling {@code acquireGenerator}. */
    private final class Acquirer
    {
        final CountDownLatch done = new CountDownLatch(1);
        volatile Throwable error;
        final Thread thread;

        Acquirer(BigModelGate.Probe probe, BigModelGate.WaitListener listener)
        {
            thread = new Thread(() -> {
                try
                {
                    BigModelGate.acquireGenerator(probe, listener);
                }
                catch (Throwable t)
                {
                    error = t;
                }
                finally
                {
                    done.countDown();
                }
            }, "test-generator");
            start(thread);
        }

        boolean finishedWithin(long millis) throws InterruptedException
        {
            return done.await(millis, TimeUnit.MILLISECONDS);
        }
    }

    /** A thread loading another big model: before → (held until {@link #finish}) → after. */
    private final class Loader
    {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch mayFinish = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);

        Loader()
        {
            start(new Thread(() -> {
                try
                {
                    BigModelGate.beforeOtherModelLoad();
                }
                catch (InterruptedException e)
                {
                    return;
                }
                try
                {
                    entered.countDown();
                    mayFinish.await();
                }
                catch (InterruptedException e)
                {
                    // fall through to the finally, as production code does
                }
                finally
                {
                    BigModelGate.afterOtherModelLoad();
                    done.countDown();
                }
            }, "test-loader"));
        }

        void finish()
        {
            mayFinish.countDown();
        }
    }

    private void start(Thread t)
    {
        t.setDaemon(true);
        threads.add(t);
        t.start();
    }

    // ---- the brief's five ----------------------------------------------------------------------

    @Test(timeout = 5000)
    public void waitsWhileAnalysisModelLoaded() throws Exception
    {
        FakeProbe probe = new FakeProbe();
        probe.analysisLoaded = true;
        Reasons reasons = new Reasons();

        Acquirer a = new Acquirer(probe, reasons);
        assertFalse("acquired beside a loaded analysis model", a.finishedWithin(STILL_BLOCKED_MS));
        assertFalse(BigModelGate.isGeneratorActive());

        probe.analysisLoaded = false;
        assertTrue("not acquired after the model was released", a.finishedWithin(SOON_MS));
        assertNull(a.error);
        assertTrue(BigModelGate.isGeneratorActive());
        assertTrue(reasons.seen.contains(BigModelGate.WaitReason.ANALYSIS_MODEL));
        assertFalse(reasons.seen.contains(BigModelGate.WaitReason.OTHER_MODEL_LOADING));
    }

    @Test(timeout = 5000)
    public void releasesIdleKittenOnAcquire() throws Exception
    {
        FakeProbe probe = new FakeProbe();
        probe.kittenLoaded = true;
        Reasons reasons = new Reasons();

        BigModelGate.acquireGenerator(probe, reasons);

        assertEquals(1, probe.releases.get());
        assertTrue(BigModelGate.isGeneratorActive());
        assertTrue("nothing to wait for", reasons.seen.isEmpty());
    }

    @Test(timeout = 5000)
    public void otherLoadWaitsForGenerator() throws Exception
    {
        BigModelGate.acquireGenerator(new FakeProbe(), null);

        Loader loader = new Loader();
        assertFalse("a big model started loading beside the generator",
                loader.entered.await(STILL_BLOCKED_MS, TimeUnit.MILLISECONDS));

        BigModelGate.releaseGenerator();
        assertFalse(BigModelGate.isGeneratorActive());
        assertTrue(loader.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        loader.finish();
        assertTrue(loader.done.await(SOON_MS, TimeUnit.MILLISECONDS));
    }

    @Test(timeout = 5000)
    public void generatorWaitsForInFlightOtherLoad() throws Exception
    {
        Loader loader = new Loader();
        assertTrue(loader.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        Reasons reasons = new Reasons();

        Acquirer a = new Acquirer(new FakeProbe(), reasons);
        assertFalse("acquired while another model was mid-load", a.finishedWithin(STILL_BLOCKED_MS));
        assertFalse(BigModelGate.isGeneratorActive());

        loader.finish();
        assertTrue(a.finishedWithin(SOON_MS));
        assertNull(a.error);
        assertTrue(BigModelGate.isGeneratorActive());
        assertTrue(reasons.seen.contains(BigModelGate.WaitReason.OTHER_MODEL_LOADING));
    }

    @Test(timeout = 5000)
    public void afterOtherModelLoadBalancesOnException() throws Exception
    {
        // Two "after"s with no "before" (a broken caller). Were the count allowed below zero, the
        // real load below would bring it back to zero and the generator would run beside it.
        BigModelGate.afterOtherModelLoad();
        BigModelGate.afterOtherModelLoad();

        Loader loader = new Loader();
        assertTrue(loader.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        Acquirer a = new Acquirer(new FakeProbe(), null);
        assertFalse("the load in progress was not counted", a.finishedWithin(STILL_BLOCKED_MS));

        loader.finish();
        assertTrue(a.finishedWithin(SOON_MS));
        assertTrue(BigModelGate.isGeneratorActive());
    }

    // ---- races and failure paths ---------------------------------------------------------------

    /**
     * The probes run outside the gate's monitor, so a load can start AND finish between "the analysis
     * model is not loaded" and the generator going active. The gate must notice and ask again.
     */
    @Test(timeout = 5000)
    public void aLoadThatFinishedDuringTheProbeIsSeen() throws Exception
    {
        FakeProbe probe = new FakeProbe()
        {
            @Override
            public boolean analysisModelLoaded()
            {
                if (analysisProbes.incrementAndGet() == 1)
                {
                    try
                    {
                        BigModelGate.beforeOtherModelLoad();
                        analysisLoaded = true;      // the model got loaded right after we answered
                        BigModelGate.afterOtherModelLoad();
                    }
                    catch (InterruptedException e)
                    {
                        throw new AssertionError(e);
                    }
                    return false;                   // the stale answer
                }
                return analysisLoaded;
            }
        };

        Acquirer a = new Acquirer(probe, null);
        assertFalse("acquired on a stale 'not loaded' answer", a.finishedWithin(STILL_BLOCKED_MS));
        assertFalse(BigModelGate.isGeneratorActive());

        probe.analysisLoaded = false;
        assertTrue(a.finishedWithin(SOON_MS));
        assertTrue(BigModelGate.isGeneratorActive());
    }

    /**
     * The other stale answer: the load was ALREADY in flight when the generator looked (so no new
     * load starts), the model answers "not loaded" because it is not resident yet, and the load then
     * finishes before the lease is taken. The generator must not ask a model that is mid-load at all.
     */
    @Test(timeout = 5000)
    public void aLoadInFlightBeforeTheProbeThatFinishesMeanwhileIsSeen() throws Exception
    {
        Loader load = new Loader();
        assertTrue(load.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        AtomicBoolean askedDuringTheLoad = new AtomicBoolean();
        FakeProbe probe = new FakeProbe()
        {
            @Override
            public boolean analysisModelLoaded()
            {
                analysisProbes.incrementAndGet();
                if (load.mayFinish.getCount() > 0)   // not "done": that opens only after the gate was told
                {
                    // Asked while the load is in flight: it finishes right after this answer is made.
                    askedDuringTheLoad.set(true);
                    analysisLoaded = true;
                    load.finish();
                    try
                    {
                        load.done.await();
                    }
                    catch (InterruptedException e)
                    {
                        throw new AssertionError(e);
                    }
                    return false;               // the stale answer
                }
                return analysisLoaded;
            }
        };
        Reasons reasons = new Reasons();

        Acquirer a = new Acquirer(probe, reasons);
        assertFalse("acquired beside a model whose load was in flight", a.finishedWithin(STILL_BLOCKED_MS));
        assertFalse(BigModelGate.isGeneratorActive());
        assertFalse("asked the analysis model while it was mid-load", askedDuringTheLoad.get());
        assertTrue(reasons.seen.contains(BigModelGate.WaitReason.OTHER_MODEL_LOADING));

        probe.analysisLoaded = true;            // the load finishes: the model is resident
        load.finish();
        assertTrue(load.done.await(SOON_MS, TimeUnit.MILLISECONDS));
        assertFalse("acquired beside the freshly loaded model", a.finishedWithin(STILL_BLOCKED_MS));
        assertFalse(BigModelGate.isGeneratorActive());
        assertTrue(reasons.seen.contains(BigModelGate.WaitReason.ANALYSIS_MODEL));

        probe.analysisLoaded = false;
        assertTrue(a.finishedWithin(SOON_MS));
        assertNull(a.error);
        assertTrue(BigModelGate.isGeneratorActive());
    }

    @Test(timeout = 5000)
    public void aSecondGeneratorWaitsForTheFirst() throws Exception
    {
        BigModelGate.acquireGenerator(new FakeProbe(), null);

        Acquirer second = new Acquirer(new FakeProbe(), null);
        assertFalse("two generators held the lease at once", second.finishedWithin(STILL_BLOCKED_MS));

        BigModelGate.releaseGenerator();
        assertTrue(second.finishedWithin(SOON_MS));
        assertTrue(BigModelGate.isGeneratorActive());
    }

    @Test(timeout = 5000)
    public void interruptWhileWaitingThrowsAndLeavesTheGateFree() throws Exception
    {
        FakeProbe probe = new FakeProbe();
        probe.analysisLoaded = true;
        Reasons reasons = new Reasons();
        Acquirer a = new Acquirer(probe, reasons);
        assertFalse(a.finishedWithin(STILL_BLOCKED_MS));

        a.thread.interrupt();
        assertTrue(a.finishedWithin(SOON_MS));
        assertTrue("expected InterruptedException, got " + a.error, a.error instanceof InterruptedException);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    @Test(timeout = 5000)
    public void interruptWhileAnOtherLoadWaitsThrowsAndCountsNothing() throws Exception
    {
        BigModelGate.acquireGenerator(new FakeProbe(), null);
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread loader = new Thread(() -> {
            try
            {
                BigModelGate.beforeOtherModelLoad();
            }
            catch (InterruptedException e)
            {
                interrupted.set(true);
            }
            done.countDown();
        });
        start(loader);
        assertFalse(done.await(STILL_BLOCKED_MS, TimeUnit.MILLISECONDS));

        loader.interrupt();
        assertTrue(done.await(SOON_MS, TimeUnit.MILLISECONDS));
        assertTrue(interrupted.get());

        // The interrupted load was never counted: the next generator is not held up by it.
        BigModelGate.releaseGenerator();
        Acquirer next = new Acquirer(new FakeProbe(), null);
        assertTrue(next.finishedWithin(SOON_MS));
    }

    @Test(timeout = 5000)
    public void aFailedKittenReleaseGivesTheLeaseBack() throws Exception
    {
        FakeProbe probe = new FakeProbe()
        {
            @Override
            public void releaseKittenBlocking()
            {
                throw new IllegalStateException("boom");
            }
        };
        probe.kittenLoaded = true;

        try
        {
            BigModelGate.acquireGenerator(probe, null);
            throw new AssertionError("expected the probe's exception");
        }
        catch (IllegalStateException expected)
        {
            assertEquals("boom", expected.getMessage());
        }
        assertFalse("a failed acquire kept the lease", BigModelGate.isGeneratorActive());

        // And loads are not left blocked behind it.
        Loader loader = new Loader();
        assertTrue(loader.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        loader.finish();
    }

    /** {@code releaseKittenBlocking} cannot throw InterruptedException: it leaves the flag set. */
    @Test(timeout = 5000)
    public void anInterruptDuringTheKittenReleaseThrowsAndGivesTheLeaseBack() throws Exception
    {
        FakeProbe probe = new FakeProbe()
        {
            @Override
            public void releaseKittenBlocking()
            {
                Thread.currentThread().interrupt();
            }
        };
        probe.kittenLoaded = true;

        Acquirer a = new Acquirer(probe, null);
        assertTrue(a.finishedWithin(SOON_MS));
        assertTrue("expected InterruptedException, got " + a.error, a.error instanceof InterruptedException);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    // ---- a busy Kitten ---------------------------------------------------------------------------

    /** Kitten is speaking another scene's lines: the release sits behind them on its thread. */
    private static final class BusyKitten extends FakeProbe
    {
        BusyKitten()
        {
            kittenLoaded = true;
        }

        @Override
        public void releaseKittenBlocking()
        {
            releases.incrementAndGet();     // asked, but not released yet
        }
    }

    @Test(timeout = 5000)
    public void waitsForABusyKittenToRelease() throws Exception
    {
        BusyKitten probe = new BusyKitten();
        Reasons reasons = new Reasons();

        Acquirer a = new Acquirer(probe, reasons);
        // Six re-check intervals: far longer than one release attempt.
        assertFalse("acquired beside a loaded Kitten", a.finishedWithin(STILL_BLOCKED_MS));
        // A copy: the acquirer is still waiting, and adds a reason at every re-check.
        assertTrue("re-checks were not reported: " + reasons.seen,
                Collections.frequency(new ArrayList<>(reasons.seen), BigModelGate.WaitReason.VOICE_ENGINE) >= 2);
        // The lease is already held while it waits: nothing else may load meanwhile.
        Loader loader = new Loader();
        assertFalse("a model loaded while the generator waited for Kitten",
                loader.entered.await(STILL_BLOCKED_MS, TimeUnit.MILLISECONDS));
        assertFalse(a.finishedWithin(1));

        probe.kittenLoaded = false;         // Kitten's thread reached the release
        assertTrue(a.finishedWithin(SOON_MS));
        assertNull(a.error);
        assertTrue(BigModelGate.isGeneratorActive());
        assertEquals("the release must be asked for once, not at every re-check", 1, probe.releases.get());
        assertFalse(reasons.seen.contains(BigModelGate.WaitReason.ANALYSIS_MODEL));
        assertFalse(reasons.seen.contains(BigModelGate.WaitReason.OTHER_MODEL_LOADING));

        BigModelGate.releaseGenerator();
        assertTrue(loader.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        loader.finish();
    }

    @Test(timeout = 5000)
    public void interruptWhileWaitingForABusyKittenThrowsAndGivesTheLeaseBack() throws Exception
    {
        Acquirer a = new Acquirer(new BusyKitten(), null);
        assertFalse(a.finishedWithin(STILL_BLOCKED_MS));

        a.thread.interrupt();
        assertTrue(a.finishedWithin(SOON_MS));
        assertTrue("expected InterruptedException, got " + a.error, a.error instanceof InterruptedException);
        assertFalse(BigModelGate.isGeneratorActive());
    }

    // ---- the Kitten deadlock hazard ------------------------------------------------------------

    /**
     * A Kitten load that arrives while the generator holds the lease blocks ON Kitten's engine thread.
     * It has no engine loaded there, so the generator asks for no release (a release would queue
     * behind the blocked load and never run).
     */
    @Test(timeout = 5000)
    public void aKittenLoadBlockedOnTheGateNeedsNoRelease() throws Exception
    {
        FakeProbe probe = new FakeProbe();     // Kitten not loaded
        BigModelGate.acquireGenerator(probe, null);

        Loader kittenLoad = new Loader();
        assertFalse(kittenLoad.entered.await(STILL_BLOCKED_MS, TimeUnit.MILLISECONDS));
        assertEquals("asked an unloaded Kitten to release", 0, probe.releases.get());

        BigModelGate.releaseGenerator();
        assertTrue(kittenLoad.entered.await(SOON_MS, TimeUnit.MILLISECONDS));
        kittenLoad.finish();
    }

    /**
     * The worst ordering, on a model of Kitten's single engine thread: Kitten is loaded when the
     * generator looks, but a task already queued ahead of the release closes the engine (its model
     * directory changed) and then blocks on the gate to reload. The release can never run until the
     * generator lets go, so the generator must not wait for it: seeing the engine gone is enough.
     */
    @Test(timeout = 5000)
    public void aReleaseQueuedBehindABlockedKittenReloadDoesNotDeadlock() throws Exception
    {
        ExecutorService kittenThread = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-kitten");
            t.setDaemon(true);
            threads.add(t);
            return t;
        });
        AtomicBoolean engineLoaded = new AtomicBoolean(true);
        CountDownLatch reloaded = new CountDownLatch(1);
        CountDownLatch releaseRan = new CountDownLatch(1);
        AtomicBoolean releasedInTime = new AtomicBoolean();
        BigModelGate.Probe probe = new BigModelGate.Probe()
        {
            @Override
            public boolean analysisModelLoaded()
            {
                return false;
            }

            @Override
            public boolean kittenLoaded()
            {
                return engineLoaded.get();
            }

            @Override
            public void releaseKittenBlocking()
            {
                // Queued first: the reload (close, then wait for the generator, then load).
                kittenThread.execute(() -> {
                    engineLoaded.set(false);
                    try
                    {
                        BigModelGate.beforeOtherModelLoad();
                    }
                    catch (InterruptedException e)
                    {
                        return;
                    }
                    try
                    {
                        engineLoaded.set(true);
                    }
                    finally
                    {
                        BigModelGate.afterOtherModelLoad();
                        reloaded.countDown();
                    }
                });
                // Queued behind it: the release, exactly as releaseEngineBlocking posts it.
                CountDownLatch released = new CountDownLatch(1);
                kittenThread.execute(() -> {
                    engineLoaded.set(false);
                    released.countDown();
                    releaseRan.countDown();
                });
                releasedInTime.set(KittenTtsRepository.awaitReleased(released, engineLoaded::get, 30_000, 10));
            }
        };

        // Would sit out the whole 30 s (and fail this test's timeout) if it waited for the release.
        BigModelGate.acquireGenerator(probe, null);

        assertTrue(releasedInTime.get());
        assertTrue(BigModelGate.isGeneratorActive());
        assertFalse("Kitten reloaded beside the generator", engineLoaded.get());
        assertEquals("the release ran ahead of the blocked reload", 1, releaseRan.getCount());

        BigModelGate.releaseGenerator();
        assertTrue(reloaded.await(SOON_MS, TimeUnit.MILLISECONDS));
        assertTrue(releaseRan.await(SOON_MS, TimeUnit.MILLISECONDS));
        kittenThread.shutdownNow();
    }

    // ---- the production probe ------------------------------------------------------------------

    @Test
    public void defaultProbeSaysNothingIsLoadedWhenNoModelIsRegistered()
    {
        LocalLlm.register(null);
        BigModelGate.Probe probe = BigModelGate.defaultProbe();

        assertFalse(probe.analysisModelLoaded());
        assertFalse(probe.kittenLoaded());
    }

    @Test
    public void defaultProbeFollowsTheRegisteredAnalysisModel()
    {
        AtomicBoolean loaded = new AtomicBoolean(true);
        LocalLlm.register(new LocalLlm.Factory()
        {
            @Override public boolean isAvailable(Context c) { return true; }
            @Override public String describe(Context c) { return "fake"; }
            @Override public LlmClient open(Context c) { return null; }
            @Override public void release() { }
            @Override public boolean isLoaded() { return loaded.get(); }
        });
        BigModelGate.Probe probe = BigModelGate.defaultProbe();

        assertTrue(probe.analysisModelLoaded());
        loaded.set(false);
        assertFalse(probe.analysisModelLoaded());
    }
}
