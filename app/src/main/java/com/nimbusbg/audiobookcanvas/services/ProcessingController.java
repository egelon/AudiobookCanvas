package com.nimbusbg.audiobookcanvas.services;

import android.os.Handler;
import android.os.Looper;

/**
 * Tiny process-wide bridge so the {@link ProcessingService}'s notification "Stop" action can
 * stop the actual processing driver (which lives in {@code ProcessTextFileViewModel}, not in
 * the service). The ViewModel registers a stop handler while a run is active; the service's
 * Stop action invokes it on the main thread.
 */
public final class ProcessingController {

    private static volatile Runnable stopHandler;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ProcessingController() {}

    /** Called by the ViewModel when a run starts. */
    public static void setStopHandler(Runnable handler) {
        stopHandler = handler;
    }

    /** Called by the ViewModel when it tears down; clears only if it still owns the handler. */
    public static void clearStopHandler(Runnable handler) {
        if (stopHandler == handler) {
            stopHandler = null;
        }
    }

    /** Invoked by the service's Stop action; runs the registered handler on the main thread. */
    public static void requestStop() {
        final Runnable h = stopHandler;
        if (h != null) {
            MAIN.post(h);
        }
    }
}
