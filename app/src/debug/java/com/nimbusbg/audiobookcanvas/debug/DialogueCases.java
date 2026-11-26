package com.nimbusbg.audiobookcanvas.debug;

import com.nimbusbg.audiobookcanvas.util.DialogueSplitter;
import com.nimbusbg.audiobookcanvas.util.DialogueSplitter.Segment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Test cases for {@link DialogueSplitter}: a text, its language and the segments a correct split
 * gives. Pure Java. Cases are written in code ({@link Case#Case}) or in UTF-8 case files:
 *
 * <pre>
 * # comment (allowed anywhere except inside a text block)
 * === case name
 * lang: bg
 * text:
 * — Закъсня — каза капитанът. — Мостът беше затворен.
 * expect:
 * S| — Закъсня
 * N| — каза капитанът.
 * S| — Мостът беше затворен.
 * </pre>
 *
 * <p>{@code ===} starts a case. {@code lang:} is optional (ISO code; omitted = no hint).
 * {@code text:} is followed by the raw book text, one paragraph per line, taken verbatim up to
 * the {@code expect:} line (blank lines at its two ends are dropped). Each expected segment is one
 * line: {@code S|} for speech or {@code N|} for narration, one optional space, then the exact
 * text of the segment. A file may hold any number of cases.</p>
 */
public final class DialogueCases
{
    public static final class Case
    {
        public final String name;
        /** ISO language code, or null for no hint. */
        public final String language;
        public final String text;
        public final List<Segment> expected;

        public Case(String name, String language, String text, Segment... expected)
        {
            this(name, language, text, Arrays.asList(expected));
        }

        public Case(String name, String language, String text, List<Segment> expected)
        {
            this.name = name;
            this.language = language;
            this.text = text;
            this.expected = expected;
        }
    }

    private DialogueCases()
    {
    }

    /**
     * @param source file name, used as a prefix of the case names and in error messages
     * @throws IllegalArgumentException on a malformed file, naming the line
     */
    public static List<Case> parse(String content, String source)
    {
        List<Case> cases = new ArrayList<>();
        String[] lines = content.replace("﻿", "").replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        final int none = 0, header = 1, body = 2, expect = 3;
        int state = none;
        String name = null;
        String language = null;
        List<String> textLines = new ArrayList<>();
        List<Segment> expected = new ArrayList<>();
        for (int n = 0; n <= lines.length; n++)
        {
            String line = n < lines.length ? lines[n] : "=== ";
            String trimmed = line.trim();
            if (line.startsWith("===") && state != body)
            {
                if (state != none)
                {
                    if (state != expect || expected.isEmpty())
                    {
                        throw new IllegalArgumentException(source + ": case '" + name + "' has no expect: block");
                    }
                    cases.add(new Case(source + ": " + name, language, joinText(textLines), expected));
                }
                name = line.substring(3).trim();
                language = null;
                textLines = new ArrayList<>();
                expected = new ArrayList<>();
                state = header;
            }
            else if (state == body)
            {
                if (trimmed.equals("expect:"))
                {
                    state = expect;
                }
                else if (n == lines.length)
                {
                    throw new IllegalArgumentException(source + ": case '" + name + "' has no expect: block");
                }
                else
                {
                    textLines.add(line);
                }
            }
            else if (trimmed.isEmpty() || trimmed.startsWith("#"))
            {
                continue;
            }
            else if (state == header && trimmed.startsWith("lang:"))
            {
                language = trimmed.substring(5).trim();
                language = language.isEmpty() ? null : language;
            }
            else if (state == header && trimmed.equals("text:"))
            {
                state = body;
            }
            else if (state == expect && (line.startsWith("S|") || line.startsWith("N|")))
            {
                String text = line.substring(line.startsWith(" ", 2) ? 3 : 2);
                expected.add(line.charAt(0) == 'S' ? Segment.speech(text) : Segment.narration(text));
            }
            else
            {
                throw new IllegalArgumentException(source + ":" + (n + 1) + ": unexpected line: " + line);
            }
        }
        return cases;
    }

    private static String joinText(List<String> lines)
    {
        int from = 0;
        int to = lines.size();
        while (from < to && lines.get(from).trim().isEmpty())
        {
            from++;
        }
        while (to > from && lines.get(to - 1).trim().isEmpty())
        {
            to--;
        }
        return String.join("\n", lines.subList(from, to));
    }
}
