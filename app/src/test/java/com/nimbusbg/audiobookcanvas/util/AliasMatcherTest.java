package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit tests for {@link AliasMatcher} (Phase 2, U4 Stage A acceptance criteria).
 * No Robolectric / Android — runs in {@code test/} without a device.
 */
public class AliasMatcherTest {

    @Test
    public void normalize_stripsHonorificPunctuationAndCase() {
        assertEquals("smith", AliasMatcher.normalize("Mr. Smith"));
    }

    @Test
    public void normalize_isNullSafe() {
        assertEquals("", AliasMatcher.normalize(null));
        assertEquals("", AliasMatcher.normalize("  "));
    }

    @Test
    public void findCandidateClusters_groupsHonorificAndTypoVariants() {
        List<List<String>> clusters =
                AliasMatcher.findCandidateClusters(Arrays.asList("Smith", "Mr. Smith", "Smtih"));

        List<String> cluster = singleClusterContaining(clusters, "Smith");
        assertNotNull("expected a cluster containing Smith", cluster);
        assertEquals(3, cluster.size());
        assertTrue(cluster.contains("Smith"));
        assertTrue(cluster.contains("Mr. Smith"));
        assertTrue(cluster.contains("Smtih"));
    }

    @Test
    public void findCandidateClusters_groupsCyrillicInflections() {
        List<List<String>> clusters =
                AliasMatcher.findCandidateClusters(Arrays.asList("Иван", "Ивана", "Иване"));

        List<String> cluster = singleClusterContaining(clusters, "Иван");
        assertNotNull("expected a cluster containing Иван", cluster);
        assertEquals(3, cluster.size());
        assertTrue(cluster.contains("Иван"));
        assertTrue(cluster.contains("Ивана"));
        assertTrue(cluster.contains("Иване"));
    }

    @Test
    public void findCandidateClusters_doesNotMergeOnSurnameAlone() {
        List<List<String>> clusters =
                AliasMatcher.findCandidateClusters(Arrays.asList("John Smith", "Mary Smith"));

        for (List<String> cluster : clusters) {
            assertFalse(
                    "John Smith and Mary Smith must not share a cluster",
                    cluster.contains("John Smith") && cluster.contains("Mary Smith"));
        }
    }

    @Test
    public void findCandidateClusters_clustersBobButLeavesAliceOut() {
        List<List<String>> clusters =
                AliasMatcher.findCandidateClusters(Arrays.asList("Bob", "Mr. Bob", "Alice"));

        List<String> bobCluster = singleClusterContaining(clusters, "Bob");
        assertNotNull("expected a cluster containing Bob", bobCluster);
        assertTrue(bobCluster.contains("Bob"));
        assertTrue(bobCluster.contains("Mr. Bob"));
        assertFalse("Alice must not be clustered with Bob", bobCluster.contains("Alice"));

        // Alice is a singleton and therefore not a candidate cluster.
        for (List<String> cluster : clusters) {
            assertFalse(cluster.contains("Alice"));
        }
    }

    @Test
    public void findCandidatePairs_nominatesGivenNameVsFullName() {
        List<AliasMatcher.CandidatePair> pairs =
                AliasMatcher.findCandidatePairs(Arrays.asList("Bob", "Bob Marley"));

        assertEquals(1, pairs.size());
        assertTrue("expected a similarity > 0", pairs.get(0).getSimilarity() > 0d);
    }

    @Test
    public void findCandidatePairs_appliesSurnameGuard() {
        List<AliasMatcher.CandidatePair> pairs =
                AliasMatcher.findCandidatePairs(Arrays.asList("John Smith", "Mary Smith"));

        assertTrue("John Smith / Mary Smith must not be nominated as a pair", pairs.isEmpty());
    }

    @Test
    public void findCandidatePairs_nominatesTypoWithHighSimilarity() {
        List<AliasMatcher.CandidatePair> pairs =
                AliasMatcher.findCandidatePairs(Arrays.asList("Smith", "Smtih"));

        assertEquals(1, pairs.size());
        assertTrue("expected a high similarity for a single-typo pair",
                pairs.get(0).getSimilarity() >= 0.85d);
    }

    @Test
    public void findCandidatePairs_isSortedBySimilarityDescending() {
        List<AliasMatcher.CandidatePair> pairs = AliasMatcher.findCandidatePairs(
                Arrays.asList("Smith", "Smtih", "Smithson", "Carpenter"));

        assertTrue("expected at least two nominated pairs to compare ordering", pairs.size() >= 2);
        for (int i = 1; i < pairs.size(); i++) {
            assertTrue("pairs must be sorted by similarity descending",
                    pairs.get(i - 1).getSimilarity() >= pairs.get(i).getSimilarity());
        }
    }

    /** Returns the (single) cluster that contains {@code member}, or null if none. */
    private static List<String> singleClusterContaining(List<List<String>> clusters, String member) {
        List<String> found = null;
        for (List<String> cluster : clusters) {
            if (cluster.contains(member)) {
                assertTrue("member appeared in more than one cluster: " + member, found == null);
                found = cluster;
            }
        }
        return found;
    }
}
