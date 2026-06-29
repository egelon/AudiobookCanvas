package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure-JVM unit tests for {@link MoodVocabulary}.
 *
 * <p>No Android / Robolectric — runs in {@code test/} without a device. The
 * contract under test: a small controlled vocabulary of atmosphere families
 * anchored in valence-arousal space, Euclidean quantization of an arbitrary
 * V-A point to the nearest (and 2nd-nearest) family, and bucketing of arousal
 * into a discrete intensity level (1..N, default N=4).
 */
public class MoodVocabularyTest {

    @Test
    public void exactAnchorReturnsThatFamily() {
        // Every family's exact anchor must quantize back to itself.
        for (String family : MoodVocabulary.families()) {
            double[] anchor = MoodVocabulary.anchorOf(family);
            assertEquals("anchor of " + family + " must map to itself",
                    family, MoodVocabulary.nearestFamily(anchor[0], anchor[1]));
        }
    }

    @Test
    public void highArousalNegativeValenceQuadrantPicksThreatFamily() {
        // Clearly intense + unpleasant: should be one of the negative-high set,
        // and definitely not a calm/pleasant family.
        String[] threatSet = {"action", "fear", "tension", "dread"};
        Set<String> threat = new HashSet<>(Arrays.asList(threatSet));

        String result = MoodVocabulary.nearestFamily(-0.5, 0.9);
        assertTrue("expected a negative-high-arousal family but got " + result,
                threat.contains(result));
        assertNotEquals("calm", result);
        assertNotEquals("tender", result);
    }

    @Test
    public void atmospherePairReturnsTwoDistinctFamiliesPrimaryIsNearest() {
        double v = -0.5, a = 0.9;
        String[] pair = MoodVocabulary.atmospherePair(v, a);
        assertEquals("pair must have exactly two entries", 2, pair.length);
        assertNotEquals("primary and secondary must be distinct", pair[0], pair[1]);
        assertEquals("primary must equal nearestFamily",
                MoodVocabulary.nearestFamily(v, a), pair[0]);
    }

    @Test
    public void intensityLevelBucketsArousal() {
        assertEquals(1, MoodVocabulary.intensityLevel(0.1));
        assertEquals(2, MoodVocabulary.intensityLevel(0.4));
        assertEquals(3, MoodVocabulary.intensityLevel(0.6));
        assertEquals(4, MoodVocabulary.intensityLevel(0.95));
    }

    @Test
    public void intensityLevelBoundariesLandInDocumentedBucket() {
        // Buckets: [0,0.25)->1, [0.25,0.5)->2, [0.5,0.75)->3, [0.75,1]->4
        assertEquals(1, MoodVocabulary.intensityLevel(0.0));
        assertEquals(2, MoodVocabulary.intensityLevel(0.25));
        assertEquals(3, MoodVocabulary.intensityLevel(0.5));
        assertEquals(4, MoodVocabulary.intensityLevel(0.75));
        assertEquals(4, MoodVocabulary.intensityLevel(1.0));
    }

    @Test
    public void levelCountDefaultsToFour() {
        assertEquals(4, MoodVocabulary.levelCount());
    }

    @Test
    public void anchorOfRoundTripsForEveryFamily() {
        for (String family : MoodVocabulary.families()) {
            double[] anchor = MoodVocabulary.anchorOf(family);
            assertEquals("anchor must be a (valence, arousal) pair", 2, anchor.length);
        }
    }

    @Test
    public void anchorOfUnknownFamilyReturnsNull() {
        assertEquals(null, MoodVocabulary.anchorOf("not-a-real-family"));
    }
}
