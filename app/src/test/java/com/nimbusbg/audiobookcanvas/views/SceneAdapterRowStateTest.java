package com.nimbusbg.audiobookcanvas.views;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.views.SceneAdapter.RowState;

import org.junit.Test;

/**
 * The pure rules behind a scene row: which state its pill shows ({@link SceneAdapter#rowState})
 * and the chunk count its "waiting for the genre" caption says ({@link SceneAdapter#deferredChunk}).
 */
public class SceneAdapterRowStateTest
{
    // rowState(running, jobWaits, soundsDeferred, ready, reviewed, failed)

    @Test
    public void aRunningJob_showsGenerating_orWaitingWhileItWaits_whateverElseIsTrue()
    {
        assertEquals(RowState.GENERATING, SceneAdapter.rowState(true, false, false, true, false, false));
        assertEquals(RowState.GENERATING, SceneAdapter.rowState(true, false, true, true, true, false));
        assertEquals(RowState.WAITING_JOB, SceneAdapter.rowState(true, true, false, true, false, false));
        assertEquals(RowState.WAITING_JOB, SceneAdapter.rowState(true, true, true, true, true, false));
    }

    @Test
    public void aReadySceneHeldBackForTheGenre_showsWaiting_reviewedOrNot()
    {
        assertEquals(RowState.WAITING_GENRE, SceneAdapter.rowState(false, false, true, true, false, false));
        assertEquals(RowState.WAITING_GENRE, SceneAdapter.rowState(false, false, true, true, true, false));
    }

    @Test
    public void aSceneStillBeingExtracted_isNotHeldBackForTheGenre()
    {
        assertEquals(RowState.EXTRACTING, SceneAdapter.rowState(false, false, true, false, false, false));
    }

    @Test
    public void withNothingRunningOrHeldBack_theReviewStatesAreAsBefore()
    {
        assertEquals(RowState.REVIEWED, SceneAdapter.rowState(false, false, false, true, true, false));
        assertEquals(RowState.REVIEWED, SceneAdapter.rowState(false, false, false, false, true, false));
        assertEquals(RowState.NEEDS_REVIEW, SceneAdapter.rowState(false, false, false, true, false, false));
        assertEquals(RowState.EXTRACTING, SceneAdapter.rowState(false, false, false, false, false, false));
    }

    /** A wait flag without a running job means nothing: only a running job can wait. */
    @Test
    public void jobWaits_isIgnoredWithoutARunningJob()
    {
        assertEquals(RowState.NEEDS_REVIEW, SceneAdapter.rowState(false, true, false, true, false, false));
    }

    /** A premium failure stored on the scene shows FAILED while nothing runs for it, over every idle state. */
    @Test
    public void rowState_failedShownWhenIdle()
    {
        assertEquals(RowState.FAILED, SceneAdapter.rowState(false, false, false, true, false, true));
        assertEquals(RowState.FAILED, SceneAdapter.rowState(false, false, false, true, true, true));
        assertEquals(RowState.FAILED, SceneAdapter.rowState(false, false, true, true, false, true));
        assertEquals(RowState.FAILED, SceneAdapter.rowState(false, false, false, false, false, true));
    }

    /** A job running again for a failed scene shows what it does, not the old failure. */
    @Test
    public void rowState_runningBeatsFailed()
    {
        assertEquals(RowState.GENERATING, SceneAdapter.rowState(true, false, false, true, false, true));
        assertEquals(RowState.WAITING_JOB, SceneAdapter.rowState(true, true, false, true, true, true));
    }

    @Test
    public void deferredChunk_isTheProcessedCount_neverPastTheChunksNeeded_neverNegative()
    {
        assertEquals(1, SceneAdapter.deferredChunk(1, 3));
        assertEquals(2, SceneAdapter.deferredChunk(2, 3));
        assertEquals(3, SceneAdapter.deferredChunk(3, 3));
        assertEquals(3, SceneAdapter.deferredChunk(7, 3));
        assertEquals(0, SceneAdapter.deferredChunk(-1, 3));
    }
}
