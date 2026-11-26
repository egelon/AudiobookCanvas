package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
}
