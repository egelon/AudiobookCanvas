package com.nimbusbg.audiobookcanvas.util;

import java.util.function.Consumer;

/**
 * When the processing service, and with it the wake lock, stops after an extraction run has ended.
 * One rule for every end that is not the user's Stop: the run finished, or it halted on a chunk that
 * ran out of retries.
 *
 * <p>With automatic scene audio on, the scene jobs queued during the run outlive it, and the end of
 * the run is exactly when most of their work begins: the on-device analysis model is released there,
 * which is what sound generation and every job behind it waited for. So the service stays until the
 * scene-job queue is idle. Without it, the phone sleeps with the screen off and a generation batch
 * stalls holding the big-model lease and its memory.</p>
 *
 * <p>Pure: no Android types, so the rule is JVM-tested ({@code ProcessingServiceStopTest}).</p>
 */
public final class ProcessingServiceStop
{
    private ProcessingServiceStop() {}

    /**
     * Stops the service now, or once the queued scene audio has finished.
     *
     * @param autoGenerateAudio the user's "generate audio automatically" setting: only then did the
     *                          run queue scene audio of its own
     * @param runWhenIdle       registers a one-shot callback for "no scene job queued or running"
     *                          ({@code SceneAudioOrchestrator.runWhenIdle}); it may run the callback
     *                          at once, on this thread. Call this method only AFTER the run's last
     *                          enqueue, or the callback fires on a queue that is about to fill
     * @param stopService       stops the service. It may run much later, on a scene-job thread, when
     *                          the caller is long gone: it must capture nothing but the Application
     * @return true when the stop now waits for the queue (it may already have run)
     */
    public static boolean afterQueuedAudio(boolean autoGenerateAudio, Consumer<Runnable> runWhenIdle,
                                           Runnable stopService)
    {
        if (!autoGenerateAudio)
        {
            stopService.run();
            return false;
        }
        final int generation = RunGeneration.current();
        runWhenIdle.accept(() -> {
            // A newer run (any project) owns the service now: do not kill its wake lock.
            if (RunGeneration.isCurrent(generation))
            {
                stopService.run();
            }
        });
        return true;
    }
}
