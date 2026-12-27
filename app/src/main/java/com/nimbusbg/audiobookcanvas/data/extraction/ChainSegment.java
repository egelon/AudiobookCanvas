package com.nimbusbg.audiobookcanvas.data.extraction;

import com.nimbusbg.audiobookcanvas.util.DialogueSplitter;
import com.nimbusbg.audiobookcanvas.util.ParagraphBreaks;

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
    /** Shown with an empty line before it: it opens a paragraph (only in {@link #inParagraphs}' segments). */
    final boolean gapBefore;

    ChainSegment(boolean speech, String text, int inputLine)
    {
        this(speech, text, inputLine, -1);
    }

    ChainSegment(boolean speech, String text, int inputLine, int start)
    {
        this(speech, text, inputLine, start, false);
    }

    private ChainSegment(boolean speech, String text, int inputLine, int start, boolean gapBefore)
    {
        this.speech = speech;
        this.text = text;
        this.inputLine = inputLine;
        this.start = start;
        this.gapBefore = gapBefore;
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

    /**
     * The same segments as the "who is here" and "who speaks" passes read them when the book's paragraphs
     * are known: a narration segment is cut where a paragraph starts inside it (the chunker joined them),
     * and a segment that opens a paragraph is marked. A speech is never cut, so the speeches are the same
     * ones in the same order ({@link #speakersOnto} brings the answers back). All segments must carry their
     * {@link #start}.
     *
     * @param paragraphStarts offsets in the chunk's text, ascending ({@code util/ParagraphBreaks})
     */
    static List<ChainSegment> inParagraphs(List<ChainSegment> segs, int[] paragraphStarts)
    {
        List<ChainSegment> out = new ArrayList<>();
        int paragraph = 0;   // how many paragraphs had started before the end of the previous segment
        for (ChainSegment s : segs)
        {
            int end = s.start + s.text.length(), from = 0;
            int k = ParagraphBreaks.before(paragraphStarts, s.start + 1);
            boolean gap = !out.isEmpty() && k > paragraph;
            for (; !s.speech && k < paragraphStarts.length && paragraphStarts[k] < end; k++)
            {
                int cut = paragraphStarts[k] - s.start;
                String piece = ChainText.strip(s.text.substring(from, cut), " ");
                if (piece.isEmpty()) { continue; }
                out.add(new ChainSegment(false, piece, s.inputLine, s.start + from, gap));
                gap = true;
                from = cut;
            }
            out.add(new ChainSegment(s.speech, s.text.substring(from), s.inputLine, s.start + from, gap));
            paragraph = ParagraphBreaks.before(paragraphStarts, end);
        }
        return out;
    }

    /** The speakers of {@link #inParagraphs}' segments, one per segment of the chunk's own list {@code segs}. */
    static List<String> speakersOnto(List<ChainSegment> segs, List<ChainSegment> inParagraphs, List<String> speakers)
    {
        List<String> out = new ArrayList<>();
        int k = 0;
        for (ChainSegment s : segs)
        {
            if (!s.speech) { out.add(ChainText.NARRATOR); continue; }
            while (!inParagraphs.get(k).speech) { k++; }
            out.add(speakers.get(k++));
        }
        return out;
    }
}
