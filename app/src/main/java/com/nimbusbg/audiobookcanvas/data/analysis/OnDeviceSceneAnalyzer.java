package com.nimbusbg.audiobookcanvas.data.analysis;

import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * Free, offline scene analyzer — the no-LLM / no-network analysis source for the
 * free tier. It reads raw book text and emits {@link SceneDraft}s with
 * <b>valence/arousal only</b> (atmosphere family + intensity are derived later at
 * persist time by {@code SceneRepository}; analyzers stay V-A only, see
 * {@code SceneDraft}).
 *
 * <p>Two independent signals drive the output:
 * <ul>
 *   <li><b>WHICH setting</b> — keyword spotting against an injected
 *       {@code effectKey → stems} dictionary (e.g. {@code rain:[rain,storm,
 *       thunder]}). Production loads the dictionary from a bundled asset; the
 *       constructor takes the map so unit tests inject a fixture.</li>
 *   <li><b>HOW intense / what mood</b> — a compact, AFINN-style word→score
 *       sentiment lexicon (NOT NRC — licensing). Valence is the mean score of
 *       matched words; arousal is derived from the density of charged words,
 *       exclamation marks, ALL-CAPS ratio and short-sentence cadence.</li>
 * </ul>
 *
 * <p>The signals are computed over a sliding token window (~{@value
 * #DEFAULT_WINDOW_TOKENS} tokens, ~{@value #DEFAULT_OVERLAP} overlap), the V-A
 * series is EMA-smoothed (alpha {@value #DEFAULT_EMA_ALPHA}), and a new scene is
 * started when smoothed V-A drifts past a threshold ({@value
 * #DEFAULT_VA_THRESHOLD}) OR the dominant setting changes. Every segment boundary
 * is snapped to the nearest <i>safe</i> boundary — a paragraph break
 * ({@code \n\n}), else a single {@code \n} — so a cut never lands mid-paragraph,
 * mid-word or mid-multibyte-sequence.
 *
 * <p><b>All offsets are UTF-8 BYTE offsets</b> into the immutable source
 * ({@code [start, end)}, end exclusive), consistent with {@code ChunkOffsets},
 * {@code BookSourceRepository.readSpan} and {@code Scene}. This whole class is
 * pure (no Android / Context / IO) and fully unit-testable; loading the asset
 * dictionary via {@code Context} is a thin wrapper that lives elsewhere.
 */
public final class OnDeviceSceneAnalyzer {

    // ---- Tuning defaults (recorded in the soundscape handoff log) ----
    /** Sliding window size in tokens. */
    public static final int DEFAULT_WINDOW_TOKENS = 400;
    /** Fraction of a window that overlaps the previous window (~15%). */
    public static final double DEFAULT_OVERLAP = 0.15;
    /** EMA smoothing factor for the per-window V-A series. */
    public static final double DEFAULT_EMA_ALPHA = 0.4;
    /** Euclidean V-A drift (from the segment anchor) that starts a new scene. */
    public static final double DEFAULT_VA_THRESHOLD = 0.35;

    // ---- Arousal model weights (sum to 1.0 so arousal stays in [0,1]) ----
    private static final double W_CHARGED = 0.50;
    private static final double W_EXCLAMATION = 0.25;
    private static final double W_ALL_CAPS = 0.15;
    private static final double W_CADENCE = 0.10;
    /** |score| at/above which a lexicon word counts as "charged" (for arousal). */
    private static final double CHARGED_THRESHOLD = 0.5;
    /** Reference sentence length (words); shorter sentences ramp arousal up. */
    private static final double REF_SENTENCE_WORDS = 25.0;

    private final Map<String, List<String>> settingDict;
    private final Map<String, Double> lexicon;
    private final int windowTokens;
    private final double overlap;
    private final double emaAlpha;
    private final double vaThreshold;

    /**
     * Production constructor: inject the setting dictionary; uses the bundled
     * default sentiment lexicon and the default tuning constants.
     */
    public OnDeviceSceneAnalyzer(Map<String, List<String>> settingDict) {
        this(settingDict, defaultLexicon(), DEFAULT_WINDOW_TOKENS, DEFAULT_OVERLAP,
                DEFAULT_EMA_ALPHA, DEFAULT_VA_THRESHOLD);
    }

    /** Full constructor — everything injectable so tests stay pure & cheap. */
    public OnDeviceSceneAnalyzer(Map<String, List<String>> settingDict,
                                 Map<String, Double> lexicon,
                                 int windowTokens,
                                 double overlap,
                                 double emaAlpha,
                                 double vaThreshold) {
        this.settingDict = settingDict;
        this.lexicon = lexicon;
        this.windowTokens = Math.max(1, windowTokens);
        this.overlap = Math.min(0.95, Math.max(0.0, overlap));
        this.emaAlpha = Math.min(1.0, Math.max(0.0, emaAlpha));
        this.vaThreshold = vaThreshold;
    }

    /**
     * Pure convenience entry for tests / callers that only have the source text and
     * a setting dictionary: analyzes with the default lexicon and default tuning.
     */
    public static List<SceneDraft> analyzeText(String source, Map<String, List<String>> dict) {
        return new OnDeviceSceneAnalyzer(dict).analyze(source);
    }

    /**
     * Analyze {@code source} into ordered, non-overlapping {@link SceneDraft}s
     * covering {@code [0, byteLen)}. Each draft carries smoothed V-A and, as a
     * hint, its dominant setting {@code effectKey} in {@code description} (or
     * {@code null} if no setting word appears).
     */
    public List<SceneDraft> analyze(String source) {
        List<SceneDraft> drafts = new ArrayList<>();
        if (source == null) {
            return drafts;
        }
        long byteLen = source.getBytes(StandardCharsets.UTF_8).length;
        if (byteLen == 0) {
            return drafts;
        }

        List<Token> tokens = tokenize(source);
        Boundaries boundaries = computeBoundaries(source, byteLen);

        if (tokens.isEmpty()) {
            // No words at all (whitespace/punctuation only) — one neutral scene.
            drafts.add(new SceneDraft(0L, byteLen, 0.0, 0.0, null));
            return drafts;
        }

        // ---- Windows ----
        int step = Math.max(1, (int) Math.round(windowTokens * (1.0 - overlap)));
        List<int[]> windows = new ArrayList<>();
        for (int start = 0; start < tokens.size(); start += step) {
            int end = Math.min(start + windowTokens, tokens.size());
            windows.add(new int[]{start, end});
            if (end == tokens.size()) {
                break;
            }
        }

        int w = windows.size();
        double[] rawV = new double[w];
        double[] rawA = new double[w];
        String[] dominant = new String[w];
        long[] winByteStart = new long[w];
        for (int k = 0; k < w; k++) {
            int s = windows.get(k)[0];
            int e = windows.get(k)[1];
            List<Token> sub = tokens.subList(s, e);
            String text = source.substring(tokens.get(s).charStart, tokens.get(e - 1).charEnd);
            double[] va = computeVa(sub, text);
            rawV[k] = va[0];
            rawA[k] = va[1];
            dominant[k] = dominantEffect(sub);
            winByteStart[k] = tokens.get(s).byteStart;
        }

        // ---- EMA smoothing of the V-A series ----
        double[] smV = new double[w];
        double[] smA = new double[w];
        smV[0] = rawV[0];
        smA[0] = rawA[0];
        for (int k = 1; k < w; k++) {
            smV[k] = emaAlpha * rawV[k] + (1.0 - emaAlpha) * smV[k - 1];
            smA[k] = emaAlpha * rawA[k] + (1.0 - emaAlpha) * smA[k - 1];
        }

        // ---- Segmentation: cut on V-A drift from the segment anchor OR setting change ----
        TreeSet<Long> cuts = new TreeSet<>();
        double anchorV = smV[0];
        double anchorA = smA[0];
        String anchorSetting = dominant[0];
        for (int k = 1; k < w; k++) {
            double drift = Math.hypot(smV[k] - anchorV, smA[k] - anchorA);
            boolean settingChanged = !nullSafeEquals(dominant[k], anchorSetting);
            if (drift > vaThreshold || settingChanged) {
                Long snapped = snapToBoundary(boundaries, winByteStart[k]);
                if (snapped != null && snapped > 0 && snapped < byteLen) {
                    cuts.add(snapped);
                }
                anchorV = smV[k];
                anchorA = smA[k];
                anchorSetting = dominant[k];
            }
        }

        // ---- Build contiguous segments from {0, cuts..., byteLen} ----
        List<Long> bounds = new ArrayList<>();
        bounds.add(0L);
        bounds.addAll(cuts);
        bounds.add(byteLen);
        for (int i = 0; i < bounds.size() - 1; i++) {
            long segStart = bounds.get(i);
            long segEnd = bounds.get(i + 1);
            if (segEnd <= segStart) {
                continue;
            }
            double sumV = 0.0;
            double sumA = 0.0;
            int count = 0;
            for (int k = 0; k < w; k++) {
                if (winByteStart[k] >= segStart && winByteStart[k] < segEnd) {
                    sumV += smV[k];
                    sumA += smA[k];
                    count++;
                }
            }
            double valence;
            double arousal;
            if (count > 0) {
                valence = sumV / count;
                arousal = sumA / count;
            } else {
                double[] va = computeRangeVa(tokens, source, segStart, segEnd);
                valence = va[0];
                arousal = va[1];
            }
            String setting = dominantEffectInRange(tokens, segStart, segEnd);
            drafts.add(new SceneDraft(segStart, segEnd, valence, arousal, setting));
        }
        return drafts;
    }

    // ------------------------------------------------------------------
    // Sentiment / setting per token-range
    // ------------------------------------------------------------------

    /** {@code {valence in [-1,1], arousal in [0,1]}} for a token sub-list + its text. */
    private double[] computeVa(List<Token> sub, String text) {
        double scoreSum = 0.0;
        int matched = 0;
        int charged = 0;
        int caps = 0;
        for (Token t : sub) {
            Double score = lexicon.get(t.lower);
            if (score != null) {
                scoreSum += score;
                matched++;
                if (Math.abs(score) >= CHARGED_THRESHOLD) {
                    charged++;
                }
            }
            if (t.allCaps) {
                caps++;
            }
        }
        int wordCount = sub.size();
        double valence = matched > 0 ? clamp(scoreSum / matched, -1.0, 1.0) : 0.0;

        int sentences = Math.max(1, countSentences(text));
        int exclamations = countChar(text, '!');
        double chargedDensity = wordCount > 0 ? (double) charged / wordCount : 0.0;
        double exclamationRatio = Math.min(1.0, (double) exclamations / sentences);
        double capsRatio = wordCount > 0 ? (double) caps / wordCount : 0.0;
        double avgWords = (double) wordCount / sentences;
        double shortCadence = clamp((REF_SENTENCE_WORDS - avgWords) / REF_SENTENCE_WORDS, 0.0, 1.0);

        double arousal = clamp(
                W_CHARGED * chargedDensity
                        + W_EXCLAMATION * exclamationRatio
                        + W_ALL_CAPS * capsRatio
                        + W_CADENCE * shortCadence,
                0.0, 1.0);
        return new double[]{valence, arousal};
    }

    private double[] computeRangeVa(List<Token> tokens, String source, long segStart, long segEnd) {
        int firstChar = -1;
        int lastChar = -1;
        List<Token> sub = new ArrayList<>();
        for (Token t : tokens) {
            if (t.byteStart >= segStart && t.byteStart < segEnd) {
                if (firstChar < 0) {
                    firstChar = t.charStart;
                }
                lastChar = t.charEnd;
                sub.add(t);
            }
        }
        if (sub.isEmpty()) {
            return new double[]{0.0, 0.0};
        }
        return computeVa(sub, source.substring(firstChar, lastChar));
    }

    /** Dominant {@code effectKey} for a token sub-list, or {@code null} if none hit. */
    private String dominantEffect(List<Token> sub) {
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, List<String>> entry : settingDict.entrySet()) {
            int count = 0;
            for (Token t : sub) {
                if (matchesAnyStem(t.lower, entry.getValue())) {
                    count++;
                }
            }
            if (count > bestCount) { // strict >: ties keep earlier dictionary entry
                bestCount = count;
                best = entry.getKey();
            }
        }
        return best;
    }

    private String dominantEffectInRange(List<Token> tokens, long segStart, long segEnd) {
        List<Token> sub = new ArrayList<>();
        for (Token t : tokens) {
            if (t.byteStart >= segStart && t.byteStart < segEnd) {
                sub.add(t);
            }
        }
        return dominantEffect(sub);
    }

    private static boolean matchesAnyStem(String lowerToken, List<String> stems) {
        for (String stem : stems) {
            if (stem != null && !stem.isEmpty()
                    && lowerToken.startsWith(stem.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Tokenization & boundary detection (byte-offset aware)
    // ------------------------------------------------------------------

    /** A word token with both char (for substring) and UTF-8 byte spans. */
    private static final class Token {
        final int charStart;
        final int charEnd;
        final long byteStart;
        final long byteEnd;
        final String lower;
        final boolean allCaps;

        Token(int charStart, int charEnd, long byteStart, long byteEnd, String original) {
            this.charStart = charStart;
            this.charEnd = charEnd;
            this.byteStart = byteStart;
            this.byteEnd = byteEnd;
            this.lower = original.toLowerCase(Locale.ROOT);
            this.allCaps = original.length() >= 2
                    && original.equals(original.toUpperCase(Locale.ROOT))
                    && !original.equals(original.toLowerCase(Locale.ROOT));
        }
    }

    private static List<Token> tokenize(String s) {
        List<Token> tokens = new ArrayList<>();
        int n = s.length();
        int i = 0;
        long byteCursor = 0;
        int tokenCharStart = -1;
        long tokenByteStart = -1;
        while (i < n) {
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            int byteLen = utf8Len(cp);
            boolean word = Character.isLetterOrDigit(cp);
            if (word) {
                if (tokenCharStart < 0) {
                    tokenCharStart = i;
                    tokenByteStart = byteCursor;
                }
            } else if (tokenCharStart >= 0) {
                tokens.add(new Token(tokenCharStart, i, tokenByteStart, byteCursor,
                        s.substring(tokenCharStart, i)));
                tokenCharStart = -1;
            }
            i += charCount;
            byteCursor += byteLen;
        }
        if (tokenCharStart >= 0) {
            tokens.add(new Token(tokenCharStart, n, tokenByteStart, byteCursor,
                    s.substring(tokenCharStart, n)));
        }
        return tokens;
    }

    /** Candidate safe-boundary byte offsets: position immediately after each {@code \n}. */
    private static final class Boundaries {
        final TreeSet<Long> line = new TreeSet<>();
        final TreeSet<Long> paragraph = new TreeSet<>();
    }

    private static Boundaries computeBoundaries(String s, long byteLen) {
        Boundaries b = new Boundaries();
        int n = s.length();
        int i = 0;
        long byteCursor = 0;
        boolean prevNewline = false;
        while (i < n) {
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            int len = utf8Len(cp);
            long after = byteCursor + len; // offset immediately after this code point
            if (cp == '\n') {
                if (after > 0 && after < byteLen) {
                    b.line.add(after);
                    if (prevNewline) {
                        // After the 2nd+ consecutive '\n' = a paragraph break boundary.
                        b.paragraph.add(after);
                    }
                }
                prevNewline = true;
            } else {
                prevNewline = false;
            }
            i += charCount;
            byteCursor += len;
        }
        return b;
    }

    /**
     * Snap a desired cut byte-offset to the nearest safe boundary, preferring
     * paragraph breaks; falls back to single-line breaks only when the document
     * has no paragraph breaks at all. Returns {@code null} when there are no
     * newline boundaries (the cut is then dropped — the text stays one scene).
     */
    private static Long snapToBoundary(Boundaries b, long desired) {
        TreeSet<Long> set = !b.paragraph.isEmpty() ? b.paragraph : b.line;
        if (set.isEmpty()) {
            return null;
        }
        Long floor = set.floor(desired);
        Long ceil = set.ceiling(desired);
        if (floor == null) {
            return ceil;
        }
        if (ceil == null) {
            return floor;
        }
        // Tie → earlier boundary (floor) for determinism.
        return (desired - floor <= ceil - desired) ? floor : ceil;
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private static int utf8Len(int cp) {
        if (cp < 0x80) {
            return 1;
        } else if (cp < 0x800) {
            return 2;
        } else if (cp < 0x10000) {
            return 3;
        }
        return 4;
    }

    private static int countSentences(String text) {
        int count = 0;
        boolean inRun = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean terminator = c == '.' || c == '!' || c == '?';
            if (terminator && !inRun) {
                count++;
                inRun = true;
            } else if (!terminator) {
                inRun = false;
            }
        }
        return count;
    }

    private static int countChar(String text, char target) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == target) {
                count++;
            }
        }
        return count;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static boolean nullSafeEquals(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    // ------------------------------------------------------------------
    // Bundled defaults (production fallbacks; pure data, no Android)
    // ------------------------------------------------------------------

    /**
     * The default English setting dictionary ({@code effectKey → stems}). Used by
     * the convenience constructor; production may instead load an asset JSON.
     */
    public static Map<String, List<String>> defaultSettingDictionary() {
        Map<String, List<String>> d = new LinkedHashMap<>();
        d.put("fireplace", listOf("fire", "hearth", "campfire", "flame", "ember"));
        d.put("rain", listOf("rain", "storm", "thunder", "downpour", "drizzle"));
        d.put("tavern", listOf("tavern", "inn", "ale", "alehouse", "mead", "tankard"));
        d.put("forest", listOf("forest", "woods", "trees", "birds", "grove", "leaves"));
        d.put("combat", listOf("sword", "battle", "clash", "blade", "blood", "spear", "shield"));
        d.put("ocean", listOf("sea", "waves", "ship", "harbor", "tide", "shore"));
        d.put("wind", listOf("wind", "gale", "blizzard", "breeze"));
        d.put("city", listOf("street", "market", "crowd", "bell", "carriage"));
        return d;
    }

    /**
     * A compact, AFINN-style sentiment lexicon (word → score in {@code [-1,1]}).
     * Deliberately NOT NRC (licensing). Matched by exact lowercased token; common
     * inflections that the tests/prose rely on are listed explicitly.
     */
    public static Map<String, Double> defaultLexicon() {
        Map<String, Double> m = new LinkedHashMap<>();
        // --- positive ---
        put(m, 0.8, "love", "loved", "joy", "joyful", "bliss", "wonderful", "beautiful");
        put(m, 0.7, "happy", "happiness", "delight", "delighted", "triumph", "victory", "victorious");
        put(m, 0.6, "laughed", "laugh", "hope", "hopeful", "peace", "peaceful", "glad", "cheer", "cheerful", "grateful", "brave");
        put(m, 0.5, "smile", "smiled", "kind", "kindness", "comfort", "tender", "sweet", "serene", "friend", "won");
        put(m, 0.4, "warm", "warmth", "bright", "gentle", "calm", "safe", "content", "free", "danced", "dance");
        put(m, 0.3, "soft", "quiet", "light", "still");
        // --- negative ---
        put(m, -0.8, "hate", "terror", "terrified", "horror", "kill", "killed", "evil", "doom");
        put(m, -0.7, "death", "die", "died", "despair", "grief", "panic", "cruel", "threatened");
        put(m, -0.6, "fear", "afraid", "dread", "blood", "bloody", "scream", "screamed", "pain", "war", "danger", "rage", "sorrow", "monster", "curse");
        put(m, -0.5, "dead", "hurt", "wound", "wounded", "battle", "fight", "fought", "enemy", "anger", "angry", "broken", "threat");
        put(m, -0.4, "clash", "darkness", "cry", "cried", "tears", "lost", "alone", "storm");
        put(m, -0.3, "sword", "blade", "dark", "cold");
        return m;
    }

    private static void put(Map<String, Double> m, double score, String... words) {
        for (String w : words) {
            m.put(w, score);
        }
    }

    private static List<String> listOf(String... items) {
        List<String> list = new ArrayList<>(items.length);
        for (String s : items) {
            list.add(s);
        }
        return list;
    }
}
