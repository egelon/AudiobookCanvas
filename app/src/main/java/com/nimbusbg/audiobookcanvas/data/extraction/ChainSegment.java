package com.nimbusbg.audiobookcanvas.data.extraction;

import com.nimbusbg.audiobookcanvas.util.DialogueSplitter;

import java.util.ArrayList;
import java.util.List;

/**
 * One speech or narration segment of a chunk, as the chain's passes see it: the
 * {@link DialogueSplitter} cut of the chunk text plus the 0-based input line (the chunk's
 * {@code "\n"}-separated line) it lies in. Scenes are reported on input lines; speakers per segment.
 */
final class ChainSegment
{
    final boolean speech;
    final String text;
    final int inputLine;
    /** Where the segment starts in the chunk text (UTF-16 index); -1 when it is not known (a test's segments). */
    final int start;

    ChainSegment(boolean speech, String text, int inputLine)
    {
        this(speech, text, inputLine, -1);
    }

    ChainSegment(boolean speech, String text, int inputLine, int start)
    {
        this.speech = speech;
        this.text = text;
        this.inputLine = inputLine;
        this.start = start;
    }

    /** Splits a chunk's text (lines joined by "\n") into segments; a line break always ends a segment. */
    static List<ChainSegment> of(String chunkText, String languageCode)
    {
        List<ChainSegment> out = new ArrayList<>();
        int line = 0, at = 0;
        for (DialogueSplitter.Segment s : DialogueSplitter.split(chunkText, languageCode))
        {
            for (; at < s.start; at++)
            {
                if (chunkText.charAt(at) == '\n') { line++; }
            }
            out.add(new ChainSegment(s.kind == DialogueSplitter.Kind.SPEECH, s.text, line, s.start));
        }
        return out;
    }
}
