package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The chain's roster handling (ports of {@code snap_to_roster} in {@code lab/passes2.py} and
 * {@code clean_aliases} / {@code merge_roster} at {@code roster_hygiene: 2} in {@code chain.py}).
 *
 * <p>Why: the cast pass sees one chunk, and a model readily lists another person's name or a pronoun as
 * someone's alias ('Varian Wrynn' on Arthas, 'she' on Jaina). Exact-name reconciliation would then merge
 * different people, and the alias becomes a speaker label. The roster is a name &rarr; person map (person =
 * the cast-schema object: canonical_name, aliases, gender, age, role, prominence).</p>
 */
final class ChainRoster
{
    private ChainRoster() { }

    private static final Set<String> PRONOUNS = new HashSet<>(Arrays.asList(
            "i", "me", "you", "he", "him", "his", "she", "her", "hers", "it", "we", "us", "they", "them"));
    private static final Set<String> TITLES = new HashSet<>(Arrays.asList(
            "the", "a", "an", "of", "prince", "princess", "king", "queen", "lord", "lady", "sir", "elder", "captain",
            "mr", "mrs", "miss", "master", "archmage", "high", "general", "lieutenant", "admiral", "commander", "dame",
            "unnamed"));
    private static final Set<String> GENERIC = new HashSet<>(Arrays.asList("the", "a", "an", "his", "her", "their"));

    /**
     * The app reconciles cast names EXACTLY (case-insensitive), so 'Arthas Menethil' next to the roster's
     * 'Prince Arthas Menethil' would mint a duplicate: an entry is snapped to the ONE roster name it
     * token-matches, the model's spelling kept as an alias. Ambiguous matches are left alone.
     */
    static List<JsonObject> snapToRoster(List<JsonObject> cast, List<String> roster)
    {
        List<JsonObject> out = new ArrayList<>();
        for (JsonObject m0 : cast)
        {
            JsonObject m = m0.deepCopy();
            List<String> aliases = ChainText.strings(m, "aliases");
            m.add("aliases", ChainText.array(aliases));
            String canonical = ChainText.string(m, "canonical_name", "");
            List<String> forms = new ArrayList<>();
            forms.add(canonical);
            forms.addAll(aliases);
            List<String> proper = new ArrayList<>();
            for (String f : forms)
            {
                List<String> w = ChainText.split(f);
                if (!w.isEmpty() && !GENERIC.contains(ChainText.lower(w.get(0)))) { proper.add(f); }
            }
            boolean exact = false;
            for (String f : forms)
            {
                for (String r : roster) { exact |= ChainText.lower(f).equals(ChainText.lower(r)); }
            }
            if (!exact)
            {
                List<String> hits = new ArrayList<>();
                for (String r : roster)
                {
                    if (ChainText.namesMatch(proper, java.util.Collections.singletonList(r))) { hits.add(r); }
                }
                if (hits.size() == 1)
                {
                    if (!aliases.contains(canonical))
                    {
                        aliases.add(canonical);
                        m.add("aliases", ChainText.array(aliases));
                    }
                    m.addProperty("canonical_name", hits.get(0));
                }
            }
            out.add(m);
        }
        return out;
    }

    static Set<String> nameToks(String f)
    {
        Set<String> out = new HashSet<>();
        for (String t : ChainText.split(f.replace(",", " ")))
        {
            out.add(ChainText.strip(ChainText.lower(t), "'’"));
        }
        out.removeAll(TITLES);
        return out;
    }

    static boolean proper(String f)
    {
        List<String> w = ChainText.split(f);
        int caps = 0;
        for (String t : w) { if (ChainText.upperFirst(t)) { caps++; } }
        return caps >= 2 && caps == w.size() && !ChainText.lower(w.get(0)).equals("the");
    }

    private static boolean intersects(Set<String> a, Set<String> b)
    {
        for (String x : a) { if (b.contains(x)) { return true; } }
        return false;
    }

    /**
     * Drops aliases that are pronouns, or another person's name / a full proper name sharing no name word
     * with this person's own, or (for a person with a name of their own) a one-word capitalised alias that is
     * another person's name word ('Varian' on Arthas).
     */
    static JsonObject cleanAliases(JsonObject m, List<String> others)
    {
        String canonical = ChainText.string(m, "canonical_name", "");
        Set<String> own = nameToks(canonical);
        Set<String> taken = new HashSet<>();
        for (String o : others) { taken.add(ChainText.lower(o)); }
        boolean named = false;
        for (String t : ChainText.split(canonical))
        {
            named |= ChainText.upperFirst(t) && !TITLES.contains(ChainText.lower(t));
        }
        Set<String> otherToks = new HashSet<>();
        if (named)
        {
            for (String o : others) { otherToks.addAll(nameToks(o)); }
            otherToks.removeAll(own);
        }
        List<String> keep = new ArrayList<>();
        for (String a : ChainText.strings(m, "aliases"))
        {
            if (a.isEmpty() || PRONOUNS.contains(ChainText.lower(a))) { continue; }
            if ((proper(a) || taken.contains(ChainText.lower(a))) && !intersects(nameToks(a), own)) { continue; }
            if (ChainText.split(a).size() == 1 && ChainText.upperFirst(a)
                    && otherToks.contains(ChainText.strip(ChainText.lower(a), "'’")))
            {
                continue;
            }
            keep.add(a);
        }
        return ChainText.with(m, "aliases", ChainText.array(keep));
    }

