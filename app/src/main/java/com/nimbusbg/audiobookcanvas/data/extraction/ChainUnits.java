package com.nimbusbg.audiobookcanvas.data.extraction;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Sentence units: the positions the sound-timing pass can point at (port of the lab's {@code lab/units.py},
 * which it must match character for character; pinned by {@code ChainUnitsTest}).
 *
 * <p>A chunk's segments in reading order; a NARRATION segment longer than one sentence is cut at its sentence
 * ends, and a piece shorter than {@link #MIN_UNIT_CHARS} is joined to the piece before it (the first piece to
 * the one after it). SPEECH segments stay whole. Units are numbered over the whole chunk (U000, U001, ...).</p>
 *
 * <p>A sentence end = one of {@link #ENDS} + optional {@link #ENDS} / {@link #CLOSERS} + whitespace, where the
 * next non-space character is not a lower-case letter (Unicode category Ll); after a {@link #TIGHT_ENDS} mark
 * (scripts written without spaces between sentences) no whitespace is needed. Every count is in CODE POINTS, as
 * Python counts them, so a character outside the BMP (a surrogate pair here) counts once. Language-generic: the
 * marks of every script, no word lists. Pure Java, no Android types.</p>
 */
public final class ChainUnits
{
    private ChainUnits() { }

    static final int MIN_UNIT_CHARS = 40;
    /** Sentence ends of every script: Latin, CJK full stops and marks, the Arabic question mark, Devanagari dandas. */
    static final String ENDS = ".!?…‼⁇⁈⁉。！？．؟।॥";
    /** Ends of scripts written without spaces between sentences (CJK): a cut needs no whitespace after them. */
    static final String TIGHT_ENDS = "。！？．";
    /** Closing quotes and brackets of every convention; U+FFFD = a curly quote mis-decoded from a cp1252 file. */
    static final String CLOSERS = "\"')]”’�“»«›‹」』）〕】〉》";
    private static final int[] SPACE = {0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0x85, 0xA0, 0x1680, 0x2000, 0x2001, 0x2002,
            0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000};

    /** One unit. {@code start}/{@code end}: its whitespace-trimmed span in the chunk text, in UTF-8 BYTES. */
    static final class Unit
    {
        final String uid;
        final int inputLine;
        final boolean speech;
        final String text;
        final int byteStart;
        final int byteEnd;

        Unit(String uid, int inputLine, boolean speech, String text, int byteStart, int byteEnd)
        {
            this.uid = uid;
            this.inputLine = inputLine;
            this.speech = speech;
            this.text = text;
            this.byteStart = byteStart;
            this.byteEnd = byteEnd;
        }
    }

    static boolean isSpace(int cp)
    {
        for (int s : SPACE) { if (s == cp) { return true; } }
        return false;
    }

    private static boolean isLower(int cp)
    {
        return Character.getType(cp) == Character.LOWERCASE_LETTER;
    }

    private static boolean in(String set, int cp)
    {
        return cp < 0x10000 && set.indexOf(cp) >= 0;
    }

    /** {@code [start, end)} CODE POINT spans covering {@code text}: cut after each sentence end, short pieces merged. */
    static List<int[]> sentencePieces(String text)
    {
        int[] t = text.codePoints().toArray();
        int n = t.length, i = 0;
        List<Integer> cuts = new ArrayList<>();
        while (i < n)
        {
            if (in(ENDS, t[i]))
            {
                int j = i + 1;
                while (j < n && (in(ENDS, t[j]) || in(CLOSERS, t[j]))) { j++; }
                int k = j;
                while (k < n && isSpace(t[k])) { k++; }
                boolean tight = false;
                for (int x = i; x < j; x++) { tight |= in(TIGHT_ENDS, t[x]); }
                if ((k > j || tight) && k < n && !isLower(t[k])) { cuts.add(k); }
                i = k > i ? k : i + 1;
            }
            else
            {
                i++;
            }
        }
        cuts.add(n);
        List<int[]> spans = new ArrayList<>();
        int a = 0;
        for (int c : cuts)
        {
            if (c > a)
            {
                spans.add(new int[]{a, c});
                a = c;
            }
        }
        List<int[]> merged = new ArrayList<>();
        for (int[] s : spans)
        {
            int[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && (s[1] - s[0] < MIN_UNIT_CHARS || last[1] - last[0] < MIN_UNIT_CHARS))
            {
                last[1] = s[1];
            }
            else
            {
                merged.add(s);
            }
        }
        return merged;
    }

    /**
     * Where a voiced line's sentences meet, for timing a sound at a sentence inside the line: the UTF-8 BYTE offset
     * (from the start of {@code text}) of each piece start after the first, by {@link #sentencePieces} (the cuts the
     * timing pass's units are made of). Empty for a text of one piece.
     */
    public static long[] sentenceCutBytes(String text)
    {
        if (text == null || text.isEmpty()) { return new long[0]; }
        List<int[]> pieces = sentencePieces(text);
        long[] out = new long[Math.max(0, pieces.size() - 1)];
        int cp = 0;
        long bytes = 0;
        int k = 0;
        for (int i = 0; i < text.length() && k < out.length; )
        {
            int c = text.codePointAt(i);
            if (cp == pieces.get(k + 1)[0])
            {
                out[k++] = bytes;
                continue;
            }
            bytes += c < 0x80 ? 1 : c < 0x800 ? 2 : c < 0x10000 ? 3 : 4;
            cp++;
            i += Character.charCount(c);
        }
        return out;
    }

    /**
     * The units of a chunk, numbered over the whole chunk. A segment is placed at its {@code start}; one without it
     * is found as a verbatim substring in reading order, as the lab finds them.
     */
    static List<Unit> of(String chunkText, List<ChainSegment> segs)
    {
        // UTF-8 byte offset of every UTF-16 index of the chunk text
        int[] bytes = new int[chunkText.length() + 1];
        for (int x = 0; x < chunkText.length(); )
        {
            int cp = chunkText.codePointAt(x);
            int w = Character.charCount(cp);
            int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            bytes[x + w] = bytes[x] + len;
            if (w == 2) { bytes[x + 1] = bytes[x]; }
            x += w;
        }
        List<Unit> out = new ArrayList<>();
        int at = 0;
        for (ChainSegment seg : segs)
        {
            String s = seg.text;
            int segStart = seg.start >= 0 ? seg.start : chunkText.indexOf(s, at);
            if (segStart < 0) { throw new IllegalArgumentException("segment not found in the chunk text"); }
            at = segStart + s.length();
            List<int[]> spans = new ArrayList<>();
            if (seg.speech)
            {
                spans.add(new int[]{0, s.length()});
            }
            else
            {
                for (int[] p : sentencePieces(s))
                {
                    spans.add(new int[]{s.offsetByCodePoints(0, p[0]), s.offsetByCodePoints(0, p[1])});
                }
            }
            for (int[] p : spans)
            {
                int a = p[0], b = p[1];
                while (a < b && isSpace(s.charAt(a))) { a++; }
                while (b > a && isSpace(s.charAt(b - 1))) { b--; }
                out.add(new Unit(String.format(java.util.Locale.ROOT, "U%03d", out.size()), seg.inputLine, seg.speech,
                        s.substring(a, b), bytes[segStart + a], bytes[segStart + b]));
            }
        }
        return out;
    }
}
