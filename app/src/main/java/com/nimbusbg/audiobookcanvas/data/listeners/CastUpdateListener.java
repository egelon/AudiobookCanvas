package com.nimbusbg.audiobookcanvas.data.listeners;

public interface CastUpdateListener
{
    void onCastApplied(java.util.List<com.nimbusbg.audiobookcanvas.util.CastChangeEvent> events);
    void onError(String message);
}
