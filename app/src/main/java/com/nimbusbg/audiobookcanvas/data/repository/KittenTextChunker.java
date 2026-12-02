package com.nimbusbg.audiobookcanvas.data.repository;

import com.nimbusbg.audiobookcanvas.util.PerformanceTags;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits a long line into pieces KittenTTS 2 can speak in one call (it has no long-text
 * chunking of its own; ~380 characters stays well under its 1000-token cap). Pure — JVM-tested.
 *
 * <p>Cut preference: the last sentence end ({@code .!?…} + space) that fits, else the last
 * clause break ({@code ,;:} + space), else the last space, else a hard cut. A cut never lands
 * inside a {@code <…>} event tag, a {@code (((…)))} emphasis span or a {@code [word]} tag
 * (Soniox's and ElevenLabs' events; a hard cut is pushed past it, a few characters over the limit). A leading
 * {@code [mood] } (one of {@link PerformanceTags#MOODS}) is removed first and re-prefixed to every piece, so each piece keeps the
 * line's emotion.</p>
 *
 * <p>{@link SonioxTtsRepository#pieces} uses it too (Soniox cuts a request's audio at 2 minutes):
 * Soniox's mood tags are not all Kitten's mood words, so it takes its own tag off first and puts it
 * back on each piece itself. Its {@code [event]} tags are markup to the cut, so none is split.</p>
 */
final class KittenTextChunker
{
    private static final Pattern MOOD = Pattern.compile("^\\[([A-Za-z]+)\\]\\s+");
    private static final Pattern MARKUP = Pattern.compile("<[^<>]*>|\\(\\(\\(.*?\\)\\)\\)|\\[[A-Za-z][A-Za-z ]{0,30}\\]");
    private static final Pattern WS = Pattern.compile("\\s+");

    private KittenTextChunker()
    {
    }

    /**
     * @param maxChars the longest piece, NOT counting the re-prefixed {@code [mood] }
     * @return the pieces in order (trimmed, whitespace collapsed); one piece for short text
     */
    static List<String> split(String text, int maxChars)
    {
        String body = WS.matcher(text).replaceAll(" ").trim();
        String mood = "";
        Matcher m = MOOD.matcher(body);
        if (m.find() && PerformanceTags.normalizeMood(m.group(1)) != null)
        {
            mood = body.substring(0, m.end() - 1).trim() + " ";
            body = body.substring(m.end());
        }
        boolean[] inside = markupMask(body);
        List<String> parts = new ArrayList<>();
        int from = 0;
        while (body.length() - from > maxChars)
        {
            int cut = findCut(body, inside, from, from + maxChars);
            String piece = body.substring(from, cut).trim();
            if (!piece.isEmpty())
            {
                parts.add(mood + piece);
            }
            from = cut;
            while (from < body.length() && body.charAt(from) == ' ')
            {
                from++;
            }
        }
        String rest = body.substring(from).trim();
        if (!rest.isEmpty() || parts.isEmpty())
        {
            parts.add(mood + rest);
        }
        return parts;
    }

    /**
     * The split index in {@code (from, limit]}: the piece is {@code body[from, cut)}. Only
     * spaces outside markup are candidates; their preceding character picks the tier.
     */
    private static int findCut(String body, boolean[] inside, int from, int limit)
    {
        int clause = -1;
        int space = -1;
        // A space at index `limit` still yields a piece of exactly maxChars.
        for (int i = Math.min(limit, body.length() - 1); i > from; i--)
        {
            if (body.charAt(i) != ' ' || inside[i])
            {
                continue;
            }
            char prev = body.charAt(i - 1);
            if (prev == '.' || prev == '!' || prev == '?' || prev == '…')
            {
                return i;
            }
            if (clause < 0 && (prev == ',' || prev == ';' || prev == ':'))
            {
                clause = i;
            }
            if (space < 0)
            {
                space = i;
            }
        }
        if (clause >= 0)
        {
            return clause;
        }
        if (space >= 0)
        {
            return space;
        }
        // No usable space: hard cut, but never inside markup (push it past the span).
        int cut = limit;
        while (cut < body.length() && inside[cut])
        {
            cut++;
        }
        return cut;
    }

    /** {@code mask[i]} = index i lies strictly inside a markup span (a cut there splits it). */
    private static boolean[] markupMask(String body)
    {
        boolean[] mask = new boolean[body.length() + 1];
        Matcher m = MARKUP.matcher(body);
        while (m.find())
        {
            for (int i = m.start() + 1; i < m.end(); i++)
            {
                mask[i] = true;
            }
        }
        return mask;
    }
}
