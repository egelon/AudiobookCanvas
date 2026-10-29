package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.relations.BlockStateSummary;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** JVM tests for the shelf's chunk-state → status rules. */
public class ShelfStatusTest
{
    private static final int PROJECT = 2;

    private static BlockStateSummary row(BlockState state, int count, long bytes)
    {
        return new BlockStateSummary(PROJECT, state, count, bytes);
    }

    @Test
    public void noChunksIsNotStarted()
    {
        ShelfStatus status = ShelfStatus.of(PROJECT, new ArrayList<>());
        assertEquals(ShelfStatus.Kind.NOT_STARTED, status.kind);
        assertEquals(0, status.total);
        assertEquals(0, status.segments.size());
    }

    @Test
    public void nullRowsAreNotStarted()
    {
        assertEquals(ShelfStatus.Kind.NOT_STARTED, ShelfStatus.of(PROJECT, null).kind);
    }

    @Test
    public void onlyUnrequestedChunksIsNotStarted()
    {
        ShelfStatus status = ShelfStatus.of(PROJECT, Arrays.asList(row(BlockState.NOT_REQUESTED, 5, 43464)));
        assertEquals(ShelfStatus.Kind.NOT_STARTED, status.kind);
        assertEquals(5, status.total);
        assertEquals(0, status.processed);
    }

    @Test
    public void partlyProcessedIsInProgressWithCounts()
    {
        // The "Arthas" case: chunks 1-3 done (both done states count), 4-5 never requested.
        ShelfStatus status = ShelfStatus.of(PROJECT, Arrays.asList(
                row(BlockState.NOT_REVIEWED, 2, 19241),
                row(BlockState.REVIEWED, 1, 9568),
                row(BlockState.NOT_REQUESTED, 2, 14655)));
        assertEquals(ShelfStatus.Kind.IN_PROGRESS, status.kind);
        assertEquals(3, status.processed);
        assertEquals(5, status.total);
    }

    @Test
    public void waitingChunkIsProcessing()
    {
        ShelfStatus status = ShelfStatus.of(PROJECT, Arrays.asList(
                row(BlockState.NOT_REVIEWED, 3, 300),
                row(BlockState.WAITING_RESPONSE, 1, 100),
                row(BlockState.NOT_REQUESTED, 1, 100)));
        assertEquals(ShelfStatus.Kind.PROCESSING, status.kind);
    }

    @Test
    public void anyErrorWinsOverProcessing()
    {
        ShelfStatus status = ShelfStatus.of(PROJECT, Arrays.asList(
                row(BlockState.WAITING_RESPONSE, 1, 100),
                row(BlockState.ERROR, 2, 200)));
        assertEquals(ShelfStatus.Kind.ERROR, status.kind);
        assertEquals(2, status.failed);
    }

    @Test
    public void allDoneIsProcessed()
    {
        ShelfStatus status = ShelfStatus.of(PROJECT, Arrays.asList(
                row(BlockState.NOT_REVIEWED, 4, 400),
                row(BlockState.REVIEWED, 1, 100)));
        assertEquals(ShelfStatus.Kind.PROCESSED, status.kind);
        assertEquals(5, status.processed);
    }

    @Test
    public void otherProjectsRowsAreIgnored()
    {
        List<BlockStateSummary> rows = Arrays.asList(
                new BlockStateSummary(PROJECT + 1, BlockState.ERROR, 9, 900),
                row(BlockState.NOT_REVIEWED, 1, 100));
        ShelfStatus status = ShelfStatus.of(PROJECT, rows);
        assertEquals(ShelfStatus.Kind.PROCESSED, status.kind);
        assertEquals(1, status.total);
    }

    @Test
    public void segmentsAreOrderedAndSizedByBytes()
    {
        ShelfStatus status = ShelfStatus.of(PROJECT, Arrays.asList(
                row(BlockState.NOT_REQUESTED, 2, 14655),
                row(BlockState.ERROR, 1, 50),
                row(BlockState.NOT_REVIEWED, 3, 28809)));
        assertEquals(3, status.segments.size());
        assertEquals(ShelfStatus.Kind.PROCESSED, status.segments.get(0).kind);
        assertEquals(28809, status.segments.get(0).byteLength);
        assertEquals(ShelfStatus.Kind.ERROR, status.segments.get(1).kind);
        assertEquals(ShelfStatus.Kind.NOT_STARTED, status.segments.get(2).kind);
        assertEquals(14655, status.segments.get(2).byteLength);
    }
}
