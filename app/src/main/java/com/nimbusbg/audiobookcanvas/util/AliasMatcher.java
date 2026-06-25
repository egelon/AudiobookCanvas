package com.nimbusbg.audiobookcanvas.util;

import org.apache.commons.text.similarity.JaroWinklerSimilarity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java, offline string-blocking matcher for character alias reconciliation
 * (Phase 2, U4 Stage A in the reconciliation/two-pass plan).
 *
 * <p>This class is a <strong>candidate nominator only</strong>. It groups names whose
 * normalised forms are lexically close (honorific/typo/inflection variants such as
 * {@code "Mr. Smith"} / {@code "Smith"} / {@code "Smtih"}, or Cyrillic inflections
 * {@code "Иван"} / {@code "Ивана"} / {@code "Иване"}). It deliberately does
 * <strong>not</strong> decide, and never applies, any merge. The clusters it returns are
 * hypotheses that an LLM adjudicator (plan unit U1) resolves into merge-vs-split, and a
 * human confirms before any destructive write. Nothing here auto-merges.</p>
 *
 * <p>Safety rule baked in: two multi-token names are never clustered solely because they
 * share a surname / trailing token. {@code "John Smith"} and {@code "Mary Smith"} are kept
 * apart even though their last tokens match — see {@link #pairwiseCandidate(String, String)}.</p>
 *
 * <p>Similarity is Jaro-Winkler (via Apache Commons Text), which rewards a shared prefix and
 * works well for OCR typos and inflected Latin/Cyrillic forms.</p>
 */
public final class AliasMatcher {

    /**
     * Default Jaro-Winkler similarity (on normalised forms) at or above which two names are
     * treated as candidate aliases. Tuned to nominate honorific/typo/inflection variants while
     * keeping distinct given names apart. Only nominates — the LLM (U1) is the final arbiter.
     */
    public static final double DEFAULT_THRESHOLD = 0.90d;

    /**
     * Similarity floor for the given/leading token of two multi-token names. Below this the two
     * names are excluded from the same cluster even if their full-string similarity clears
     * {@link #DEFAULT_THRESHOLD}, so a shared surname alone can never merge them.
     */
    private static final double GIVEN_TOKEN_THRESHOLD = 0.85d;

    /**
     * Similarity floor below which two names are not even candidate duplicates. Pairs scoring
     * under this are never nominated by {@link #findCandidatePairs(Collection)}. This is a
     * deliberately permissive floor (well below {@link #DEFAULT_THRESHOLD}) so the scored list
     * can surface weaker hypotheses for a downstream adjudicator/UI to rank.
     */
    public static final double CANDIDATE_FLOOR = 0.50d;

    private static final JaroWinklerSimilarity JARO_WINKLER = new JaroWinklerSimilarity();

    /** Leading honorifics / titles stripped during normalisation (already lowercased, dots removed). */
    private static final List<String> HONORIFICS = Arrays.asList(
            // English
            "mr", "mrs", "ms", "miss", "dr", "lord", "lady", "sir", "master",
            // Bulgarian
            "г-н", "г-жа", "г-ца"
    );

    private AliasMatcher() {
        // Utility class — not instantiable.
    }

    /**
     * Normalises a raw name for comparison: lowercases, trims, collapses internal whitespace,
     * strips surrounding punctuation/quotes, and removes a single leading honorific/title.
     * Null-safe: returns {@code ""} for null or blank input.
     *
     * @param name raw name (may be null)
     * @return normalised form, never null
     */
    public static String normalize(String name) {
        if (name == null) {
            return "";
        }
        String s = name.trim();
        if (s.isEmpty()) {
            return "";
        }
        s = s.toLowerCase();
        // Strip surrounding punctuation/quotes (straight and typographic) and whitespace.
        s = stripSurrounding(s);
        // Collapse internal whitespace.
        s = s.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) {
            return "";
        }
        s = stripLeadingHonorific(s);
        return s.trim();
    }

    /**
     * Jaro-Winkler similarity in {@code [0, 1]} computed on the {@link #normalize(String)
     * normalised} forms of the two names. Returns 0 when either normalised form is empty.
     *
     * @param a first name (may be null)
     * @param b second name (may be null)
     * @return similarity in {@code [0, 1]}
     */
    public static double similarity(String a, String b) {
        String na = normalize(a);
        String nb = normalize(b);
        if (na.isEmpty() || nb.isEmpty()) {
            return 0d;
        }
        if (na.equals(nb)) {
            return 1d;
        }
        return JARO_WINKLER.apply(na, nb);
    }

    /**
     * Groups the given names into candidate alias clusters using {@link #DEFAULT_THRESHOLD}.
     *
     * @param names input names (nulls/blanks ignored)
     * @return candidate clusters, each of size {@code >= 2}; order not significant
     */
    public static List<List<String>> findCandidateClusters(Collection<String> names) {
        return findCandidateClusters(names, DEFAULT_THRESHOLD);
    }

    /**
     * Groups the given names into candidate alias clusters whose pairwise normalised
     * Jaro-Winkler similarity is {@code >= threshold}, via union-find / connected components.
     *
     * <p>Inputs are de-duplicated case-insensitively (one representative kept per distinct
     * input). Singletons are not candidates and are omitted, so every returned inner list has
     * size {@code >= 2}. The surname-only guard ({@link #pairwiseCandidate(String, String)})
     * is applied to every pair before it can form an edge.</p>
     *
     * @param names     input names (nulls/blanks ignored)
     * @param threshold similarity threshold in {@code [0, 1]}
     * @return candidate clusters, each of size {@code >= 2}; order not significant
     */
    public static List<List<String>> findCandidateClusters(Collection<String> names, double threshold) {
        List<String> reps = distinctRepresentatives(names);
        int n = reps.size();
        if (n < 2) {
            return new ArrayList<>();
        }

        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }

        // Pre-normalise once.
        String[] norm = new String[n];
        for (int i = 0; i < n; i++) {
            norm[i] = normalize(reps.get(i));
        }

        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (norm[i].isEmpty() || norm[j].isEmpty()) {
                    continue;
                }
                double sim = norm[i].equals(norm[j]) ? 1d : JARO_WINKLER.apply(norm[i], norm[j]);
                if (sim >= threshold && pairwiseCandidate(norm[i], norm[j])) {
                    union(parent, i, j);
                }
            }
        }

        // Collect connected components, preserving first-seen order of representatives.
        Map<Integer, List<String>> components = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            components.computeIfAbsent(root, k -> new ArrayList<>()).add(reps.get(i));
        }

        List<List<String>> clusters = new ArrayList<>();
        for (List<String> component : components.values()) {
            if (component.size() >= 2) {
                clusters.add(component);
            }
        }
        return clusters;
    }

    /**
     * Immutable carrier for a single nominated candidate duplicate pair and its normalised
     * Jaro-Winkler similarity. {@link #getA() a}/{@link #getB() b} are the original (representative)
     * names; {@link #getSimilarity() similarity} is in {@code [0, 1]}.
     */
    public static final class CandidatePair {
        public final String a;
        public final String b;
        public final double similarity;

        public CandidatePair(String a, String b, double similarity) {
            this.a = a;
            this.b = b;
            this.similarity = similarity;
        }

        public String getA() {
            return a;
        }

        public String getB() {
            return b;
        }

        public double getSimilarity() {
            return similarity;
        }
    }

    /**
     * Nominates candidate duplicate pairs with a similarity score, sorted by similarity
     * descending. For every distinct pair of input names (de-duplicated case-insensitively using
     * the same representative rule as {@link #findCandidateClusters(Collection)}), the normalised
     * Jaro-Winkler {@link #similarity(String, String) similarity} is computed; the pair is included
     * iff the similarity is {@code >= }{@link #CANDIDATE_FLOOR} <em>and</em> it passes the same
     * surname-only guard ({@link #pairwiseCandidate(String, String)}) used for clustering, so two
     * multi-token names with dissimilar given/leading tokens are excluded even when their full
     * strings are similar.
     *
     * <p>This only NOMINATES candidates with a score — it never decides or applies any merge.</p>
     *
     * @param names input names (nulls/blanks ignored)
     * @return candidate pairs sorted by similarity descending; never null
     */
    public static List<CandidatePair> findCandidatePairs(Collection<String> names) {
        List<String> reps = distinctRepresentatives(names);
        int n = reps.size();
        List<CandidatePair> pairs = new ArrayList<>();
        if (n < 2) {
            return pairs;
        }

        String[] norm = new String[n];
        for (int i = 0; i < n; i++) {
            norm[i] = normalize(reps.get(i));
        }

        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (norm[i].isEmpty() || norm[j].isEmpty()) {
                    continue;
                }
                double sim = norm[i].equals(norm[j]) ? 1d : JARO_WINKLER.apply(norm[i], norm[j]);
                if (sim >= CANDIDATE_FLOOR && pairwiseCandidate(norm[i], norm[j])) {
                    pairs.add(new CandidatePair(reps.get(i), reps.get(j), sim));
                }
            }
        }

        pairs.sort(Comparator.comparingDouble((CandidatePair p) -> p.similarity).reversed());
        return pairs;
    }

    // ---------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------

    /**
     * Decides whether a pair of normalised names may form a clustering edge, applying the
     * surname-only safety rule. If <em>both</em> names are multi-token, their leading (given)
     * tokens must themselves be similar; otherwise the pair is rejected so that a shared
     * trailing surname cannot merge distinct people. Single-token vs. multi-token where one
     * contains the other (e.g. {@code "smith"} vs {@code "smith"} after honorific strip) is
     * allowed by the full-string threshold.
     */
    private static boolean pairwiseCandidate(String normA, String normB) {
        String[] ta = normA.split(" ");
        String[] tb = normB.split(" ");
        if (ta.length > 1 && tb.length > 1) {
            double givenSim = JARO_WINKLER.apply(ta[0], tb[0]);
            return givenSim >= GIVEN_TOKEN_THRESHOLD;
        }
        return true;
    }

    /**
     * Keeps one representative per distinct input, de-duplicating case-insensitively on the raw
     * string (lowercased + whitespace-collapsed) — <em>not</em> on the normalised form, so that
     * inputs differing only by honorific/punctuation (e.g. {@code "Smith"} vs {@code "Mr. Smith"})
     * are preserved as separate representatives and can themselves be nominated as aliases.
     * Inputs that normalise to empty are dropped.
     */
    private static List<String> distinctRepresentatives(Collection<String> names) {
        List<String> reps = new ArrayList<>();
        if (names == null) {
            return reps;
        }
        Map<String, Boolean> seen = new HashMap<>();
        for (String name : names) {
            if (name == null) {
                continue;
            }
            if (normalize(name).isEmpty()) {
                continue;
            }
            String key = name.trim().toLowerCase().replaceAll("\\s+", " ");
            if (seen.putIfAbsent(key, Boolean.TRUE) == null) {
                reps.add(name);
            }
        }
        return reps;
    }

    private static String stripSurrounding(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isStrippable(s.charAt(start))) {
            start++;
        }
        while (end > start && isStrippable(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isStrippable(char c) {
        if (Character.isWhitespace(c)) {
            return true;
        }
        // Quotes (straight + typographic) and common edge punctuation.
        switch (c) {
            case '"':
            case '\'':
            case '‘': // ‘
            case '’': // ’
            case '“': // “
            case '”': // ”
            case '.':
            case ',':
            case ';':
            case ':':
            case '!':
            case '?':
            case '(':
            case ')':
            case '[':
            case ']':
            case '{':
            case '}':
            case '*':
            case '_':
            case '-':
            case '—': // em dash
            case '–': // en dash
                return true;
            default:
                return false;
        }
    }

    /** Removes a single leading honorific token (e.g. "mr smith" -> "smith"), if present. */
    private static String stripLeadingHonorific(String s) {
        int space = s.indexOf(' ');
        String firstToken = space < 0 ? s : s.substring(0, space);
        // Drop trailing dot already handled by surrounding strip, but the first token may still
        // carry a dot if it was internal (e.g. "mr.smith" is unusual) — normalise it here too.
        String firstTokenNoDot = firstToken.replace(".", "");
        if (HONORIFICS.contains(firstTokenNoDot)) {
            if (space < 0) {
                // The whole string is just an honorific — keep it rather than emptying.
                return s;
            }
            return s.substring(space + 1).trim();
        }
        return s;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
    }
}
