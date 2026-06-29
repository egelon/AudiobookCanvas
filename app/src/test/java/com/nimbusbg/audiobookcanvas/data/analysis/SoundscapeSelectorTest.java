package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SceneLayerSpec;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SceneMood;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-logic tests for {@link SoundscapeSelector} (soundscape Phase C, task 13).
 */
public class SoundscapeSelectorTest {

    // ---- helpers ----------------------------------------------------------

    private static AmbienceAsset asset(int id, String effect, String category,
                                       int level, double v, double a) {
        AmbienceAsset asset = new AmbienceAsset(
                null, effect, category, level,
                "assets/ambience/" + effect + "_" + level + ".ogg",
                v, a, "BUNDLED", "CC0-1.0", null);
        asset.setId(id);
        return asset;
    }

    private static AmbienceAsset bed(int id, String effect, int level, double v, double a) {
        return asset(id, effect, "BED", level, v, a);
    }

    private static AmbienceAsset oneshot(int id, String effect, int level, double v, double a) {
        return asset(id, effect, "ONESHOT", level, v, a);
    }

    private static SceneLayerSpec bedSpec(List<SceneLayerSpec> specs) {
        for (SceneLayerSpec s : specs) {
            if ("BED".equals(s.getRole())) {
                return s;
            }
        }
        return null;
    }

    private static List<SceneLayerSpec> oneshotSpecs(List<SceneLayerSpec> specs) {
        List<SceneLayerSpec> out = new ArrayList<>();
        for (SceneLayerSpec s : specs) {
            if ("ONESHOT".equals(s.getRole())) {
                out.add(s);
            }
        }
        return out;
    }

    // ---- 1. intensity drives bed level -----------------------------------

