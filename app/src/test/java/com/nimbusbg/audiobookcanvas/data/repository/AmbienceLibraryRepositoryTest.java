package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.BuildConfig;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM tests for {@link AmbienceLibraryRepository}'s static seeding policy:
 * {@code entriesToSeed} and {@code isSeedCurrent}.
 *
 * <p>These pin the licensing behavior around the DEBUG-only test bypass
 * ({@code SEED_NON_CC0_FOR_TESTING}): strict (release) seeding stays CC0/PD-only and
 * self-purges non-CC0 rows a debug build left behind; the test bypass seeds rejected
 * entries too but NEVER relabels their license.
 */
public class AmbienceLibraryRepositoryTest {

    // One CC0 entry + two ElevenLabs-generated (parser-rejected) entries.
    private static final String MIXED_BUNDLE_JSON =
            "{\n"
            + "  \"bundle_id\": \"core\",\n"
            + "  \"display_name\": \"Core Atmospheres\",\n"
            + "  \"genre\": \"neutral\",\n"
            + "  \"version\": 1,\n"
            + "  \"tier\": \"FREE_BUILTIN\",\n"
            + "  \"sku\": null,\n"
            + "  \"assets\": [\n"
            + "    { \"semantic_key\": \"rain\", \"category\": \"BED\", \"intensity_level\": 1,\n"
            + "      \"file\": \"bed/rain_cc0.mp3\", \"valence\": -0.05, \"arousal\": 0.25,\n"
            + "      \"license\": \"CC0-1.0\", \"provenance\": \"opengameart\" },\n"
            + "    { \"semantic_key\": \"wind\", \"category\": \"BED\", \"intensity_level\": 1,\n"
            + "      \"file\": \"bed/wind.mp3\", \"valence\": 0.0, \"arousal\": 0.15,\n"
            + "      \"license\": \"ElevenLabs-Generated\", \"provenance\": \"prompt: wind\" },\n"
            + "    { \"semantic_key\": \"thunder\", \"category\": \"ONESHOT\", \"intensity_level\": 2,\n"
            + "      \"file\": \"oneshot/thunder.mp3\", \"valence\": -0.4, \"arousal\": 0.7,\n"
            + "      \"license\": \"ElevenLabs-Generated\", \"provenance\": \"prompt: thunder\" }\n"
            + "  ]\n"
            + "}";

    private static AmbienceManifestParser.BundleManifest mixedManifest() {
        return AmbienceManifestParser.parseBundle(MIXED_BUNDLE_JSON);
    }

    private static SoundBundle bundleAtVersion(int version) {
        SoundBundle b = new SoundBundle("core");
        b.setVersion(version);
        return b;
    }

    private static AmbienceAsset rowWithLicense(String license) {
        AmbienceAsset a = new AmbienceAsset(null, "rain", "BED", 1,
                "ambience/core/bed/x.mp3", 0.0, 0.2, "BUNDLED", license, "prov");
        a.setBundleId("core");
        a.setSemanticKey("rain");
        return a;
    }

    // ------------------------------------------------------------------
    // entriesToSeed
    // ------------------------------------------------------------------

    @Test
    public void entriesToSeed_strict_seedsOnlyCc0Shippable() {
        List<AmbienceManifestEntry> entries =
                AmbienceLibraryRepository.entriesToSeed(mixedManifest(), false);
        assertEquals(1, entries.size());
        assertEquals("rain", entries.get(0).getSemanticKey());
        assertEquals("CC0-1.0", entries.get(0).getLicense());
    }

    @Test
    public void entriesToSeed_testBypass_includesRejectedWithTrueLicenseNeverRelabeled() {
        List<AmbienceManifestEntry> entries =
                AmbienceLibraryRepository.entriesToSeed(mixedManifest(), true);
        assertEquals(3, entries.size());
        int nonCc0 = 0;
        for (AmbienceManifestEntry e : entries) {
            if (!AmbienceManifestParser.isCc0OrPublicDomain(e.getLicense())) {
                // The bypass must keep the TRUE license string on the seeded row.
                assertEquals("ElevenLabs-Generated", e.getLicense());
                nonCc0++;
            }
        }
        assertEquals(2, nonCc0);
    }

    // ------------------------------------------------------------------
    // isSeedCurrent
    // ------------------------------------------------------------------

    @Test
    public void isSeedCurrent_missingBundleRowOrVersionBumpOrNoRows_forcesReseed() {
        List<AmbienceAsset> rows = Collections.singletonList(rowWithLicense("CC0-1.0"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(null, 1, rows, true, false));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 2, rows, true, false));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, new ArrayList<AmbienceAsset>(), true, false));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, null, true, false));
    }

    @Test
    public void isSeedCurrent_strict_allCc0RowsPresent_skipsReseed() {
        List<AmbienceAsset> rows = Collections.singletonList(rowWithLicense("CC0-1.0"));
        assertTrue(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, true, false));
    }

    @Test
    public void isSeedCurrent_strict_nonCc0RowPresent_forcesPurgingReseed() {
        // A debug build seeded ElevenLabs rows into the shared DB; a strict (release)
        // pass must treat them as stale so the re-seed purges them.
        List<AmbienceAsset> rows = new ArrayList<>();
        rows.add(rowWithLicense("CC0-1.0"));
        rows.add(rowWithLicense("ElevenLabs-Generated"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, true, false));
    }

    @Test
    public void isSeedCurrent_testBypass_nonCc0RowsAlreadyPresent_skipsReseed() {
        List<AmbienceAsset> rows = Collections.singletonList(
                rowWithLicense("ElevenLabs-Generated"));
        assertTrue(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, true, true));
    }

    @Test
    public void isSeedCurrent_testBypass_rejectedEntriesNotYetSeeded_forcesReseed() {
        // Rows from an earlier strict seed lack the rejected entries — reseed adds them.
        List<AmbienceAsset> rows = Collections.singletonList(rowWithLicense("CC0-1.0"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, true, true));
    }

    @Test
    public void isSeedCurrent_testBypass_manifestFullyCc0_behavesLikeStrict() {
        List<AmbienceAsset> rows = Collections.singletonList(rowWithLicense("CC0-1.0"));
        assertTrue(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, false, true));
    }

    // ------------------------------------------------------------------
    // The gate itself
    // ------------------------------------------------------------------

    @Test
    public void seedBypassFlag_mirrorsBuildConfigDebug_neverWidened() {
        // The bypass must be exactly the build's debuggability — a hardcoded `true`
        // would ship non-CC0 raw files in release (ElevenLabs §9c violation).
        assertEquals(BuildConfig.DEBUG, AmbienceLibraryRepository.SEED_NON_CC0_FOR_TESTING);
    }
}
