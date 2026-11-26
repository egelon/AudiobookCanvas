package com.nimbusbg.audiobookcanvas.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic splitter of raw book text into ordered SPEECH segments (words a character says
 * aloud) and NARRATION segments (everything else, speech tags such as "she said" included).
 * Pure Java, no Android types. Built from
 * {@code docs/research/2026-11-25-dialogue-punctuation-by-language.md} (families Q1-Q10, D1-D4).
 *
 * <p><b>How it decides.</b> It does not hold one convention per language. It first PROFILES the
 * text ({@link #profile}): which marks occur, in which order inside a paragraph, how paragraphs
 * that start with a dash delimit their tags. The profile switches rule families on. The language
 * code is only a hint for what the text cannot show: the guillemet orientation when the counts
 * tie, the dash family when no dash paragraph gives evidence, and the dash-opens-speech-only
 * family (D4), which punctuation cannot tell from D1/D2. Quote rules and dash rules are active
 * together: a paragraph that starts with a dialogue dash is cut by the dash rules, every other
 * paragraph by the quote rules.</p>
 *
 * <p><b>Output contract.</b> Every segment is a substring of the input ({@link Segment#start},
 * {@link Segment#end}); between two segments there is only whitespace (possibly none), so no
 * character is added, dropped or moved ({@link #coversInput}). A line break is a paragraph break
 * and always ends a segment. No segment is empty; a run with no letter or digit (a lone "." or
 * "-") is glued to the segment before it in the paragraph, or to the next one.</p>
 *
 * <p><b>Where the separating marks go.</b></p>
 * <ul>
 * <li>Quote marks stay on the speech. Sentence punctuation written directly after the closing
 *     mark stays on the speech too: {@code [„Das ist mir egal“,] [erklärte er.]}.</li>
 * <li>The dash that opens a tag starts the NARRATION segment; punctuation before it stays on the
 *     speech: {@code [— Идём,] [— сказал он.] [— Пора.]}. The dash that resumes speech starts
 *     the SPEECH segment.</li>
 * <li>Spanish: the closing raya and the punctuation after it end the narration:
 *     {@code [—Lo principal] [—añadió Pilar—.] [Afortunada, pero viva.]}.</li>
 * </ul>
 *
 * <p><b>Rules chosen where punctuation cannot decide</b> (no speech-verb lexicon is used).</p>
 * <ol>
 * <li>Dash families D1/D2: after a tag has opened, speech resumes only at a dash that follows
 *     {@code . , : ! ? …}. So {@code — A — tag — b.} keeps {@code — b.} in the narration, and a
 *     dash aside inside speech ({@code — A — aside — tag.}) is read as the start of the tag.</li>
 * <li>D1 (comma + dash languages): a dash that follows a word is ordinary punctuation; a dash
 *     aside that follows a comma is read as a tag.</li>
 * <li>D3 (Spanish attached raya): {@code —aside—} inside speech has the shape of a tag and is
 *     read as one.</li>
 * <li>D4 (dash opens speech only): a tag set off by a comma alone is NOT separated, the whole
 *     paragraph is one speech segment. A tag is cut only on punctuation evidence: {@code ?} or
 *     {@code !} followed by a lower-case word, or a later dash that resumes speech (then the tag
 *     starts after the last comma of that sentence). Once a tag has opened, the rest of the
 *     paragraph is narration unless a dash resumes speech.</li>
 * <li>French: a tag inside one guillemet pair, set off by commas, is not separated.</li>
 * <li>Quoted term or title versus speech: a closed quote is NARRATION only when it sits in the
 *     middle of a sentence (a letter or digit precedes it), holds no sentence punctuation and has
 *     at most four words. Every other quote is speech, quoted thoughts included. CJK corner
 *     brackets 「」 are always speech, because Japanese omits the full stop before 」.</li>
 * <li>Single quotes are dialogue marks only when the text's main style is single quotes;
 *     otherwise they are never cut. ’ or ' with a letter after it is an apostrophe; after a
 *     word-final s it is a possessive unless no better closing mark follows.</li>
 * <li>An opening mark with no closing mark in its paragraph makes the rest of that paragraph
 *     speech (multi-paragraph speech). The next paragraphs are speech as well only when a later
 *     paragraph holds the closing mark before any new opening mark (Japanese, Arabic); with
 *     marks that open and close with the same character nothing is carried over.</li>
 * </ol>
 */
public final class DialogueSplitter
{
    public enum Kind
    {
        SPEECH, NARRATION
    }

    /** One speech or narration run; {@code text} is {@code input.substring(start, end)}. */
    public static final class Segment
    {
        public final Kind kind;
        public final String text;
        /** Offsets in the input, or -1 for a hand-written expected segment. */
        public final int start;
        public final int end;

        public Segment(Kind kind, String text, int start, int end)
        {
            this.kind = kind;
            this.text = text;
            this.start = start;
            this.end = end;
        }

        public static Segment speech(String text)
        {
            return new Segment(Kind.SPEECH, text, -1, -1);
        }

        public static Segment narration(String text)
        {
            return new Segment(Kind.NARRATION, text, -1, -1);
        }

        /** Same kind and same text; offsets are not compared. */
        @Override
        public boolean equals(Object o)
        {
            return o instanceof Segment && ((Segment) o).kind == kind && ((Segment) o).text.equals(text);
        }

        @Override
        public int hashCode()
        {
            return text.hashCode() * 31 + kind.hashCode();
        }

        @Override
        public String toString()
        {
            return (kind == Kind.SPEECH ? "S[" : "N[") + text + "]";
        }
    }

    /** How a paragraph that starts with a dialogue dash delimits its tags (research section 4.1). */
    enum Family
    {
        /** {@code — Speech, — tag. — Speech.} Punctuation + spaced dash. */
        D1,
        /** {@code – Speech – tag. – Speech.} Spaced dash alone. */
        D2,
        /** {@code —Speech —tag—. Speech.} Spanish attached raya. */
        D3,
        /** The dash only opens speech; the tag follows a comma or nothing. */
        D4
    }

    /** The conventions found in a text. Profile a whole book once and reuse it for its chunks. */
    public static final class Profile
    {
        boolean dashDialogue;       // some paragraph starts with a dialogue dash
        Family family;              // null = no evidence and no hint; dashes inside quotes are left alone
        boolean inQuoteTags;        // a tag may sit inside one quote pair, set off by dashes (ru, uk, hu, es)
        boolean ldquoOpens;         // “ U+201C opens speech (Q1); false where it only closes „ “ (Q3)
        boolean rdquoOpens;         // ” U+201D opens speech (fi/sv ” ”, or reversed Arabic order)
        char guilOpen = '«';   // « (Q5) or » (Q6, Q7)
        boolean guilSame;           // » … » (Q7)
        boolean singlePrimary;      // single quotes are the main dialogue marks (en-GB, nl)
        boolean greek;              // ';' is a question mark

        @Override
        public String toString()
        {
            return "dash=" + (dashDialogue ? String.valueOf(family) : "no") + " inQuoteTags=" + inQuoteTags
                    + " “ opens=" + ldquoOpens + " ” opens=" + rdquoOpens + " guillemets="
                    + guilOpen + (guilSame ? guilOpen : (guilOpen == '«' ? '»' : '«'))
                    + " singleQuotes=" + singlePrimary;
        }
    }

    // em dash, en dash, horizontal bar, figure dash, minus sign, two-em dash
    private static final String DASHES = "—–―‒−⸺";
    // hyphen-minus and the two hyphens: a dash only as "--" or with a space on both sides
    private static final String HYPHENS = "-‐‑";
    // punctuation that may stand before a tag-opening or speech-resuming dash
    private static final String BOUNDARY = ",.!?…:;";
    // sentence punctuation that stays on the speech when written right after a closing mark
    private static final String TRAILING = ",.;:!?…。、，।،؟";
    // punctuation whose presence inside a quote makes it speech rather than a quoted term
    private static final String SENTENCE_MARKS = TRAILING + "？！؛";
    private static final int MAX_CARRY_PARAGRAPHS = 20;

    private final String text;
    private final List<int[]> paragraphs = new ArrayList<>();   // {start, end}, trimmed, never empty
    private Profile p;
    private int carryEnd = -1;      // index of the paragraph that closes a quote left open earlier
    private int carryClose = -1;    // offset of that closing mark

    private DialogueSplitter(String text)
    {
        this.text = text;
        int start = 0;
        for (int i = 0; i <= text.length(); i++)
        {
            if (i == text.length() || "\n\r\u000B\f\u0085  ".indexOf(text.charAt(i)) >= 0)
            {
                int s = skipSpaces(start, i);
                int e = i;
                while (e > s && isSpace(text.charAt(e - 1)))
                {
                    e--;
                }
                if (s < e)
                {
                    paragraphs.add(new int[]{s, e});
                }
                start = i + 1;
            }
        }
    }

    // ---- public API ---------------------------------------------------------------------

    /**
     * @param languageCode optional hint: ISO code such as "bg", "bg_BG" or "pt-BR"; may be null
     */
    public static List<Segment> split(String text, String languageCode)
    {
        return split(text, profile(text, languageCode));
    }

    /** Splits a chunk with a profile taken from a larger text (the whole book). */
    public static List<Segment> split(String text, Profile profile)
    {
        DialogueSplitter splitter = new DialogueSplitter(text);
        splitter.p = profile;
        return splitter.run();
    }

    public static Profile profile(String text, String languageCode)
    {
        return new DialogueSplitter(text).buildProfile(languageCode);
    }

    /** True when the segments are in order, match the input at their offsets and skip only whitespace. */
    public static boolean coversInput(String text, List<Segment> segments)
    {
        int at = 0;
        for (Segment s : segments)
        {
            if (s.start < at || s.end > text.length() || s.end <= s.start
                    || !text.substring(s.start, s.end).equals(s.text) || !blank(text, at, s.start))
            {
                return false;
            }
            at = s.end;
        }
        return blank(text, at, text.length());
    }

    // ---- profiling ------------------------------------------------------------------------

    private Profile buildProfile(String languageCode)
    {
        String lang = languageCode == null ? "" : languageCode.trim().toLowerCase(Locale.ROOT).split("[_-]")[0];
        int low = 0, right = 0, leftFirst = 0, rightFirst = 0;          // „  ”  and which of “ ” comes first
        int guilLeft = 0, guilRight = 0, votesQ5 = 0, votesQ6 = 0;
        int singles = 0, doubles = 0;
        int dashLed = 0, attached = 0, afterWord = 0, afterComma = 0;
        for (int[] para : paragraphs)
        {
            int s = para[0];
            int e = para[1];
            int lead = leadDash(s, e);
            if (lead > 0)
            {
                dashLed++;
                if (!isSpace(text.charAt(s + lead)))
                {
                    attached++;
                }
                // What stands before the FIRST spaced dash inside the paragraph tells D1 from D2.
                for (int i = s + lead; i < e; )
                {
                    int len = dashLen(i, s, e);
                    if (len > 0 && i + len < e && isSpace(text.charAt(i - 1)) && isSpace(text.charAt(i + len)))
                    {
                        char prev = prevNonSpace(i, s + lead);
                        if (prev == ',')
                        {
                            afterComma++;
                        }
                        else if (prev != 0 && BOUNDARY.indexOf(prev) < 0)
                        {
                            afterWord++;
                        }
                        break;
                    }
                    i += Math.max(len, 1);
                }
            }
            char firstCurly = 0;
            char firstGuil = 0;
            boolean leftAfterRight = false;
            for (int i = s; i < e; i++)
            {
                char c = text.charAt(i);
                switch (c)
                {
                    case '„':
                        low++;
                        doubles++;
                        break;
                    case '“':
                    case '”':
                        right += c == '”' ? 1 : 0;
                        doubles++;
                        firstCurly = firstCurly == 0 ? c : firstCurly;
                        break;
                    case '«':
                        guilLeft++;
                        doubles++;
                        leftAfterRight |= firstGuil == '»';
                        firstGuil = firstGuil == 0 ? c : firstGuil;
                        break;
                    case '»':
                        guilRight++;
                        doubles++;
                        firstGuil = firstGuil == 0 ? c : firstGuil;
                        break;
                    case '"':
                    case '「':
                    case '」':
                    case '『':
                        doubles++;
                        break;
                    case '‘':
                    case '\'':
                        singles += opensSingle(i, s, e) ? 1 : 0;
                        break;
                    default:
                        break;
                }
            }
            leftFirst += firstCurly == '“' ? 1 : 0;
            rightFirst += firstCurly == '”' ? 1 : 0;
            votesQ5 += firstGuil == '«' ? 1 : 0;
            // A paragraph with » only is a closing or continuation mark, not a vote for » … «.
            votesQ6 += firstGuil == '»' && leftAfterRight ? 1 : 0;
        }

        Profile r = new Profile();
        r.greek = lang.equals("el");
        // ” opens when the text has no „ and ” comes first in most paragraphs: fi/sv ” ”, or “ ” typed in
        // reversed order (Arabic). “ does not open in a „ “ text, where it is the closing mark.
        r.rdquoOpens = low == 0 && rightFirst > leftFirst;
        r.ldquoOpens = !r.rdquoOpens && !(low > 0 && right == 0);
        r.guilSame = guilLeft == 0 && guilRight > 0;
        boolean reversedHint = " de da cs sl hr sk hu pl ".contains(" " + lang + " ");
        r.guilOpen = r.guilSame || votesQ6 > votesQ5 || (votesQ6 == votesQ5 && reversedHint) ? '»' : '«';
        r.singlePrimary = singles * 2 > doubles;

        Family hint = hintFamily(lang);
        r.dashDialogue = dashLed > 0;
        if (dashLed == 0)
        {
            r.family = hint;                    // only used for dash tags inside a quote pair
        }
        else if (attached * 2 > dashLed)
        {
            r.family = Family.D3;
        }
        else
        {
            Family seen = afterComma > afterWord ? Family.D1 : afterWord > afterComma ? Family.D2
                    : hint == Family.D1 || hint == Family.D2 ? hint : afterWord == 0 ? Family.D1 : Family.D2;
            // D4 cannot be seen in the text (its "X. – Y" looks like a D1/D2 narrator sentence), so it
            // comes from the hint, unless dash-delimited tags are frequent (e.g. the Romanian variant).
            r.family = hint == Family.D4 && afterWord * 5 < dashLed ? Family.D4 : seen;
        }
        r.inQuoteTags = r.family != null && r.family != Family.D4;
        return r;
    }

    /** The dash family usual for a language; consulted only where the text gives no evidence. */
    private static Family hintFamily(String lang)
    {
        String key = " " + lang + " ";
        return lang.isEmpty() ? null
                : " ru uk lt lv ".contains(key) ? Family.D1
                : " bg pl hu hr pt it vi ".contains(key) ? Family.D2
                : " es ".contains(key) ? Family.D3
                : " fi sv da fr tr el ro en ".contains(key) ? Family.D4 : null;
    }

    // ---- paragraphs -------------------------------------------------------------------------

    private List<Segment> run()
    {
        List<Segment> out = new ArrayList<>();
        Family family = p.family != null ? p.family : Family.D1;
        for (int idx = 0; idx < paragraphs.size(); idx++)
        {
            int s = paragraphs.get(idx)[0];
            int e = paragraphs.get(idx)[1];
            List<int[]> spans = new ArrayList<>();     // {1 = speech / 0 = narration, start, end}, tiling [s, e)
            int lead = leadDash(s, e);
            if (idx < carryEnd)
            {
                add(spans, true, s, e);                 // inside a quote that spans paragraphs
            }
            else if (idx == carryEnd)
            {
                int end = withTrailing(carryClose + 1, e);
                add(spans, true, s, end);
                quoteSpans(idx, end, e, spans);
            }
            else if (lead > 0)
            {
                dashSpans(s, s + lead, e, family, false, spans);
            }
            else
            {
                // "Narration: – Speech" on one line (hr, it, lv, lt), only in a book with dash dialogue.
                int dash = p.dashDialogue ? colonDash(s, e) : -1;
                if (dash >= 0)
                {
                    quoteSpans(idx, s, dash, spans);
                    dashSpans(dash, dash + dashLen(dash, s, e), e, family, false, spans);
                }
                else
                {
                    quoteSpans(idx, s, e, spans);
                }
            }
            emit(spans, out);
        }
        return out;
    }

    /** Trims the spans, glues runs without a letter or digit to a neighbour and appends the segments. */
    private void emit(List<int[]> spans, List<Segment> out)
    {
        List<int[]> kept = new ArrayList<>();
        int pendingStart = -1;
        int pendingEnd = -1;
        for (int[] span : spans)
        {
            int s = skipSpaces(span[1], span[2]);
            int e = span[2];
            while (e > s && isSpace(text.charAt(e - 1)))
            {
                e--;
            }
            if (s >= e)
            {
                continue;
            }
            boolean wordy = false;
            for (int i = s; i < e && !wordy; i++)
            {
                wordy = Character.isLetterOrDigit(text.charAt(i));
            }
            if (!wordy && !kept.isEmpty())
            {
                kept.get(kept.size() - 1)[2] = e;
            }
            else if (!wordy)
            {
                pendingStart = pendingStart < 0 ? s : pendingStart;
                pendingEnd = e;
            }
            else
            {
                kept.add(new int[]{span[0], pendingStart < 0 ? s : pendingStart, e});
                pendingStart = -1;
            }
        }
        if (pendingStart >= 0)
        {
            kept.add(new int[]{0, pendingStart, pendingEnd});      // a paragraph of marks only, e.g. "* * *"
        }
        for (int[] k : kept)
        {
            out.add(new Segment(k[0] == 1 ? Kind.SPEECH : Kind.NARRATION, text.substring(k[1], k[2]), k[1], k[2]));
        }
    }

    // ---- dash rules ---------------------------------------------------------------------------

    /**
     * Cuts {@code [from, to)}, which starts in speech, at its tag boundaries. {@code body} is the
     * first offset after the opening mark (the dialogue dash, or a quote mark when the range is a
     * quote pair). {@code lenient} is the inside-a-quote mode of D2: any spaced dash resumes
     * speech, because there the closing mark proves that the text ends in speech.
     */
    private void dashSpans(int from, int body, int to, Family family, boolean lenient, List<int[]> out)
    {
        boolean speech = true;
        int segStart = from;
        int i = body;
        while (i < to)
        {
            char c = text.charAt(i);
            int len = dashLen(i, from, to);
            int cut = -1;
            if (len == 0)
            {
                // D4: "– Aj! skrek Lisa." A lower-case word after ? or ! continues the sentence: a tag.
                if (family == Family.D4 && speech && (c == '?' || c == '!' || (p.greek && (c == ';' || c == ';'))))
                {
                    int k = i + 1;
                    while (k < to && "?!".indexOf(text.charAt(k)) >= 0)
                    {
                        k++;
                    }
                    if (k < to && isSpace(text.charAt(k)) && lowerAt(skipSpaces(k, to), to))
                    {
                        cut = k;
                    }
                }
            }
            else
            {
                boolean before = i > from && isSpace(text.charAt(i - 1));
                boolean atEnd = i + len >= to;
                boolean after = !atEnd && isSpace(text.charAt(i + len));
                char prev = prevNonSpace(i, segStart);
                boolean punct = prev != 0 && BOUNDARY.indexOf(prev) >= 0;
                if (family == Family.D3)
                {
                    if (speech && before && !after && !atEnd)
                    {
                        cut = i;                                    // " —tag": the raya opens the tag
                    }
                    else if (!speech && !before)
                    {
                        cut = withTrailing(i + len, to);            // "tag—." closes it, with its punctuation
                    }
                }
                else if (before && after)
                {
                    if (family == Family.D1)
                    {
                        // Tag after , . ! ? … ; speech again after the tag's . , : (also ! ? …).
                        cut = punct && (!speech || prev != ':') ? i : -1;
                    }
                    else if (family == Family.D2)
                    {
                        cut = speech || lenient || punct ? i : -1;
                    }
                    else if (!speech)
                    {
                        cut = punct ? i : -1;                       // D4: "…, tag. – Speech"
                    }
                    else if ("?!…".indexOf(prev) >= 0 && lowerAt(skipSpaces(i + len, to), to))
                    {
                        cut = i;                                    // D4 variant: "– Speech? – tag"
                    }
                    else if (punct)
                    {
                        // D4: "– Speech, tag. – Speech". The dash proves a tag ended here; it began
                        // after the last comma of that sentence. No comma: the dash is ordinary.
                        int comma = tagComma(Math.max(segStart, body), i);
                        if (comma >= 0)
                        {
                            add(out, true, segStart, comma + 1);
                            add(out, false, comma + 1, i);
                            segStart = i;
                        }
                    }
                }
            }
            if (cut >= 0)
            {
                add(out, speech, segStart, cut);
                segStart = cut;
                speech = !speech;
            }
            i = Math.max(i + Math.max(len, 1), cut);
        }
        add(out, speech, segStart, to);
    }

    /** Offset of the comma that starts the tag ending just before {@code dash}, or -1. */
    private int tagComma(int lo, int dash)
    {
        int k = dash - 1;
        while (k >= lo && isSpace(text.charAt(k)))
        {
            k--;
        }
        for (k--; k >= lo; k--)                     // k was the tag's own final mark
        {
            char c = text.charAt(k);
            if (isSpace(text.charAt(k + 1)) && c == ',')
            {
                return k;
            }
            if (isSpace(text.charAt(k + 1)) && ".!?".indexOf(c) >= 0)
            {
                return -1;                          // the previous sentence: not part of this tag
            }
        }
        return -1;
    }

    /** Length of the dialogue dash at the paragraph start {@code s}, or 0. */
    private int leadDash(int s, int e)
    {
        int len = dashLen(s, s, e);
        if (len == 0 || s + len >= e)
        {
            return 0;                               // no dash, or a line of dashes (a separator)
        }
        char next = text.charAt(s + len);
        return Character.isDigit(next) || next == '-' || DASHES.indexOf(next) >= 0 ? 0 : len;
    }

    /**
     * Length of the dash token at {@code i}, or 0. A dash character counts anywhere; "--" counts;
     * a single hyphen counts only with a space after it and a space (or the range start) before.
     */
    private int dashLen(int i, int lo, int hi)
    {
        char c = text.charAt(i);
        int n = 1;
        if (DASHES.indexOf(c) >= 0)
        {
            while (i + n < hi && text.charAt(i + n) == c)
            {
                n++;
            }
            return n;
        }
        if (HYPHENS.indexOf(c) < 0)
        {
            return 0;
        }
        while (c == '-' && i + n < hi && text.charAt(i + n) == '-')
        {
            n++;
        }
        if (n > 1)
        {
            return n;
        }
        boolean before = i == lo || isSpace(text.charAt(i - 1));
        boolean after = i + 1 < hi && isSpace(text.charAt(i + 1));
        return before && after ? 1 : 0;
    }

    /** Offset of a spaced dash that follows a colon, or -1. */
    private int colonDash(int s, int e)
    {
        for (int i = s; i < e; i++)
        {
            if (text.charAt(i) == ':')
            {
                int k = skipSpaces(i + 1, e);
                if (k > i + 1 && k < e)
                {
                    int len = dashLen(k, s, e);
                    if (len > 0 && k + len < e && isSpace(text.charAt(k + len)))
                    {
                        return k;
                    }
                }
            }
        }
        return -1;
    }

    // ---- quote rules --------------------------------------------------------------------------

    /** Cuts {@code [from, to)} of paragraph {@code idx}: narration, with each quote pair as speech. */
    private void quoteSpans(int idx, int from, int to, List<int[]> out)
    {
        int paraStart = paragraphs.get(idx)[0];
        int narrationStart = from;
        int i = from;
        while (i < to)
        {
            char c = text.charAt(i);
            String closers = closersFor(c, i, paraStart, to);
            if (closers == null)
            {
                i++;
                continue;
            }
            boolean single = c == '‘' || c == '\'';
            int close = single ? findSingleCloser(i, to, closers.charAt(0)) : indexOfAny(closers, i + 1, to);
            int end;
            if (close >= 0)
            {
                end = withTrailing(close + 1, to);
                if (isQuotedTerm(i, close, paraStart))
                {
                    i = end;                        // stays inside the narration
                    continue;
                }
            }
            else if (single && !(i == paraStart && nextParagraphStartsWith(idx, c)))
            {
                i++;                                // an unpaired single mark is an apostrophe
                continue;
            }
            else
            {
                end = to;                           // multi-paragraph speech: open to the paragraph end
                if (closers.indexOf(c) < 0)
                {
                    findCarry(idx, c, closers);
                }
            }
            add(out, false, narrationStart, i);
            // A tag inside one pair, set off by dashes: «П, — а. — П». Kept only if it ends in speech.
            List<int[]> inner = new ArrayList<>();
            if (p.inQuoteTags)
            {
                dashSpans(i, i + 1, end, p.family, true, inner);
            }
            if (inner.size() > 1 && inner.get(inner.size() - 1)[0] == 1)
            {
                out.addAll(inner);
            }
            else
            {
                add(out, true, i, end);
            }
            narrationStart = end;
            i = end;
        }
        add(out, false, narrationStart, to);
    }

    /**
     * The closing marks for the mark {@code c} when it opens speech at {@code i}, else null. Only
     * the OUTER pair is ever matched: an inner pair uses other characters, so it stays inside.
     */
    private String closersFor(char c, int i, int paraStart, int to)
    {
        switch (c)
        {
            case '„':                                          // „ … “ (Q3) or „ … ” (Q4)
                return "“”\"";
            case '“':                                          // “ … ” (Q1)
                return p.ldquoOpens ? "”" : null;
            case '”':                                          // ” … ” (Q7) or reversed ” … “
                return p.rdquoOpens ? "”“" : null;
            case '«':                                          // « … » (Q5)
                return p.guilOpen == c ? "»" : null;
            case '»':                                          // » … « (Q6), » … » (Q7)
                if (p.guilOpen == c)
                {
                    return p.guilSame ? "»" : "«";
                }
                return i == paraStart ? "»" : null;            // es/el/fr continuation mark at a paragraph start
            case '"':                                               // Q8: opens only when text follows directly
            case '＂':
                return i + 1 < to && !isSpace(text.charAt(i + 1)) ? String.valueOf(c) : null;
            case '「':
                return "」";                                    // 「 」
            case '『':
                return "』";                                    // 『 』
            case '《':
                return "》";                                    // 《 》
            case '﹁':
                return "﹂";                                    // vertical forms
            case '﹃':
                return "﹄";
            case '‘':                                          // ‘ … ’ (Q2) and ' … '
            case '\'':
                return p.singlePrimary && opensSingle(i, paraStart, to) ? (c == '\'' ? "'" : "’") : null;
            default:
                return null;
        }
    }

    /** A single quote opens after a space, a bracket, a dash or another opening mark, with text after it. */
    private boolean opensSingle(int i, int lo, int hi)
    {
        char prev = i == lo ? ' ' : text.charAt(i - 1);
        boolean textFollows = i + 1 < hi && !isSpace(text.charAt(i + 1));
        return textFollows && (isSpace(prev) || "([{\"“„«".indexOf(prev) >= 0
                || DASHES.indexOf(prev) >= 0);
    }

    /**
     * The closing single quote for the one at {@code open}, or -1. A mark with a letter after it
     * (don’t, ’em) or a space before it is an apostrophe. A mark after a word-final s (dogs’) is
     * a possessive, unless nothing better follows or a new quote opens before the next candidate.
     */
    private int findSingleCloser(int open, int to, char closer)
    {
        int weak = -1;
        for (int j = open + 1; j < to; j++)
        {
            char c = text.charAt(j);
            if (weak >= 0 && (c == '‘' || c == '\'') && opensSingle(j, open, to))
            {
                return weak;
            }
            if (c != closer || isSpace(text.charAt(j - 1))
                    || (j + 1 < to && Character.isLetterOrDigit(text.charAt(j + 1))))
            {
                continue;
            }
            if (Character.toLowerCase(text.charAt(j - 1)) != 's')
            {
                return j;
            }
            weak = weak < 0 ? j : weak;
        }
        return weak;
    }

    /** Rule 6 of the class comment: a short quoted term or title in the middle of a sentence. */
    private boolean isQuotedTerm(int open, int close, int paraStart)
    {
        char mark = text.charAt(open);
        if (mark == '「' || mark == '﹁' || !Character.isLetterOrDigit(prevNonSpace(open, paraStart)))
        {
            return false;
        }
        int words = 1;
        for (int k = open + 1; k < close; k++)
        {
            char c = text.charAt(k);
            if (SENTENCE_MARKS.indexOf(c) >= 0)
            {
                return false;
            }
            words += isSpace(c) ? 1 : 0;
        }
        return words <= 4;
    }

    /**
     * A quote left open in paragraph {@code idx}: if a following paragraph holds the closing mark
     * before any new opening mark, the paragraphs up to it are speech. A paragraph that starts
     * with the closing mark (continuation mark) or with a dialogue dash (French « … — … ») is
     * handled by its own rules, so nothing is carried into it.
     */
    private void findCarry(int idx, char opener, String closers)
    {
        for (int q = idx + 1; q < paragraphs.size() && q <= idx + MAX_CARRY_PARAGRAPHS; q++)
        {
            int s = paragraphs.get(q)[0];
            int e = paragraphs.get(q)[1];
            if (leadDash(s, e) > 0)
            {
                return;
            }
            int k = indexOfAny(closers + opener, s, e);
            if (k >= 0)
            {
                if (k > s && text.charAt(k) != opener)
                {
                    carryEnd = q;
                    carryClose = k;
                }
                return;
            }
        }
    }

    private boolean nextParagraphStartsWith(int idx, char c)
    {
        return idx + 1 < paragraphs.size() && text.charAt(paragraphs.get(idx + 1)[0]) == c;
    }

    // ---- character helpers --------------------------------------------------------------------

    /** {@code from} moved past the sentence punctuation written directly after a closing mark. */
    private int withTrailing(int from, int to)
    {
        while (from < to && TRAILING.indexOf(text.charAt(from)) >= 0)
        {
            from++;
        }
        return from;
    }

    private int indexOfAny(String chars, int from, int to)
    {
        for (int j = from; j < to; j++)
        {
            if (chars.indexOf(text.charAt(j)) >= 0)
            {
                return j;
            }
        }
        return -1;
    }

    private int skipSpaces(int from, int to)
    {
        while (from < to && isSpace(text.charAt(from)))
        {
            from++;
        }
        return from;
    }

    /** The last non-space character before {@code i}, not looking before {@code lo}; 0 if none. */
    private char prevNonSpace(int i, int lo)
    {
        for (int k = i - 1; k >= lo; k--)
        {
            if (!isSpace(text.charAt(k)))
            {
                return text.charAt(k);
            }
        }
        return 0;
    }

    private boolean lowerAt(int i, int to)
    {
        return i < to && Character.isLowerCase(text.charAt(i));
    }

    /** Whitespace including the no-break spaces (U+00A0, U+202F) French and Swedish put around marks. */
    private static boolean isSpace(char c)
    {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean blank(String s, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            if (!isSpace(s.charAt(i)))
            {
                return false;
            }
        }
        return true;
    }

    private static void add(List<int[]> out, boolean speech, int start, int end)
    {
        out.add(new int[]{speech ? 1 : 0, start, end});
    }
}
