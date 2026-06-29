package com.nimbusbg.audiobookcanvas.util;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Pure, dependency-free representation of mood in valence-arousal (V-A) space.
 *
 * <p><b>Valence</b> = unpleasant({@code -1}) ↔ pleasant({@code +1}).
 * <b>Arousal</b> = calm({@code 0}) ↔ intense({@code 1}).
 *
 * <p>A scene's mood is a {@code (valence, arousal)} point. An <i>atmosphere
 * family</i> is a named region anchored at one such point. Quantization snaps an
 * arbitrary point to the nearest anchor (Euclidean), and arousal is bucketed
 * into a discrete intensity level {@code 1..levelCount()} (default 4).
 *
 * <p>This class has NO Android imports and is fully unit-testable. The anchor
 * table and bucket thresholds are named constants so they are easy to tune;
 * later soundscape tasks (scene analyzers, asset selection) depend on the exact
 * family names and anchor values exposed here.
 */
public final class MoodVocabulary {

    private MoodVocabulary() {}

    // ---- Atmosphere families (name -> {valence, arousal} anchor) ----
    // Insertion order preserved (LinkedHashMap) so families() is stable.
    private static final Map<String, double[]> ANCHORS;
    static {
        Map<String, double[]> m = new LinkedHashMap<>();
        m.put("calm",    new double[]{ 0.6, 0.15});
        m.put("tender",  new double[]{ 0.7, 0.35});
        m.put("wonder",  new double[]{ 0.5, 0.60});
        m.put("triumph", new double[]{ 0.7, 0.85});
        m.put("tension", new double[]{-0.4, 0.60});
        m.put("dread",   new double[]{-0.7, 0.50});
        m.put("fear",    new double[]{-0.6, 0.90});
        m.put("grief",   new double[]{-0.7, 0.20});
        m.put("mundane", new double[]{ 0.0, 0.30});
        m.put("action",  new double[]{-0.1, 0.95});
        ANCHORS = Collections.unmodifiableMap(m);
    }

    /** Number of discrete intensity levels arousal is bucketed into. */
    private static final int LEVEL_COUNT = 4;

    /** Stable set of family names (insertion order). */
    public static Set<String> families() {
        return ANCHORS.keySet();
    }

    /**
     * The {@code {valence, arousal}} anchor of a family, or {@code null} if the
     * name is unknown. Returns a defensive copy so callers cannot mutate the table.
     */
    public static double[] anchorOf(String family) {
        double[] anchor = ANCHORS.get(family);
        return anchor == null ? null : new double[]{anchor[0], anchor[1]};
    }

    /** The family whose anchor is Euclidean-nearest to {@code (valence, arousal)}. */
    public static String nearestFamily(double valence, double arousal) {
        String best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (Map.Entry<String, double[]> e : ANCHORS.entrySet()) {
            double distSq = distanceSquared(valence, arousal, e.getValue());
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = e.getKey();
            }
        }
        return best;
    }

    /**
     * The two nearest families to {@code (valence, arousal)}:
     * {@code [primary, secondary]} where primary == {@link #nearestFamily} and
     * secondary is the 2nd-nearest (distinct) family. Feeds the
     * {@code primary}/{@code secondary} atmosphere columns.
     */
    public static String[] atmospherePair(double valence, double arousal) {
        String best = null, second = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        double secondDistSq = Double.POSITIVE_INFINITY;
        for (Map.Entry<String, double[]> e : ANCHORS.entrySet()) {
            double distSq = distanceSquared(valence, arousal, e.getValue());
            if (distSq < bestDistSq) {
                second = best;
                secondDistSq = bestDistSq;
                best = e.getKey();
                bestDistSq = distSq;
            } else if (distSq < secondDistSq) {
                second = e.getKey();
                secondDistSq = distSq;
            }
        }
        return new String[]{best, second};
    }

    /** Number of discrete intensity levels (default 4). */
    public static int levelCount() {
        return LEVEL_COUNT;
    }

    /**
     * Bucket arousal into a discrete intensity level {@code 1..levelCount()}.
     * With the default {@code levelCount()==4} the buckets are
     * {@code [0,0.25)->1, [0.25,0.5)->2, [0.5,0.75)->3, [0.75,1]->4}.
     * Out-of-range arousal is clamped to {@code [0,1]}.
     */
    public static int intensityLevel(double arousal) {
        double clamped = arousal < 0.0 ? 0.0 : (arousal > 1.0 ? 1.0 : arousal);
        int level = (int) Math.floor(clamped * LEVEL_COUNT) + 1;
        return level > LEVEL_COUNT ? LEVEL_COUNT : level;
    }

    private static double distanceSquared(double v, double a, double[] anchor) {
        double dv = v - anchor[0];
        double da = a - anchor[1];
        return dv * dv + da * da;
    }
}
