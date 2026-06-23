package com.nimbusbg.audiobookcanvas.data.listeners;

public interface DocumentExtractionListener
{
    void OnTextExtracted(String text);
    void OnDrmProtected();
    void OnExtractionError(Exception e);
}
