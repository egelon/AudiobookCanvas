package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

public class IdleNotifierTest
{
    @Test
    public void runsImmediatelyWhenIdle()
    {
        IdleNotifier n = new IdleNotifier();
        AtomicInteger runs = new AtomicInteger();
        n.runWhenIdle(runs::incrementAndGet);
        assertEquals(1, runs.get());
    }

    @Test
    public void runsOnceWhenLastJobFinishes()
    {
        IdleNotifier n = new IdleNotifier();
        AtomicInteger runs = new AtomicInteger();
        n.jobStarted();
        n.jobStarted();
        n.runWhenIdle(runs::incrementAndGet);
        assertEquals(0, runs.get());
        n.jobFinished();
        assertEquals(0, runs.get());
        n.jobFinished();
        assertEquals(1, runs.get());
    }

    @Test
    public void laterJobsDoNotRerunCallback()
    {
        IdleNotifier n = new IdleNotifier();
        AtomicInteger runs = new AtomicInteger();
        n.jobStarted();
        n.runWhenIdle(runs::incrementAndGet);
        n.jobFinished();
        n.jobStarted();
        n.jobFinished();
        assertEquals(1, runs.get());
    }

    @Test
    public void extraFinishDoesNotGoNegative()
    {
        IdleNotifier n = new IdleNotifier();
        AtomicInteger runs = new AtomicInteger();
        n.jobFinished();
        n.jobStarted();
        n.runWhenIdle(runs::incrementAndGet);
        assertEquals(0, runs.get());
        n.jobFinished();
        assertEquals(1, runs.get());
    }
}
