package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM tests for {@link AmbienceLibraryRepository#isSeedCurrent} — the seeding
 * skip/self-heal decision around the tier-aware licensing gate
 * ({@link AmbienceManifestParser#isShippableForTier}): ElevenLabs-generated rows are
 * legitimate inside a {@code FREE_BUILTIN} bundle, but stale (force a purging re-seed)
 * inside an IAP bundle or under an unknown tier.
 */
public class AmbienceLibraryRepositoryTest {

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

    @Test
    public void isSeedCurrent_missingBundleRowOrVersionBumpOrNoRows_forcesReseed() {
        List<AmbienceAsset> rows = Collections.singletonList(rowWithLicense("CC0-1.0"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(null, 1, rows, "FREE_BUILTIN"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 2, rows, "FREE_BUILTIN"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, new ArrayList<AmbienceAsset>(), "FREE_BUILTIN"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, null, "FREE_BUILTIN"));
    }

    @Test
    public void isSeedCurrent_freeBuiltin_elevenLabsRowsPresent_skipsReseed() {
        // ElevenLabs-generated audio is legitimately shippable pre-baked in the free
        // built-in tier — rows seeded under that gate are current, not stale.
        List<AmbienceAsset> rows = new ArrayList<>();
        rows.add(rowWithLicense("CC0-1.0"));
        rows.add(rowWithLicense("ElevenLabs-Generated"));
        assertTrue(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, "FREE_BUILTIN"));
    }

    @Test
    public void isSeedCurrent_iapTier_elevenLabsRowPresent_forcesPurgingReseed() {
        // Sold (IAP) bundles must stay CC0/commissioned — §9c forbids selling ElevenLabs
        // output as files. A leftover ElevenLabs row makes the seed stale so the re-seed
        // purges it.
        List<AmbienceAsset> rows = new ArrayList<>();
        rows.add(rowWithLicense("CC0-1.0"));
        rows.add(rowWithLicense("ElevenLabs-Generated"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, "IAP"));
    }

    @Test
    public void isSeedCurrent_iapTier_allCc0Rows_skipsReseed() {
        List<AmbienceAsset> rows = Collections.singletonList(rowWithLicense("CC0-1.0"));
        assertTrue(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, "IAP"));
    }

    @Test
    public void isSeedCurrent_unknownOrNullTier_treatedConservatively() {
        // A tier the gate doesn't know (or a missing header) must not widen the policy.
        List<AmbienceAsset> rows = Collections.singletonList(
                rowWithLicense("ElevenLabs-Generated"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, null));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, "SOMETHING_ELSE"));
    }

    @Test
    public void isSeedCurrent_neverShippableLicense_staleInEveryTier() {
        // Attribution/usage-restricted licenses may not ship raw even free.
        List<AmbienceAsset> rows = Collections.singletonList(
                rowWithLicense("Pixabay Content License"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, "FREE_BUILTIN"));
        assertFalse(AmbienceLibraryRepository.isSeedCurrent(
                bundleAtVersion(1), 1, rows, "IAP"));
    }
}