    /**
     * Merges this chunk's cast into {@code roster} (in place) and returns the cast after alias cleaning:
     * an entry whose canonical name or aliases equal a roster person's name or aliases (case-insensitive)
     * updates that person, else it is a new person. A full proper name linked to an unrelated person only
     * through an alias stays its own person; what a merge adds is cleaned against the person it joins.
     */
    static List<JsonObject> merge(Map<String, JsonObject> roster, List<JsonObject> cast)
    {
        List<String> names = new ArrayList<>();
        for (JsonObject c : cast) { names.add(ChainText.string(c, "canonical_name", "")); }
        names.addAll(roster.keySet());
        List<JsonObject> cleaned = new ArrayList<>();
        for (JsonObject m : cast)
        {
            String cn = ChainText.string(m, "canonical_name", "");
            List<String> others = new ArrayList<>();
            for (String n : names) { if (!n.equals(cn)) { others.add(n); } }
            cleaned.add(cleanAliases(m, others));
        }
        for (JsonObject m : cleaned)
        {
            String cn = ChainText.string(m, "canonical_name", "");
            Set<String> forms = new HashSet<>();
            forms.add(ChainText.lower(cn));
            for (String a : ChainText.strings(m, "aliases")) { forms.add(ChainText.lower(a)); }
            String hit = null;
            for (Map.Entry<String, JsonObject> e : roster.entrySet())
            {
                boolean aliasHit = false;
                for (String a : ChainText.strings(e.getValue(), "aliases")) { aliasHit |= forms.contains(ChainText.lower(a)); }
                if (forms.contains(ChainText.lower(e.getKey())) || aliasHit) { hit = e.getKey(); break; }
            }
            if (hit != null && proper(cn) && !forms.contains(ChainText.lower(hit))
                    && !intersects(nameToks(cn), nameToks(hit)))
            {
                hit = null;
            }
            if (hit == null)
            {
                roster.put(cn, m.deepCopy());
                continue;
            }
            JsonObject r = roster.get(hit);
            TreeSet<String> merged = new TreeSet<>(ChainText.strings(r, "aliases"));
            merged.addAll(ChainText.strings(m, "aliases"));
            if (!cn.equals(hit)) { merged.add(cn); }
            r.add("aliases", ChainText.array(merged));
            List<String> others = new ArrayList<>();
            for (String n : roster.keySet()) { if (!n.equals(hit)) { others.add(n); } }
            JsonObject asHit = ChainText.with(r, "canonical_name", new JsonPrimitive(hit));
            r.add("aliases", cleanAliases(asHit, others).get("aliases"));
            String rg = ChainText.string(r, "gender", null);
            JsonElement mg = m.get("gender");
            if ((rg == null || rg.equals("unknown")) && !"unknown".equals(ChainText.string(m, "gender", null)))
            {
                r.add("gender", mg == null ? com.google.gson.JsonNull.INSTANCE : mg);
            }
            String ma = ChainText.string(m, "age", null);
            if (ma != null && !ma.equals("unknown")) { r.add("age", m.get("age")); }
        }
        return cleaned;
    }

    /** The people the speaker / scene passes choose from: {@code dict(r, canonical_name=n)} per roster entry. */
    static List<JsonObject> people(Map<String, JsonObject> roster)
    {
        List<JsonObject> out = new ArrayList<>();
        for (Map.Entry<String, JsonObject> e : roster.entrySet())
        {
            out.add(ChainText.with(e.getValue(), "canonical_name", new JsonPrimitive(e.getKey())));
        }
        return out;
    }

    /** Roster text for the cast pass: "name | gender | age" per person. */
    static String rosterText(Map<String, JsonObject> roster)
    {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, JsonObject> e : roster.entrySet())
        {
            if (sb.length() > 0) { sb.append('\n'); }
            sb.append(e.getKey()).append(" | ").append(ChainText.string(e.getValue(), "gender", "unknown"))
              .append(" | ").append(ChainText.string(e.getValue(), "age", "unknown"));
        }
        return sb.toString();
    }

    static Map<String, JsonObject> newRoster()
    {
        return new LinkedHashMap<>();
    }
}
