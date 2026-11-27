package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.ResolveResult;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SceneLayerSpec;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SoundCue;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-logic tests for the Phase 4 multi-source cue&rarr;asset resolver
 * ({@link SoundscapeSelector#resolveLayers}) and its cue parser
 * ({@link SoundscapeSelector#parseCues}). No Android/Room, JVM-only.
 */
public class ResolveLayersTest {

    // ---- helpers ----------------------------------------------------------

    /** An owned ambience asset carrying an explicit semantic_key + bundle_id. */
    private static AmbienceAsset asset(int id, String semanticKey, String category, int level,
                                       String bundleId, double v, double a) {
        AmbienceAsset asset = new AmbienceAsset(
                null, semanticKey /* effect_key mirrors the key here */, category, level,
                "assets/ambience/" + bundleId + "/" + semanticKey + "_" + level + ".ogg",
                v, a, "BUNDLED", "CC0-1.0", null);
        asset.setId(id);
        asset.setBundleId(bundleId);
        asset.setSemanticKey(semanticKey);
        return asset;
    }

    private static AmbienceAsset bed(int id, String key, int level, String bundleId,
                                     double v, double a) {
        return asset(id, key, "BED", level, bundleId, v, a);
    }

    private static AmbienceAsset oneshot(int id, String key, int level, String bundleId,
                                         double v, double a) {
        return asset(id, key, "ONESHOT", level, bundleId, v, a);
    }

    private static SoundCue bedCue(String key, int intensity, int prominence) {
        return new SoundCue(key, "bed", intensity, prominence, null, null);
    }

    private static SoundCue oneshotCue(String key, int intensity, int prominence, Integer density) {
        return new SoundCue(key, "oneshot", intensity, prominence, density, "mid");
    }

    private static List<SceneLayerSpec> bedsOf(List<SceneLayerSpec> layers) {
        List<SceneLayerSpec> out = new ArrayList<>();
        for (SceneLayerSpec s : layers) {
            if ("BED".equals(s.getRole())) {
                out.add(s);
            }
        }
        return out;
    }

    private static List<Integer> assetIds(List<SceneLayerSpec> layers) {
        List<Integer> ids = new ArrayList<>();
        for (SceneLayerSpec s : layers) {
            ids.add(s.getAssetId());
        }
        return ids;
    }

    private static boolean containsAssetId(List<SceneLayerSpec> layers, int id) {
        for (SceneLayerSpec s : layers) {
            if (s.getAssetId() == id) {
                return true;
            }
        }
        return false;
    }

    // ---- (a) genre bundle preferred over core for the same key ------------

    @Test
    public void genreBundleAssetPreferredOverCore_forSameKey() {
        List<AmbienceAsset> owned = new ArrayList<>();
        // Same semantic key "forest", same intensity, one in "core" and one in the genre bundle.
        owned.add(bed(1, "forest", 2, "core", 0.2, 0.3));
        owned.add(bed(2, "forest", 2, "fantasy", 0.2, 0.3));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("forest", 2, 6));

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        List<SceneLayerSpec> beds = bedsOf(result.getLayers());
        assertEquals(1, beds.size());
        assertEquals("genre-bundle asset wins over core", 2, beds.get(0).getAssetId());
        assertTrue(result.getUnownedKeys().isEmpty());
    }

    // ---- (b) unknown key (not in SemanticVocabulary) is skipped -----------

    @Test
    public void unknownKeyNotInVocabulary_isSkipped() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "forest", 2, "core", 0.2, 0.3));
        // An asset even exists for the bogus key, but the cue must still be dropped.
        owned.add(bed(2, "not_a_real_key", 2, "core", 0.2, 0.3));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("not_a_real_key", 2, 8)); // not in SemanticVocabulary -> skipped
        cues.add(bedCue("forest", 2, 4));         // valid

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        List<SceneLayerSpec> beds = bedsOf(result.getLayers());
        assertEquals(1, beds.size());
        assertEquals(1, beds.get(0).getAssetId()); // only the "forest" bed resolved
        assertFalse("skipped unknown key is never recorded as unowned",
                result.getUnownedKeys().contains("not_a_real_key"));
    }

    // ---- (c) BED cap of 3 enforced, lowest-prominence dropped -------------

    @Test
    public void bedCapOfThreeEnforced_lowestProminenceDropped() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "forest", 1, "core", 0.0, 0.0));
        owned.add(bed(2, "ocean", 1, "core", 0.0, 0.0));
        owned.add(bed(3, "cave", 1, "core", 0.0, 0.0));
        owned.add(bed(4, "rain", 1, "core", 0.0, 0.0));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("forest", 1, 9));
        cues.add(bedCue("ocean", 1, 8));
        cues.add(bedCue("cave", 1, 7));
        cues.add(bedCue("rain", 1, 1)); // lowest prominence -> dropped past the cap of 3

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        List<SceneLayerSpec> beds = bedsOf(result.getLayers());
        assertEquals(3, beds.size());
        assertTrue(containsAssetId(beds, 1));
        assertTrue(containsAssetId(beds, 2));
        assertTrue(containsAssetId(beds, 3));
        assertFalse("lowest-prominence bed (rain, id 4) is dropped", containsAssetId(beds, 4));

        // Bus budget: the three kept beds' volumes sum to at most BED_BUS_BUDGET.
        int sum = 0;
        for (SceneLayerSpec s : beds) {
            sum += s.getVolume();
        }
        assertTrue("concurrent bed volumes stay within the ambience-bus budget",
                sum <= SoundscapeSelector.BED_BUS_BUDGET);
    }

    // ---- (d) unowned key -> recorded in unownedKeys (+ V-A fallback) ------

    @Test
    public void keyWithNoOwnedAsset_recordedAsUnowned_andFallsBackByVa() {
        List<AmbienceAsset> owned = new ArrayList<>();
        // Owned BEDs, but NONE with semantic_key "storm". Nearest-V-A to (0,0) is id 10.
        owned.add(bed(10, "forest", 2, "core", 0.05, 0.05)); // closest to origin
        owned.add(bed(11, "ocean", 2, "core", 0.90, 0.90));  // far from origin

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("storm", 2, 5)); // "storm" is valid vocab but unowned

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        assertTrue("unowned key is surfaced for upsell",
                result.getUnownedKeys().contains("storm"));

        List<SceneLayerSpec> beds = bedsOf(result.getLayers());
        assertEquals(1, beds.size());
        assertEquals("V-A fallback picks the nearest-to-origin owned bed", 10, beds.get(0).getAssetId());
    }

    @Test
    public void unownedKey_withNoOwnedAssetsInCategory_yieldsNoLayerAndStillUpsells() {
        // No BED assets at all -> nothing to fall back to, but the cue is still an upsell.
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(oneshot(20, "thunder", 2, "core", 0.0, 0.0));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("storm", 2, 5));

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        assertTrue(bedsOf(result.getLayers()).isEmpty());
        assertTrue(result.getUnownedKeys().contains("storm"));
    }

    // ---- (e) determinism: same inputs -> same asset ids -------------------

    @Test
    public void determinism_sameInputsYieldSameAssetIds() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "forest", 2, "core", 0.2, 0.3));
        owned.add(bed(2, "forest", 2, "fantasy", 0.2, 0.3));
        owned.add(oneshot(3, "thunder", 2, "fantasy", 0.0, 0.0));
        owned.add(oneshot(4, "thunder", 3, "fantasy", 0.0, 0.0));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("forest", 2, 6));
        cues.add(oneshotCue("thunder", 2, 4, 2));

        ResolveResult a = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);
        ResolveResult b = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        assertEquals(assetIds(a.getLayers()), assetIds(b.getLayers()));
        assertEquals(a.getUnownedKeys(), b.getUnownedKeys());
        // Concretely: genre "forest" (id 2) then intensity-nearest "thunder" (id 3).
        assertEquals(2, bedsOf(a.getLayers()).get(0).getAssetId());
    }

    // ---- ordering: beds emitted before one-shots --------------------------

    @Test
    public void layersOrdered_bedsBeforeOneshots() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "forest", 2, "core", 0.0, 0.0));
        owned.add(oneshot(2, "thunder", 2, "core", 0.0, 0.0));

        List<SoundCue> cues = new ArrayList<>();
        // one-shot first in the cue list, bed second — output must still be bed-then-oneshot.
        cues.add(oneshotCue("thunder", 2, 4, 1));
        cues.add(bedCue("forest", 2, 6));

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);
        List<SceneLayerSpec> layers = result.getLayers();
        assertEquals(2, layers.size());
        assertEquals("BED", layers.get(0).getRole());
        assertEquals("ONESHOT", layers.get(1).getRole());
        // one-shot frequency taken from the cue's density_per_min.
        assertNotNull(layers.get(1).getOneshotFrequencyPerMin());
        assertEquals(Integer.valueOf(1), layers.get(1).getOneshotFrequencyPerMin());
    }

    // ---- cue scale: 1..10 intensity/prominence through the resolver -------

    @Test
    public void cueIntensityOnTenScale_picksThePackLevelVariant() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "rain", 2, "core", 0.0, 0.0));
        owned.add(bed(2, "rain", 4, "core", 0.0, 0.0));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("rain", 5, 6)); // mid-scale cue -> pack level 2, not the loudest variant

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        List<SceneLayerSpec> beds = bedsOf(result.getLayers());
        assertEquals(1, beds.size());
        assertEquals("cue intensity 5 of 10 is pack level 2", 1, beds.get(0).getAssetId());
    }

    @Test
    public void oneshotOnTenScale_getsAudibleVolumeAndPackLevelFrequency() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(oneshot(1, "thunder", 4, "core", 0.0, 0.0));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(oneshotCue("thunder", 10, 5, null)); // no density -> default by intensity

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, "fantasy", owned);

        assertEquals(1, result.getLayers().size());
        SceneLayerSpec shot = result.getLayers().get(0);
        assertEquals("ONESHOT", shot.getRole());
        assertEquals("prominence 5 of 10 is half the one-shot volume", 13, shot.getVolume());
        assertEquals(Integer.valueOf(8), shot.getOneshotFrequencyPerMin());
    }

    // ---- selection core with a pluggable asset lookup ---------------------

    @Test
    public void lookupDrivenResolveMatchesPackResolve() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "forest", 2, "core", 0.2, 0.3));
        owned.add(bed(2, "forest", 2, "fantasy", 0.2, 0.3));
        owned.add(bed(3, "ocean", 1, "core", 0.05, 0.05));
        owned.add(bed(4, "cave", 3, "fantasy", 0.4, 0.1));
        owned.add(bed(5, "rain", 2, "core", 0.0, 0.0));
        owned.add(oneshot(6, "thunder", 2, "fantasy", 0.0, 0.0));
        owned.add(oneshot(7, "thunder", 4, "fantasy", 0.0, 0.0));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("forest", 4, 9));
        cues.add(bedCue("ocean", 2, 7));
        cues.add(bedCue("cave", 7, 5));
        cues.add(bedCue("rain", 4, 2));                 // fourth bed -> dropped by the cap
        cues.add(bedCue("storm", 5, 1));                // unowned key -> V-A fallback + upsell
        cues.add(bedCue("not_a_real_key", 5, 10));      // not in the vocabulary -> skipped
        cues.add(oneshotCue("thunder", 9, 6, null));    // default frequency by intensity
        cues.add(oneshotCue("thunder", 3, 4, 5));       // explicit density
        cues.add(new SoundCue("wind", "music", 5, 5, null, null)); // neither bed nor oneshot

        ResolveResult viaPack = SoundscapeSelector.resolveLayers(cues, "Fantasy", owned);
        ResolveResult viaLookup = SoundscapeSelector.resolveLayers(
                cues, SoundscapeSelector.packLookup("Fantasy", owned));

        List<SceneLayerSpec> expected = viaPack.getLayers();
        List<SceneLayerSpec> actual = viaLookup.getLayers();
        assertEquals("fixture resolves three beds and two one-shots", 5, expected.size());
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals("asset id of layer " + i,
                    expected.get(i).getAssetId(), actual.get(i).getAssetId());
            assertEquals("role of layer " + i, expected.get(i).getRole(), actual.get(i).getRole());
            assertEquals("volume of layer " + i,
                    expected.get(i).getVolume(), actual.get(i).getVolume());
            assertEquals("frequency of layer " + i,
                    expected.get(i).getOneshotFrequencyPerMin(),
                    actual.get(i).getOneshotFrequencyPerMin());
        }
        assertEquals(viaPack.getUnownedKeys(), viaLookup.getUnownedKeys());
        assertTrue(viaLookup.getUnownedKeys().contains("storm"));
    }

    @Test
    public void lookupReturningNullDropsCueOnly() {
        final AmbienceAsset desert = bed(42, "desert", 2, "core", 0.0, 0.0);
        final List<String> categoriesSeen = new ArrayList<>();
        SoundscapeSelector.AssetLookup lookup = (cue, category, unownedOut) -> {
            categoriesSeen.add(cue.getKey() + ":" + category);
            return "desert".equals(cue.getKey()) ? desert : null;
        };

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("wind", 5, 9));   // higher prominence, but the lookup has nothing for it
        cues.add(bedCue("desert", 5, 3));

        ResolveResult result = SoundscapeSelector.resolveLayers(cues, lookup);

        assertEquals(1, result.getLayers().size());
        SceneLayerSpec only = result.getLayers().get(0);
        assertEquals("BED", only.getRole());
        assertEquals(42, only.getAssetId());
        assertEquals("the dropped cue takes no share of the bed budget",
                SoundscapeSelector.BED_BUS_BUDGET, only.getVolume());
        assertTrue("a null from the lookup is not an upsell by itself",
                result.getUnownedKeys().isEmpty());

        List<String> expectedCalls = new ArrayList<>();
        expectedCalls.add("wind:" + SoundscapeSelector.CATEGORY_BED);
        expectedCalls.add("desert:" + SoundscapeSelector.CATEGORY_BED);
        assertEquals(expectedCalls, categoriesSeen);
    }

    // ---- parseCues: best-effort, snake_case density_per_min ---------------

    @Test
    public void parseCues_parsesFieldsAndSnakeCaseDensity() {
        String json = "[{\"key\":\"rain\",\"role\":\"bed\",\"intensity\":2,\"prominence\":55},"
                + "{\"key\":\"thunder\",\"role\":\"oneshot\",\"intensity\":3,\"prominence\":50,"
                + "\"density_per_min\":2,\"distance\":\"far\"}]";

        List<SoundCue> cues = SoundscapeSelector.parseCues(json);
        assertEquals(2, cues.size());

        SoundCue rain = cues.get(0);
        assertEquals("rain", rain.getKey());
        assertEquals("bed", rain.getRole());
        assertEquals(2, rain.getIntensity());
        assertEquals(55, rain.getProminence());
        assertEquals(null, rain.getDensityPerMin());

        SoundCue thunder = cues.get(1);
        assertEquals("thunder", thunder.getKey());
        assertEquals("oneshot", thunder.getRole());
        assertEquals(Integer.valueOf(2), thunder.getDensityPerMin());
        assertEquals("far", thunder.getDistance());
    }

    @Test
    public void parseCues_nullBlankOrMalformed_yieldsEmptyListNeverThrows() {
        assertTrue(SoundscapeSelector.parseCues(null).isEmpty());
        assertTrue(SoundscapeSelector.parseCues("").isEmpty());
        assertTrue(SoundscapeSelector.parseCues("   ").isEmpty());
        assertTrue(SoundscapeSelector.parseCues("{ not valid json").isEmpty());
        // A JSON object (not an array) is malformed for the cue-list type -> empty, no throw.
        assertTrue(SoundscapeSelector.parseCues("{\"key\":\"rain\"}").isEmpty());
    }

    // ---- end-to-end: parseCues -> resolveLayers ---------------------------

    @Test
    public void parseThenResolve_endToEnd() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "rain", 2, "fantasy", -0.4, 0.4));
        owned.add(oneshot(2, "thunder", 3, "fantasy", 0.0, 0.0));

        String json = "[{\"key\":\"rain\",\"role\":\"bed\",\"intensity\":2,\"prominence\":6},"
                + "{\"key\":\"thunder\",\"role\":\"oneshot\",\"intensity\":3,\"prominence\":5,"
                + "\"density_per_min\":2}]";

        ResolveResult result =
                SoundscapeSelector.resolveLayers(SoundscapeSelector.parseCues(json), "fantasy", owned);

        assertEquals(2, result.getLayers().size());
        assertEquals(1, bedsOf(result.getLayers()).get(0).getAssetId());
        assertTrue(result.getUnownedKeys().isEmpty());
    }

    // ---- regression: genre label casing must not defeat the genre tier ----

    @Test
    public void genreMatchedCaseInsensitively_prefersGenreBundleOverCore() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "forest", 2, "core", 0.2, 0.3));
        owned.add(bed(2, "forest", 2, "fantasy", 0.2, 0.3));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("forest", 2, 6));

        // Genre LABEL casing ("Fantasy") differs from the canonical bundle_id ("fantasy") — the
        // genre tier must still fire and pick the fantasy bed, not fall through to core (id 1).
        ResolveResult r = SoundscapeSelector.resolveLayers(cues, "Fantasy", owned);
        List<SceneLayerSpec> beds = bedsOf(r.getLayers());
        assertEquals(1, beds.size());
        assertEquals(2, beds.get(0).getAssetId());
    }

    // ---- regression: all-zero-prominence beds split the bus budget --------

    @Test
    public void allZeroProminenceBeds_splitBusBudget_notWholeBudgetEach() {
        List<AmbienceAsset> owned = new ArrayList<>();
        owned.add(bed(1, "forest", 2, "core", 0.2, 0.3));
        owned.add(bed(2, "ocean", 2, "core", 0.2, 0.3));

        List<SoundCue> cues = new ArrayList<>();
        cues.add(bedCue("forest", 2, 0)); // prominence 0
        cues.add(bedCue("ocean", 2, 0));  // prominence 0

        ResolveResult r = SoundscapeSelector.resolveLayers(cues, "core", owned);
        List<SceneLayerSpec> beds = bedsOf(r.getLayers());
        assertEquals(2, beds.size());

        int sum = 0;
        for (SceneLayerSpec b : beds) {
            sum += b.getVolume();
        }
        // Together they must stay within the ambience-bus budget (not BED_BUS_BUDGET each).
        assertTrue("all-zero-prominence beds exceeded the bus budget: " + sum,
                sum <= SoundscapeSelector.BED_BUS_BUDGET);
        assertEquals(SoundscapeSelector.BED_BUS_BUDGET / 2, beds.get(0).getVolume());
    }
}
