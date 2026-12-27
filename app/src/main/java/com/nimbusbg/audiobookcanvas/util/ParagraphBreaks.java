package com.nimbusbg.audiobookcanvas.util;

import java.util.Arrays;

/**
 * Where the paragraphs of a book's text start. Pure Java, no Android types.
 *
 * <p>The chunker joins the paragraphs of a narration run into one line, and a line of a chunk says
 * nothing about whether it opens a paragraph. Who speaks often depends on it (a new speaker usually
 * gets a new paragraph), so the starts are kept BESIDE the chunk's text, which itself never changes.</p>
 *
 * <p><b>What counts as a break.</b> A blank line always does. A single line break does only in a text
 * that is not hard-wrapped (EPUB, DOCX and most plain-text books hold one paragraph per line). A text
 * whose single line breaks mostly fall inside a sentence is hard-wrapped, and there only blank lines
 * count. A hard-wrapped text with hardly any blank line (a PDF) does not show its paragraphs at all:
 * the answer is "not known" ({@code null}), never a guess.</p>
 */
public final class ParagraphBreaks
{
    /** Above this share of single line breaks inside a sentence, a text is hard-wrapped. */
    private static final double WRAPPED_SHARE = 0.3;
    /** A hard-wrapped text with more lines than this per blank-line paragraph does not mark its paragraphs. */
    private static final int MAX_LINES_PER_PARAGRAPH = 40;

    private static final String SENTENCE_END = ".!?…:;*。！？";
    private static final String CLOSERS = "\"'”’“‘»«›‹)]}_";

    private ParagraphBreaks()
    {
    }

    /**
     * The offsets of the first character of every paragraph of {@code text}, ascending, or null when
     * the text's layout does not show its paragraphs.
     */
    public static int[] starts(String text)
    {
        int lines = 0, singles = 0, inSentence = 0, afterBlank = 0;
        int[] all = new int[16];          // the first character of every line that is not blank
        boolean[] blank = new boolean[16];   // is it the first line, or is there a blank line before it?
        int length = text.length();
        int lastEnd = -1;                 // the last character of the previous line that is not blank
        int breaks = 0;                   // line breaks since then
        for (int i = 0; i < length; )
        {
            int end = i;
            while (end < length && text.charAt(end) != '\n') { end++; }
            int first = i;
            while (first < end && isSpace(text.charAt(first))) { first++; }
            if (first < end)
            {
                int last = end - 1;
                while (isSpace(text.charAt(last))) { last--; }
                boolean opens = lastEnd < 0 || breaks > 1;
                if (opens) { afterBlank++; }
                else
                {
                    singles++;
                    if (!endsSentence(text, lastEnd)) { inSentence++; }
                }
                if (lines == all.length)
                {
                    all = Arrays.copyOf(all, lines * 2);
                    blank = Arrays.copyOf(blank, lines * 2);
                }
                all[lines] = first;
                blank[lines++] = opens;
                lastEnd = last;
                breaks = 0;
            }
            breaks++;
            i = end + 1;
        }
        boolean wrapped = inSentence > WRAPPED_SHARE * singles;
        if (!wrapped) { return Arrays.copyOf(all, lines); }
        if (lines > MAX_LINES_PER_PARAGRAPH * afterBlank) { return null; }
        int[] out = new int[afterBlank];
        for (int k = 0, n = 0; k < lines; k++)
        {
            if (blank[k]) { out[n++] = all[k]; }
        }
        return out;
    }

    /** The whitespace of the regex class {@code \s}, which is what the chunker collapses. */
    public static boolean isSpace(char c)
    {
        return c == ' ' || (c >= '\t' && c <= '\r');
    }

    /** True when the text up to {@code last} ends a sentence (closing quotes and brackets may follow it). */
    private static boolean endsSentence(String text, int last)
    {
        int at = last;
        boolean closed = false;
        while (at >= 0 && CLOSERS.indexOf(text.charAt(at)) >= 0)
        {
            closed = true;
            at--;
        }
        if (at < 0) { return true; }
        char c = text.charAt(at);
        // “Yes,” or — Да, — at the end of a line: a closed quote ends a paragraph often enough
        return SENTENCE_END.indexOf(c) >= 0 || (closed && c == ',') || c == '—' || c == '–';
    }

    /** The stored form: {@code "0,57,190"}; "" for no start, null for not known. */
    public static String encode(int[] starts)
    {
        if (starts == null) { return null; }
        StringBuilder sb = new StringBuilder();
        for (int s : starts)
        {
            if (sb.length() > 0) { sb.append(','); }
            sb.append(s);
        }
        return sb.toString();
    }

    /** Reads {@link #encode}'s form; null (not known) for null and for anything that is not a rising list. */
    public static int[] decode(String stored)
    {
        if (stored == null) { return null; }
        if (stored.isEmpty()) { return new int[0]; }
        String[] parts = stored.split(",", -1);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++)
        {
            try { out[i] = Integer.parseInt(parts[i]); }
            catch (NumberFormatException e) { return null; }
            if (out[i] < 0 || (i > 0 && out[i] <= out[i - 1])) { return null; }
        }
        return out;
    }

    /** How many of {@code starts} lie before {@code offset}. */
    public static int before(int[] starts, int offset)
    {
        int at = Arrays.binarySearch(starts, offset);
        return at >= 0 ? at : -at - 1;
    }
}
