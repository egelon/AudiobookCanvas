package com.nimbusbg.audiobookcanvas.data.listeners;

import com.nimbusbg.audiobookcanvas.data.repository.PremiumFailure;

import java.io.File;

/**
 * The result of one premium cloud TTS request: exactly one of the two calls, once. Called on the
 * provider's network thread (or on the caller's own thread when nothing was sent, e.g. no key).
 */
public interface CloudTtsListener {
    /** The clip is complete at its final path. */
    void onDone(File clip);

    /** Nothing was written to the clip path. */
    void onFailed(PremiumFailure failure);

    /**
     * The request is still working (a piece of a split line arrived, or a piece is being asked
     * for again): not a result, may come any number of times before the one result.
     */
    default void onProgress() {
    }
}
