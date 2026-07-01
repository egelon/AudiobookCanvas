package com.nimbusbg.audiobookcanvas.data.listeners;

public interface MixingProcessListener
{
    void onProgress(double progress);
    void onEnd();
    /**
     * The mixing job could not be started or failed before producing output.
     * Exactly one of {@link #onEnd()} / {@code onError} fires per job.
     */
    void onError(String message);
}
