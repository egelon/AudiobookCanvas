package com.nimbusbg.audiobookcanvas.util;

import java.util.ArrayList;
import java.util.List;

/**
 * Cuts a run of text that is larger than a budget into pieces that fit it, at the best boundary
 * the text offers. Pure Java, no Android types. The chunker uses it for a narration run that is
 * larger than a whole chunk (a book with no dialogue marks is ONE such run).
 *
 * <p><b>Output contract.</b> The pieces are consecutive substrings of the input: joined, they
 * are the input, character for character (whitespace stays at the end of the piece before it).
 * So nothing is lost, added or moved, and a cut is never inside a word. Every piece measures at
 * most {@code budget}, except a single word that is larger by itself. A text within the budget
 * comes back as one piece, untouched.</p>
 *
 * <p><b>Where it cuts</b>, descending only into what is still too large:</p>
 * <ol>
 * <li>at EVERY paragraph break (a blank line). A paragraph is the unit: the pieces become the
 *     lines of a chunk, and a line is what a scene can start at, what the model copies back and
 *     what one voice clip holds, so a piece is not filled up to the budget;</li>
 * <li>a paragraph still too large: at EVERY line break that follows a sentence end. That is a
 *     paragraph break in a text with one paragraph per line and no blank lines (EPUB, DOCX),
 *     while the line wraps of a hard-wrapped text (plain text, PDF) mostly stay inside a piece;</li>
 * <li>a line still too large: at sentence ends, into as few pieces as fit;</li>
 * <li>a sentence still too large: at whitespace, into as few pieces as fit.</li>
 * </ol>
 *
 * <p>A sentence end is {@code . ! ? …} (or the CJK full stop, question and exclamation mark),
 * with any closing quotes or brackets after it, followed by whitespace. No abbreviation list is
 * used: steps 1 and 2 only cut at line breaks, and step 3 cuts only where the budget ends.</p>
 */
public final class SegmentCutter
{
    /** The size of a text, in the unit of the budget (tokens, for the chunker). */
    public interface Measure
    {
        int of(String text);
    }

    private static final int PARAGRAPH = 0;
    private static final int SENTENCE_LINE = 1;
    private static final int SENTENCE = 2;
    private static final int WORD = 3;

    private static final String SENTENCE_END = ".!?…。！？";
    private static final String CLOSERS = "\"'”’“»«›)]";

    private SegmentCutter()
    {
    }

    /**
     * @param budget  the largest size a piece may have; below 1 nothing is cut
     * @param measure the size of a text; called on whole pieces, so it may ignore whitespace at
     *                their ends, and it need not be additive (tokens are not)
     */
    public static List<String> cut(String text, int budget, Measure measure)
    {
        List<String> out = new ArrayList<>();
        if (budget < 1 || measure.of(text) <= budget)
        {
            out.add(text);
            return out;
        }
        cut(text, PARAGRAPH, budget, measure, out);
        return out;
    }

    /** Cuts {@code text}, known to be over the budget, at the boundaries of {@code level}. */
    private static void cut(String text, int level, int budget, Measure measure, List<String> out)
    {
        List<String> units = units(text, level);
        if (level < SENTENCE)
        {
            // Every boundary of this level is a cut.
            for (String unit : units)
            {
                if (measure.of(unit) <= budget)
                {
                    out.add(unit);
                }
                else
                {
                    cut(unit, level + 1, budget, measure, out);
                }
            }
            return;
        }

        // As few pieces as fit. A unit is measured once; the joined piece is measured again,
        // because the size of a joined text is not the sum of its parts.
        int[] sizes = new int[units.size()];
        for (int i = 0; i < sizes.length; i++)
        {
            sizes[i] = measure.of(units.get(i));
        }
        int from = 0;
        while (from < sizes.length)
        {
            if (sizes[from] > budget)
            {
                if (level < WORD)
                {
                    cut(units.get(from), level + 1, budget, measure, out);
                }
                else
                {
                    out.add(units.get(from)); // one word: never cut
                }
                from++;
                continue;
            }
            int to = from + 1;
            int sum = sizes[from];
            while (to < sizes.length && sum + sizes[to] <= budget)
            {
                sum += sizes[to];
                to++;
            }
            String piece = join(units, from, to);
            while (to - from > 1 && measure.of(piece) > budget)
            {
                to--;
                piece = join(units, from, to);
            }
            out.add(piece);
            from = to;
        }
    }

    private static String join(List<String> units, int from, int to)
    {
        if (to - from == 1)
        {
            return units.get(from);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++)
        {
            sb.append(units.get(i));
        }
        return sb.toString();
    }

    /**
     * The substrings of {@code text} between the boundaries of {@code level}. A boundary is the
     * end of a whitespace run, so whitespace ends a unit and never starts one (except at the
     * very start of the text), and no unit is blank unless the text is.
     */
    private static List<String> units(String text, int level)
    {
        List<String> units = new ArrayList<>();
        int unitStart = 0;
        int i = 0;
        int n = text.length();
        while (i < n)
        {
            if (!Character.isWhitespace(text.charAt(i)))
            {
                i++;
                continue;
            }
            int runStart = i;
            int lineBreaks = 0;
            while (i < n && Character.isWhitespace(text.charAt(i)))
            {
                char c = text.charAt(i);
                if (c == '\n' || (c == '\r' && (i + 1 >= n || text.charAt(i + 1) != '\n')))
                {
                    lineBreaks++;
                }
                i++;
            }
            if (runStart == 0 || i == n)
            {
                continue; // whitespace at the ends of the text is no boundary
            }
            boolean boundary;
            switch (level)
            {
                case PARAGRAPH:
                    boundary = lineBreaks >= 2;
                    break;
                case SENTENCE_LINE:
                    boundary = lineBreaks >= 1 && endsSentence(text, runStart);
                    break;
                case SENTENCE:
                    boundary = endsSentence(text, runStart);
                    break;
                default:
                    boundary = true;
                    break;
            }
            if (boundary)
            {
                units.add(text.substring(unitStart, i));
                unitStart = i;
            }
        }
        units.add(text.substring(unitStart));
        return units;
    }

    /** True when the text before {@code end} ends a sentence: a sentence mark, then closers. */
    private static boolean endsSentence(String text, int end)
    {
        int i = end - 1;
        while (i >= 0 && CLOSERS.indexOf(text.charAt(i)) >= 0)
        {
            i--;
        }
        return i >= 0 && SENTENCE_END.indexOf(text.charAt(i)) >= 0;
    }
}
