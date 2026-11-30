package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.util.ProcessingServiceStop;
import com.nimbusbg.audiobookcanvas.util.RunGeneration;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * When the processing service (and its wake lock) stops after an extraction run has ended:
 * {@link ProcessingServiceStop#afterQueuedAudio}, the one rule for a run that finished and for one
 * that halted on a failed chunk. Pure JVM. It lives in this package for the real
 * {@link IdleNotifier}, the scene-job queue's idle signal ({@code SceneAudioOrchestrator.runWhenIdle}).
 */
public class ProcessingServiceStopTest
{
    private final IdleNotifier sceneJobs = new IdleNotifier();
    private final AtomicInteger stops = new AtomicInteger();

    private void runEnds(boolean autoGenerateAudio)
    {
        ProcessingServiceStop.afterQueuedAudio(autoGenerateAudio, sceneJobs::runWhenIdle, stops::incrementAndGet);
    }

    /**
     * The halt that started this: a chunk ran out of retries while scene audio was queued (with
     * on-device analysis every queued job has been waiting for the model, so all of it starts now;
     * with a cloud model a daily-quota halt leaves a generation backlog). The service must outlive
     * that audio, or the batch stalls with the screen off, holding the lease.
     */
    @Test
    public void withQueuedSceneAudioTheServiceStopsOnlyWhenTheLastJobEnds()
    {
        RunGeneration.next();
        sceneJobs.jobStarted();
        sceneJobs.jobStarted();

        runEnds(true);

        assertEquals("stopped under the queued scene audio", 0, stops.get());
        sceneJobs.jobFinished();
        assertEquals("one job is still running", 0, stops.get());
        sceneJobs.jobFinished();
        assertEquals(1, stops.get());
    }

    @Test
    public void withNothingQueuedTheServiceStopsAtOnce()
    {
        RunGeneration.next();

        runEnds(true);

        assertEquals(1, stops.get());
    }

    /** Auto-generate off: scene audio is the user's own Generate, which never had the service. */
    @Test
    public void withoutAutomaticAudioTheServiceStopsAtOnce_evenBesideARunningJob()
    {
        RunGeneration.next();
        sceneJobs.jobStarted();

        runEnds(false);

        assertEquals(1, stops.get());
        sceneJobs.jobFinished();
        assertEquals("and nothing was left waiting for the queue", 1, stops.get());
    }

    /** The user retried (or opened another book) before the audio ended: the service is that run's now. */
    @Test
    public void aStopDeferredByAnEarlierRunDoesNothingOnceANewerRunHasStarted()
    {
        RunGeneration.next();
        sceneJobs.jobStarted();
        runEnds(true);

        RunGeneration.next();   // what startProcessingService does
        sceneJobs.jobFinished();

        assertEquals("the earlier run's stop killed the newer run's service", 0, stops.get());
    }

    /** One deferred stop per end of a run: a second end (a halt after a retry) registers its own. */
    @Test
    public void eachEndOfARunStopsOnce()
    {
        RunGeneration.next();
        sceneJobs.jobStarted();
        runEnds(true);
        sceneJobs.jobFinished();
        assertEquals(1, stops.get());

        sceneJobs.jobStarted();
        sceneJobs.jobFinished();

        assertEquals("the stop is one-shot", 1, stops.get());
    }
}
