package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import org.junit.Test;

/** Pure-logic tests for {@link SoundGenKeys}: tiers, dedup key, provenance and seed. */
public class SoundGenKeysTest {

    private static AmbienceAsset assetWithProvenance(String provenance) {
        return new AmbienceAsset(7, "gen:bed:desert:3", "BED", 3, "/x/desert.wav", 0, 0,
                "GENERATED", "SA3-Generated", provenance);
    }

    @Test
    public void generatorIdIsPinned() {
        // Changing this literal invalidates every generated asset (isCurrent) — do it on purpose.
        assertEquals("sa3-sm-sfx-w8a8@30cb264/steps8/p4", SoundGenKeys.GENERATOR_ID);
        assertTrue(SoundGenKeys.GENERATOR_ID.endsWith("/p4"));
    }

    /**
     * p3 = a bed loops its steady part only when that is 20 s or longer, else the whole clip, and is
     * never failed or generated again for lack of one: every p2 and p1 sound is regenerated once.
     */
    @Test
    public void soundsOfGeneratorsP1AndP2AreStale() {
        assertFalse(SoundGenKeys.isCurrent(
                assetWithProvenance("sa3-sm-sfx-w8a8@30cb264/steps8/p2|genre=science fiction")));
        assertFalse(SoundGenKeys.isCurrent(assetWithProvenance("sa3-sm-sfx-w8a8@30cb264/steps8/p2|genre=")));
        assertFalse(SoundGenKeys.isCurrent(
                assetWithProvenance("sa3-sm-sfx-w8a8@30cb264/steps8/p1|genre=science fiction")));
        assertFalse(SoundGenKeys.isCurrent(assetWithProvenance("sa3-sm-sfx-w8a8@30cb264/steps8/p1|genre=")));
    }

    @Test
    public void tierBandsAndClamping() {
        assertEquals(1, SoundGenKeys.tier(1));
        assertEquals(1, SoundGenKeys.tier(3));
        assertEquals(2, SoundGenKeys.tier(4));
        assertEquals(2, SoundGenKeys.tier(6));
        assertEquals(3, SoundGenKeys.tier(7));
        assertEquals(3, SoundGenKeys.tier(10));
        assertEquals(1, SoundGenKeys.tier(0));
        assertEquals(1, SoundGenKeys.tier(-5));
        assertEquals(3, SoundGenKeys.tier(42));
    }

    @Test
    public void effectKeyFormat() {
        assertEquals("gen:bed:desert:3", SoundGenKeys.effectKey("bed", "desert", 3));
        assertEquals("gen:oneshot:footsteps:2",
                SoundGenKeys.effectKey(SoundGenKeys.ROLE_ONESHOT, "footsteps", 2));
    }

    @Test
    public void roleConstantsAreTheLowerCasedCueRoles() {
        assertEquals("bed", SoundGenKeys.ROLE_BED);
        assertEquals("oneshot", SoundGenKeys.ROLE_ONESHOT);
    }

    @Test
    public void provenanceCarriesGeneratorIdAndGenre() {
        assertEquals(SoundGenKeys.GENERATOR_ID + "|genre=fantasy", SoundGenKeys.provenance("fantasy"));
        assertEquals(SoundGenKeys.GENERATOR_ID + "|genre=", SoundGenKeys.provenance(null));
    }

    @Test
    public void isCurrentAcceptsOwnProvenance() {
        assertTrue(SoundGenKeys.isCurrent(assetWithProvenance(SoundGenKeys.provenance("fantasy"))));
        assertTrue(SoundGenKeys.isCurrent(assetWithProvenance(SoundGenKeys.provenance(null))));
    }

    @Test
    public void isCurrentRejectsAnotherGeneratorId() {
        assertFalse(SoundGenKeys.isCurrent(assetWithProvenance("old|genre=")));
        assertFalse(SoundGenKeys.isCurrent(
                assetWithProvenance("sa3-sm-sfx-w8a8@30cb264/steps8/p0|genre=fantasy")));
    }

    @Test
    public void isCurrentRejectsAnIdThatOnlySharesThePrefix() {
        // "…/p3" is a prefix of "…/p30": the "|" terminator must be part of the match.
        assertFalse(SoundGenKeys.isCurrent(
                assetWithProvenance(SoundGenKeys.GENERATOR_ID + "0|genre=fantasy")));
        assertFalse(SoundGenKeys.isCurrent(assetWithProvenance(SoundGenKeys.GENERATOR_ID)));
    }

    @Test
    public void isCurrentRejectsMissingProvenance() {
        assertFalse(SoundGenKeys.isCurrent(assetWithProvenance(null)));
        assertFalse(SoundGenKeys.isCurrent(assetWithProvenance("")));
        assertFalse(SoundGenKeys.isCurrent(null));
    }

    @Test
    public void seedIsStableForEqualInputs() {
        assertEquals(SoundGenKeys.seed(7, "gen:bed:desert:3"), SoundGenKeys.seed(7, "gen:bed:desert:3"));
    }

    @Test
    public void seedDiffersAcrossProjectsAndKeys() {
        long a = SoundGenKeys.seed(7, "gen:bed:desert:3");
        assertNotEquals(a, SoundGenKeys.seed(8, "gen:bed:desert:3"));
        assertNotEquals(a, SoundGenKeys.seed(7, "gen:oneshot:footsteps:2"));
    }

    @Test
    public void seedIsNonNegative() {
        for (int project = 0; project < 200; project++) {
            for (String key : SemanticVocabulary.KEYS) {
                for (int tier = 1; tier <= 3; tier++) {
                    long s = SoundGenKeys.seed(project, SoundGenKeys.effectKey("bed", key, tier));
                    assertTrue("negative seed for " + project + "/" + key + "/" + tier, s >= 0);
                }
            }
        }
    }

    @Test
    public void seedMatchesReferenceFnv1a64() {
        // Reference values from an independent FNV-1a 64 (UTF-8 bytes of projectId|effectKey,
        // masked to 63 bits). A change here re-rolls every generated sound.
        assertEquals(6901061021358453183L, SoundGenKeys.seed(7, "gen:bed:desert:3"));
        assertEquals(276444164307438340L, SoundGenKeys.seed(8, "gen:bed:desert:3"));
        assertEquals(8978755099093104847L, SoundGenKeys.seed(7, "gen:oneshot:footsteps:2"));
    }
}
