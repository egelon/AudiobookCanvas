package com.nimbusbg.audiobookcanvas.data.listeners;
import java.util.ArrayList;

public interface FileOperationListener
{
    public void OnFileLoaded(String data);
    /**
     * @param paragraphStarts one entry per chunk: where its paragraphs start
     *                        ({@code util/ParagraphBreaks.encode}), null when the file does not show it
     */
    public void OnFileChunked(ArrayList<String> chunks, ArrayList<String> paragraphStarts);
    
    public void OnChunkingStopped();
}
