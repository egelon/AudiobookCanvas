package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Short, unique speaker labels for the grammar-constrained speaker choice list (port of
 * {@code lab/labels.py}, mode "names"). An enum is decoded token by token and the model starts writing a
 * person the way the text names them, so each person gets the label the chunk itself uses most (counted as
 * whole words, as written): unique, never a prefix of another label, built only from capitalised name words
 * (never pronouns). The choice list also accepts a person's other forms, see {@link ChainPasses#speakers}.
 */
final class ChainLabels
{
    private ChainLabels() { }

    private static final Set<String> SKIP = new HashSet<>(Arrays.asList(
            "the", "a", "an", "of", "prince", "princess", "king", "queen", "lord", "lady", "sir", "elder", "captain",
            "unnamed", "mr", "mrs", "miss", "madame", "master", "archmage", "high", "general", "commander", "dame",
            "ii", "iii"));
    private static final Set<String> PRONOUNS = new HashSet<>(Arrays.asList(
            "i", "me", "you", "he", "him", "his", "she", "her", "hers", "it", "its", "we", "us", "they", "them",
            "their", "my", "your", "our"));
    // Python's [^\W\d_](?:[^\W\d_]|['’\-])* : letters, the typographic apostrophe stays inside a name.
    private static final Pattern TOK = Pattern.compile("[\\p{L}\\p{Nl}\\p{No}](?:[\\p{L}\\p{Nl}\\p{No}]|['’\\-])*");

    static List<String> candidates(JsonObject m)
    {
        List<String> forms = new ArrayList<>();
        forms.add(ChainText.string(m, "canonical_name", ""));
        for (String a : ChainText.strings(m, "aliases"))
        {
            if (!a.isEmpty()) { forms.add(a); }
        }
        List<String> out = new ArrayList<>();
        for (String f : forms)
        {
            Matcher mt = TOK.matcher(f);
            while (mt.find())
            {
                String t = mt.group();
                // A possessive ('Arthas's Governess') names SOMEONE ELSE: never a label candidate.
                String tl = ChainText.lower(t);
                if (tl.endsWith("'s") || tl.endsWith("’s") || SKIP.contains(tl)
                        || ChainText.len(t) <= 2 || out.contains(t))
                {
                    continue;
                }
                if (PRONOUNS.contains(ChainText.lower(t))) { continue; }
                out.add(t);
            }
        }
        boolean anyUpper = false;
        for (String t : out) { anyUpper |= ChainText.upperFirst(t); }
        if (anyUpper)
        {
            List<String> caps = new ArrayList<>();
            for (String t : out) { if (ChainText.upperFirst(t)) { caps.add(t); } }
            out = caps;
        }
        for (String f : forms)
        {
            boolean outUpper = false;
            for (String o : out) { outUpper |= ChainText.upperFirst(o); }
            if (!out.contains(f) && (ChainText.upperFirst(f) || !outUpper)) { out.add(f); }
        }
        return out;
    }

    /** canonical name -> label. Most-mentioned person first; a token several people share is a last resort. */
    static Map<String, String> make(List<JsonObject> cast, String text)
    {
        // mentions = the candidate as written, as a whole word ('Son' is not in 'person' or 'Watson')
        final Map<String, Integer> seen = new HashMap<>();
        final java.util.function.ToIntFunction<String> n = c -> seen.computeIfAbsent(c, k -> wordCount(text, k));
        Map<String, String> chosen = new LinkedHashMap<>();
        final List<String> used = new ArrayList<>();
        final Map<String, Set<String>> owners = new HashMap<>();
        final Map<JsonObject, List<String>> cands = new IdentityHashMap<>();
        for (JsonObject m : cast)
        {
            List<String> c = candidates(m);
            cands.put(m, c);
            for (String x : c)
            {
                owners.computeIfAbsent(ChainText.lower(x), k -> new HashSet<>()).add(ChainText.string(m, "canonical_name", ""));
            }
        }
        List<JsonObject> order = new ArrayList<>(cast);
        final Map<JsonObject, Integer> top = new IdentityHashMap<>();
        for (JsonObject m : cast)
        {
            int best = 0;
            for (String x : cands.get(m)) { best = Math.max(best, n.applyAsInt(x)); }
            top.put(m, best);
        }
        order.sort((a, b) -> Integer.compare(top.get(b), top.get(a)));
        for (JsonObject m : order)
        {
            List<String> c = new ArrayList<>(cands.get(m));
            c.sort((a, b) ->
            {
                boolean sa = owners.get(ChainText.lower(a)).size() > 1, sb = owners.get(ChainText.lower(b)).size() > 1;
                if (sa != sb) { return sa ? 1 : -1; }
                return Integer.compare(n.applyAsInt(b), n.applyAsInt(a));
            });
            String lab = null;
            for (String x : c)
            {
                if (!clash(used, x)) { lab = x; break; }
            }
            String canonical = ChainText.string(m, "canonical_name", "");
            if (lab == null)
            {
                lab = clash(used, canonical) ? canonical + " (2)" : canonical;
            }
            chosen.put(canonical, lab);
            used.add(lab);
        }
        return chosen;
    }

    /** How often {@code text} has {@code form} as written, as a whole word (not inside a longer word). */
    static int wordCount(String text, String form)
    {
        if (form.isEmpty()) { return 0; }
        Matcher m = Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(form) + "(?![\\p{L}\\p{N}_])").matcher(text);
        int n = 0;
        while (m.find()) { n++; }
        return n;
    }

    private static boolean clash(List<String> used, String lab)
    {
        if (lab.equals(ChainText.NARRATOR) || lab.equals(ChainText.UNKNOWN)) { return true; }
        for (String u : used)
        {
            if (lab.equals(u) || u.startsWith(lab) || lab.startsWith(u)) { return true; }
        }
        return false;
    }
}
