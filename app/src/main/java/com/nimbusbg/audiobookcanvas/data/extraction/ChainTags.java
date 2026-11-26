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
 * Deterministic speech-tag rules applied after the speaker pass (port of {@code lab/tags.py}; English
 * speech verbs, so on other languages they simply never fire):
 * <ul>
 * <li>{@link #resolve}: a speech line directly followed by a narration that opens with
 *     "&lt;Name&gt; &lt;speech verb&gt;" / "&lt;speech verb&gt; &lt;Name&gt;" is that Name's line, when the name
 *     token-matches exactly one person (reaction verbs such as "sighed" are not speech verbs).</li>
 * <li>{@link #continuations}: speech, a narration that is ONLY a speech tag, speech = the same speaker.</li>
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
    private static final String NAME = "((?:[A-Z][\\p{L}\\p{N}_'’-]+)(?:" + S + "+[A-Z][\\p{L}\\p{N}_'’-]+){0,2})";
    private static final Pattern[] PATS = {
            Pattern.compile("^" + S + "*" + NAME + S + "+(?:" + V + ")\\b"),   // 'Lothar replied.'
            Pattern.compile("^" + S + "*(?:" + V + ")" + S + "+" + NAME + "\\b")}; // 'said Blackmoore'

    /** {segment index: canonical name} for speech lines with an explicit NAME tag right after them. */
    static Map<Integer, String> resolve(List<ChainSegment> segs, List<JsonObject> cast)
    {
        Map<String, Set<String>> forms = new LinkedHashMap<>();
        for (JsonObject m : cast)
        {
            List<String> fs = new ArrayList<>();
            fs.add(ChainText.string(m, "canonical_name", ""));
            fs.addAll(ChainText.strings(m, "aliases"));
            Set<String> toks = forms.computeIfAbsent(ChainText.string(m, "canonical_name", ""), k -> new HashSet<>());
            toks.clear();
            for (String f : fs)
            {
                for (String t : ChainText.tokens(f))
                {
                    if (ChainText.len(t) > 2) { toks.add(t); }
                }
            }
        }
        Map<Integer, String> out = new LinkedHashMap<>();
        for (int k = 0; k < segs.size(); k++)
        {
            if (!segs.get(k).speech || k + 1 >= segs.size() || segs.get(k + 1).speech) { continue; }
            String nxt = segs.get(k + 1).text;
            for (Pattern p : PATS)
            {
                Matcher mt = p.matcher(nxt);
                if (!mt.lookingAt()) { continue; }
                Set<String> tk = ChainText.tokens(mt.group(1));
                List<String> hits = new ArrayList<>();
                for (Map.Entry<String, Set<String>> e : forms.entrySet())
                {
                    if (!tk.isEmpty() && e.getValue().containsAll(tk)) { hits.add(e.getKey()); }
                }
                if (hits.size() == 1) { out.put(k, hits.get(0)); }
                break;
            }
        }
        return out;
    }

    private static final Pattern PURE_TAG = Pattern.compile("^" + S + "*(?:[A-Z][\\p{L}\\p{N}_'’-]+(?:" + S
            + "+[A-Z][\\p{L}\\p{N}_'’-]+){0,2}|[Hh]e|[Ss]he|[Tt]hey|[Ww]e|I|[Tt]he " + W + "+(?: " + W + "+)?)"
            + S + "+(?:" + V + ")\\b(?<tail>[\\p{L}\\p{N}_\\s\\p{Z},’'-]{0,25})[.,]" + S + "*$");
    private static final Pattern AND = Pattern.compile("\\band\\b");

    /** [(k, j)]: speech line k continues speech line j = k-2 across a pure speech tag at k-1. */
    static List<int[]> continuations(List<ChainSegment> segs)
    {
        List<int[]> out = new ArrayList<>();
        for (int k = 2; k < segs.size(); k++)
        {
            if (segs.get(k).speech && !segs.get(k - 1).speech && segs.get(k - 2).speech)
            {
                Matcher m = PURE_TAG.matcher(segs.get(k - 1).text);
                if (m.find() && !AND.matcher(m.group("tail")).find())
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