    @Test
    public void calmSceneLowBed_highArousalSceneHigherBed_sameSetting() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(11, "forest", 1, 0.5, 0.15));
        catalog.add(bed(12, "forest", 2, 0.5, 0.40));
        catalog.add(bed(13, "forest", 3, 0.5, 0.60));
        catalog.add(bed(14, "forest", 4, 0.5, 0.90));

        SceneMood calm = new SceneMood(0.5, 0.10, 1, "forest", "calm", "tender");
        SceneMood intense = new SceneMood(0.5, 0.95, 4, "forest", "action", "fear");

        SceneLayerSpec calmBed = bedSpec(SoundscapeSelector.selectLayers(calm, catalog));
        SceneLayerSpec intenseBed = bedSpec(SoundscapeSelector.selectLayers(intense, catalog));

        assertNotNull(calmBed);
        assertNotNull(intenseBed);
        assertEquals(11, calmBed.getAssetId());   // level 1
        assertEquals(14, intenseBed.getAssetId()); // level 4
    }

    // ---- 2. explicit setting hint wins over V-A --------------------------

    @Test
    public void settingHintWins_evenWhenAnotherAtmosphereIsCloserInVA() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        // "calm" bed sits exactly on the scene's V-A point (closest by distance).
        catalog.add(bed(21, "calm", 1, 0.6, 0.15));
        // "rain" bed is far away in V-A space.
        catalog.add(bed(22, "rain", 1, -0.8, 0.90));

        SceneMood scene = new SceneMood(0.6, 0.15, 1, "rain", "calm", "tender");

        SceneLayerSpec chosen = bedSpec(SoundscapeSelector.selectLayers(scene, catalog));
        assertNotNull(chosen);
        assertEquals(22, chosen.getAssetId());
        assertEquals("rain", catalogById(catalog, chosen.getAssetId()).getEffectKey());
    }

    // ---- 3. no setting hint => nearest V-A -------------------------------

    @Test
    public void noSettingHint_fallsBackToNearestVaBed() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(31, "calm", 1, 0.6, 0.15));   // near the scene
        catalog.add(bed(32, "fear", 1, -0.6, 0.90));  // far from the scene

        SceneMood scene = new SceneMood(0.55, 0.18, 1, null, "calm", "tender");

        SceneLayerSpec chosen = bedSpec(SoundscapeSelector.selectLayers(scene, catalog));
        assertNotNull(chosen);
        assertEquals(31, chosen.getAssetId());
    }

    // ---- 4. determinism / dedup ------------------------------------------

    @Test
    public void identicalAtmosphereAndIntensity_yieldSameAssetIds() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(41, "rain", 2, -0.4, 0.40));
        catalog.add(bed(42, "rain", 3, -0.4, 0.60));
        catalog.add(oneshot(43, "rain", 2, -0.4, 0.40));
        catalog.add(oneshot(44, "tension", 2, -0.4, 0.60));

        SceneMood a = new SceneMood(-0.4, 0.55, 3, "rain", "tension", "dread");
        SceneMood b = new SceneMood(-0.4, 0.55, 3, "rain", "tension", "dread");

        List<SceneLayerSpec> specsA = SoundscapeSelector.selectLayers(a, catalog);
        List<SceneLayerSpec> specsB = SoundscapeSelector.selectLayers(b, catalog);

        assertEquals(idList(specsA), idList(specsB));
        // bed resolves to the same single asset both times.
        assertEquals(bedSpec(specsA).getAssetId(), bedSpec(specsB).getAssetId());
    }

    // ---- 5. missing exact intensity variant => nearest level, never null --

    @Test
    public void missingExactIntensity_picksNearestAvailableLevel() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(51, "rain", 2, -0.4, 0.40));
        catalog.add(bed(52, "rain", 3, -0.4, 0.60));

        SceneMood scene = new SceneMood(-0.4, 0.95, 4, "rain", "tension", "dread");

        List<SceneLayerSpec> specs = SoundscapeSelector.selectLayers(scene, catalog);
        SceneLayerSpec chosen = bedSpec(specs);
        assertNotNull(chosen);
        // level 4 missing -> nearest available is level 3 (asset 52).
        assertEquals(52, chosen.getAssetId());
    }

    // ---- extra coverage: oneshots, volumes, totality ---------------------

    @Test
    public void oneshotsScaledByIntensity_higherIntensityMoreFrequent() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(61, "rain", 2, -0.4, 0.40));
        catalog.add(oneshot(62, "rain", 2, -0.4, 0.40));

        SceneMood low = new SceneMood(-0.4, 0.40, 2, "rain", "tension", "dread");
        SceneMood high = new SceneMood(-0.4, 0.40, 4, "rain", "tension", "dread");

        List<SceneLayerSpec> lowSpecs = SoundscapeSelector.selectLayers(low, catalog);
        List<SceneLayerSpec> highSpecs = SoundscapeSelector.selectLayers(high, catalog);

        SceneLayerSpec lowOne = oneshotSpecs(lowSpecs).get(0);
        SceneLayerSpec highOne = oneshotSpecs(highSpecs).get(0);

        assertNotNull(lowOne.getOneshotFrequencyPerMin());
        assertNotNull(highOne.getOneshotFrequencyPerMin());
        assertTrue(highOne.getOneshotFrequencyPerMin() > lowOne.getOneshotFrequencyPerMin());
    }

    @Test
    public void atMostTwoOneshots() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(71, "rain", 2, -0.4, 0.40));
        catalog.add(oneshot(72, "rain", 2, -0.4, 0.40));
        catalog.add(oneshot(73, "tension", 2, -0.4, 0.60));
        catalog.add(oneshot(74, "dread", 2, -0.7, 0.50));

        SceneMood scene = new SceneMood(-0.4, 0.45, 2, "rain", "tension", "dread");
        List<SceneLayerSpec> oneshots = oneshotSpecs(SoundscapeSelector.selectLayers(scene, catalog));
        assertTrue(oneshots.size() <= 2);
    }

    @Test
    public void volumesAreClampedAndBedQuieterThanOneshots() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(81, "rain", 2, -0.4, 0.40));
        catalog.add(oneshot(82, "rain", 2, -0.4, 0.40));

        SceneMood scene = new SceneMood(-0.4, 0.45, 2, "rain", "tension", "dread");
        List<SceneLayerSpec> specs = SoundscapeSelector.selectLayers(scene, catalog);

        for (SceneLayerSpec s : specs) {
            assertTrue(s.getVolume() >= 0 && s.getVolume() <= 100);
        }
        SceneLayerSpec bed = bedSpec(specs);
        SceneLayerSpec one = oneshotSpecs(specs).get(0);
        assertTrue(bed.getVolume() < one.getVolume());
    }

    @Test
    public void emptyCatalog_returnsEmptyListNeverNull() {
        SceneMood scene = new SceneMood(0.0, 0.5, 2, "rain", "tension", "dread");
        List<SceneLayerSpec> specs = SoundscapeSelector.selectLayers(scene, new ArrayList<AmbienceAsset>());
        assertNotNull(specs);
        assertTrue(specs.isEmpty());
    }

    @Test
    public void bedSpecCarriesNoOneshotFrequency() {
        List<AmbienceAsset> catalog = new ArrayList<>();
        catalog.add(bed(91, "rain", 2, -0.4, 0.40));
        SceneMood scene = new SceneMood(-0.4, 0.45, 2, "rain", "tension", "dread");
        SceneLayerSpec bed = bedSpec(SoundscapeSelector.selectLayers(scene, catalog));
        assertNotNull(bed);
        assertNull(bed.getOneshotFrequencyPerMin());
    }

    // ---- helpers ----------------------------------------------------------

    private static AmbienceAsset catalogById(List<AmbienceAsset> catalog, int id) {
        for (AmbienceAsset a : catalog) {
            if (a.getId() == id) {
                return a;
            }
        }
        return null;
    }

    private static List<Integer> idList(List<SceneLayerSpec> specs) {
        List<Integer> ids = new ArrayList<>();
        for (SceneLayerSpec s : specs) {
            ids.add(s.getAssetId());
        }
        return ids;
    }
}
