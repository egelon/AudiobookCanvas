package com.nimbusbg.audiobookcanvas.data.listeners;

public interface TtsUtteranceListener
{
    void OnUtteranceStart(String s);
    void OnUtteranceDone(String s);
    void OnUtteranceError(String s);

    /**
     * The utterance was dropped before finishing (e.g. a later QUEUE_FLUSH request) —
     * not a synthesis failure. Defaults to {@link #OnUtteranceError} for listeners that
     * don't distinguish the two.
     */
    default void OnUtteranceStopped(String s)
    {
        OnUtteranceError(s);
    }
}
