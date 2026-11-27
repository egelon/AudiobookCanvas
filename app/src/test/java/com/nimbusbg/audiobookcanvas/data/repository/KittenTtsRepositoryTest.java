package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class KittenTtsRepositoryTest
{
    @Test
    public void signalsProgressAfterEachPieceAndJoinsWithGaps() throws Exception
    {
        List<String> events = new ArrayList<>();
        AtomicInteger n = new AtomicInteger();
        float[] out = KittenTtsRepository.synthesizeAll(Arrays.asList("a", "b", "c"),
                piece -> {
                    events.add("synth:" + piece);
                    return new float[]{n.incrementAndGet()};
                },
                piecesDone -> events.add("progress:" + piecesDone), 2);
        assertEquals(Arrays.asList("synth:a", "progress:1", "synth:b", "progress:2", "synth:c", "progress:3"), events);
        assertArrayEquals(new float[]{1, 0, 0, 2, 0, 0, 3}, out, 0f);
    }

    @Test
    public void singlePieceHasNoGap() throws Exception
    {
        AtomicInteger progress = new AtomicInteger();
        float[] out = KittenTtsRepository.synthesizeAll(Arrays.asList("only"),
                piece -> new float[]{0.5f, 0.25f}, piecesDone -> progress.incrementAndGet(), 2880);
        assertEquals(1, progress.get());
        assertArrayEquals(new float[]{0.5f, 0.25f}, out, 0f);
    }

    // ---- releaseEngineBlocking (the sound generator asks an idle Kitten to free its memory) ----

    @Test(timeout = 5000)
    public void nothingIsLoadedOnAFreshProcessAndABlockingReleaseReturnsAtOnce()
    {
        assertFalse(KittenTtsRepository.isEngineLoaded());
        KittenTtsRepository.releaseEngineBlocking();
        assertFalse(KittenTtsRepository.isEngineLoaded());
    }

    @Test(timeout = 5000)
    public void awaitReleasedReturnsWhenTheReleaseRan() throws Exception
    {
        CountDownLatch released = new CountDownLatch(1);
        AtomicBoolean loaded = new AtomicBoolean(true);
        Thread engineThread = new Thread(() -> {
            loaded.set(false);
            released.countDown();
        });
        engineThread.start();
        // A poll far longer than the test: only the latch can end this wait in time.
        assertTrue(KittenTtsRepository.awaitReleased(released, () -> true, 30_000, 30_000));
        engineThread.join();
    }

    /** The engine thread closed the engine itself and is stuck before the queued release. */
    @Test(timeout = 5000)
    public void awaitReleasedReturnsWhenTheEngineIsGoneThoughTheReleaseNeverRan()
    {
        AtomicInteger asked = new AtomicInteger();
        assertTrue(KittenTtsRepository.awaitReleased(new CountDownLatch(1),
                () -> asked.incrementAndGet() < 3, 30_000, 10));
    }

    @Test(timeout = 5000)
    public void awaitReleasedGivesUpAfterTheTimeout()
    {
        assertFalse(KittenTtsRepository.awaitReleased(new CountDownLatch(1), () -> true, 100, 10));
    }

    @Test(timeout = 5000)
    public void awaitReleasedKeepsAnInterrupt()
    {
        Thread.currentThread().interrupt();
        assertFalse(KittenTtsRepository.awaitReleased(new CountDownLatch(1), () -> true, 30_000, 10));
        assertTrue("the interrupt was swallowed", Thread.interrupted());
    }
}
