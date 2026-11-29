package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic speech-tag rules applied after the speaker pass (port of the v2 rules in {@code lab/tags.py};
 * English speech verbs, so on other languages they simply never fire). They use text cues only, because a
 * chunk's lines keep no paragraph breaks, and were cut against PDNC's human speaker labels (28 novels, see
 * the lab LEDGER):
 * <ul>
 * <li>{@link #resolve}: a speech line directly followed by a narration that opens with a NAME tag is that
 *     person's line. "said Name" always counts. "Name said" counts when the quote stops on a comma, or when
 *     the punctuation follows the verb at once and the narration ends its sentence: "Name began to think ..."
 *     is narrative, and "Name said," / "Name said:" after a finished quote introduces the NEXT quote. A name
 *     may open with "the" or an abbreviated title ("said the Mouse", "said Mr. Bennet"), and must mean
 *     exactly one person.</li>
 * <li>{@link #continuations}: speech, a narration that is ONLY a speech tag ending in a comma, speech = one
 *     sentence by one speaker, when the first quote stops on a comma or the second starts in lower case. A
 *     tag that ends in a full stop is left to the model.</li>
 * <li>{@link #scareQuotes}: a quoted word or short phrase inside a narration sentence is narration.</li>
 * </ul>
 */
final class ChainTags
{
    private ChainTags() { }

    static final String[] VERBS = {"said", "says", "asked", "asks", "replied", "replies", "answered", "whispered",
            "murmured", "muttered", "shouted", "yelled", "cried", "called", "growled", "snapped", "grumbled", "sobbed",
            "added", "continued", "began", "hissed", "barked", "roared", "breathed", "insisted", "agreed",
            "admitted", "declared", "demanded", "exclaimed", "protested", "repeated", "responded", "retorted",
            "stammered", "spoke", "teased", "told", "urged", "warned", "wondered", "offered", "pressed", "intoned",
            "rumbled", "drawled", "mumbled", "pleaded", "screamed", "shrieked", "spat", "stated", "boomed"};
    private static final String V = String.join("|", VERBS);
    // Python's \w and \s on str patterns are Unicode; spelled out so Android and the JVM agree.
    private static final String W = "[\\p{L}\\p{N}_]";
    private static final String S = "[\\s\\p{Z}]";
    private static final String NAME_CHAR = "[\\p{L}\\p{N}_'’-]";
    /** A word boundary after a verb or a name: Python's {@code \b} / {@code (?![\w'’-])}. */
    private static final String VERB_END = "(?!" + W + ")";
    private static final String NAME_END = "(?!" + NAME_CHAR + ")";
    private static final String HON = "(?:Mr|Mrs|Ms|Dr|St|Mme|Mlle|Rev|Col|Capt|Gen|Prof|Lt|Sgt|Hon|Messrs)\\.";
    private static final String WORD2 = "(?:" + HON + "|[A-Z]" + NAME_CHAR + "+)";   // 'Bennet' or 'Mr.'
    private static final String NAMES = "(?:[Tt]he" + S + "+)?" + WORD2 + "(?:" + S + "+" + WORD2 + "){0,2}";
    private static final Pattern NAME_FIRST = Pattern.compile("^" + S + "*(" + NAMES + ")" + S + "+(?:" + V + ")"
            + VERB_END);                                                                // 'Lothar replied.'
    private static final Pattern VERB_FIRST = Pattern.compile("^" + S + "*(?:" + V + ")" + S + "+(" + NAMES + ")"
            + NAME_END);                                                                // 'said the Mouse'
    private static final Pattern ENDS_COMMA = Pattern.compile(",[\\s\\p{Z}\"'”’»]*$");
    private static final Pattern PUNCT_NEXT = Pattern.compile("^" + S + "*[.,;:!?]");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?]" + S + "*$");
    private static final Pattern LETTER = Pattern.compile("[\\p{L}\\p{Nl}\\p{No}]");
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}\\u0085\\u001c-\\u001f]+");
    private static final Set<String> GENDERED = new HashSet<>(java.util.Arrays.asList(
            "mr", "mrs", "ms", "miss", "mme", "mlle", "madame", "lady", "lord", "sir"));

    /** A name as written, for whole-form comparison: "Mr. Bennet" = "mr bennet", "The Mouse" = "mouse". */
    static String form(String f)
    {
        String s = SPACES.matcher(f.replace(".", " ").replace("’", "'")).replaceAll(" ");
        s = ChainText.strip(s, " ").toLowerCase(java.util.Locale.ROOT);
        return s.startsWith("the ") ? s.substring(4) : s;
    }

    /** {segment index: canonical name} for speech lines with an explicit NAME tag right after them. */
    static Map<Integer, String> resolve(List<ChainSegment> segs, List<JsonObject> cast)
    {
        Map<String, List<String>> exact = new LinkedHashMap<>();
        Map<String, Set<String>> toks = new LinkedHashMap<>();
        for (JsonObject m : cast)
        {
            String cn = ChainText.string(m, "canonical_name", "");
            List<String> fs = new ArrayList<>();
            fs.add(cn);
            fs.addAll(ChainText.strings(m, "aliases"));
            Set<String> t = toks.computeIfAbsent(cn, k -> new HashSet<>());
            t.clear();
            for (String f : fs)
            {
                List<String> who = exact.computeIfAbsent(form(f), k -> new ArrayList<>());
                if (!who.contains(cn)) { who.add(cn); }
                for (String x : ChainText.tokens(f))
                {
                    if (ChainText.len(x) > 2) { t.add(x); }
                }
            }
        }
        Map<Integer, String> out = new LinkedHashMap<>();
        for (int k = 0; k < segs.size(); k++)
        {
            if (!segs.get(k).speech || k + 1 >= segs.size() || segs.get(k + 1).speech) { continue; }
            String nxt = segs.get(k + 1).text;
            Matcher mt = VERB_FIRST.matcher(nxt);
            if (!mt.lookingAt())
            {
                mt = NAME_FIRST.matcher(nxt);
                if (!mt.lookingAt()) { continue; }
                if (!ENDS_COMMA.matcher(segs.get(k).text).find()
                        && !(PUNCT_NEXT.matcher(nxt.substring(mt.end())).lookingAt()
                        && SENTENCE_END.matcher(nxt).find()))
                {
                    continue;
                }
            }
            String who = who(mt.group(1), exact, toks);
            if (who != null) { out.put(k, who); }
        }
        return out;
    }

    /**
     * The ONE person a tag's name means, else null. A whole-form match ("Mrs. Bennet") beats name words,
     * which cannot tell her from "Mr. Bennet"; a bare word ("John") must not fit a second person's name words.
     */
    private static String who(String raw, Map<String, List<String>> exact, Map<String, Set<String>> toks)
    {
        String form = form(raw);
        String[] words = form.split(" ");
        List<String> ex = exact.get(form);
        Set<String> tk = ChainText.tokens(raw);
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : toks.entrySet())
        {
            if (!tk.isEmpty() && e.getValue().containsAll(tk)) { hits.add(e.getKey()); }
        }
        if (ex != null && ex.size() == 1)
        {
            boolean onlyThem = true;
            for (String h : hits) { onlyThem &= h.equals(ex.get(0)); }
            if (words.length > 1 || onlyThem) { return ex.get(0); }
        }
        if ((ex == null || ex.isEmpty()) && hits.size() == 1)
        {
            for (String w : words)
            {
                if (GENDERED.contains(w)) { return null; }
            }
            return hits.get(0);
        }
        return null;
    }

    private static final String SUBJ = "(?:" + NAMES + "|[Hh]e|[Ss]he|[Tt]hey|[Ww]e|I|(?:[Tt]he|[Hh]is|[Hh]er|[Mm]y) "
            + W + "+(?: " + W + "+)?)";
    private static final Pattern PURE_TAG = Pattern.compile("^" + S + "*(?:" + SUBJ + S + "+(?:" + V + ")|(?:" + V + ")"
            + S + "+" + SUBJ + ")" + NAME_END + "(?<tail>[\\p{L}\\p{N}_\\s\\p{Z},’'-]{0,25})," + S + "*$");
    private static final Pattern AND = Pattern.compile("\\band\\b");

    /**
     * [(k, j)]: speech line k carries on the sentence of speech line j = k-2 across a pure speech tag that
     * ends in a comma ("Well," he said, "that is all.").
     */
    static List<int[]> continuations(List<ChainSegment> segs)
    {
        List<int[]> out = new ArrayList<>();
        for (int k = 2; k < segs.size(); k++)
        {
            if (segs.get(k).speech && !segs.get(k - 1).speech && segs.get(k - 2).speech)
            {
                Matcher m = PURE_TAG.matcher(segs.get(k - 1).text);
                if (!m.find() || AND.matcher(m.group("tail")).find()) { continue; }
                Matcher first = LETTER.matcher(segs.get(k).text);
                boolean lower = first.find() && Character.isLowerCase(first.group().codePointAt(0));
                if (ENDS_COMMA.matcher(segs.get(k - 2).text).find() || lower)
                {
                    out.add(new int[]{k, k - 2});
                }
            }
        }
        return out;
    }

    private static final Pattern WORDS = Pattern.compile(W + "+");
    private static final Pattern QE = Pattern.compile("[?!]");
    private static final Pattern ENDS_IN_LETTER = Pattern.compile("[\\p{L}\\p{Nl}\\p{No}]" + S + "*$");
    private static final Pattern SAY_BEFORE = Pattern.compile("\\b(?:" + V + ")" + S + "*$", Pattern.CASE_INSENSITIVE);

    /** Speech segments that are a quoted word or phrase (at most 3 words) inside a narration sentence. */
    static List<Integer> scareQuotes(List<ChainSegment> segs)
    {
        List<Integer> out = new ArrayList<>();
        for (int k = 1; k < segs.size(); k++)
        {
            if (!segs.get(k).speech || segs.get(k - 1).speech) { continue; }
            String t = segs.get(k).text, prev = segs.get(k - 1).text;
            int words = 0;
            Matcher w = WORDS.matcher(t);
            while (w.find()) { words++; }
            if (words <= 3 && !QE.matcher(t).find() && ENDS_IN_LETTER.matcher(prev).find()
                    && !SAY_BEFORE.matcher(prev).find())
            {
                out.add(k);
            }
        }
        return out;
    }
}
