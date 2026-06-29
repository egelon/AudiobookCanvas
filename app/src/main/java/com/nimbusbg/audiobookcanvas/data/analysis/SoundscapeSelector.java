package com.nimbusbg.audiobookcanvas.data.analysis;

import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure scene-to-layer selection (soundscape Phase C, task 13).
 *
 * <p>Given a scene's mood + setting hint and the available {@link AmbienceAsset}
 * catalog, choose the {@link SceneLayerSpec}s to play: one BED (always, if the
 * catalog has any bed) plus 0&ndash;2 ONESHOTs. The selection is a <b>pure,
 * total, deterministic</b> function of the {@code (SceneMood, catalog)} pair:
 * it never touches Room/Android, it always returns a list (empty only when the
 * catalog has no bed), and the same mood over the same catalog always yields the
 * same asset ids.
 *
 * <p><b>Determinism =&gt; implicit dedup.</b> The chosen bed/one-shot ids depend
 * only on {@code (effect_key, intensity_level)} and stable tie-breaks (lowest
 * asset id), not on catalog ordering. So two scenes that share an atmosphere +
 * intensity resolve to the SAME {@code assetId}(s); callers can reuse the asset
 * across scenes without an extra de-dup pass.
 *
 * <h3>Bed selection</h3>
 * <ol>
 *   <li>Pick a target {@code effect_key}: the scene's {@code settingEffectKey}
 *       hint when present AND a bed with that key exists; otherwise the
 *       {@code effect_key} of the bed nearest the scene in V-A space (squared
 *       Euclidean over {@code (valence, arousal)}).</li>
 *   <li>Within that key, pick the variant at the scene's {@code intensityLevel};
 *       if that exact level is missing, fall back to the nearest available level
 *       (ties &rarr; lower level). Ties on id &rarr; lowest id.</li>
 * </ol>
 *
 * <h3>One-shot selection</h3>
 * Up to two ONESHOT assets whose {@code effect_key} matches the scene's setting
 * hint, then its primary atmosphere, then its secondary atmosphere (in that
 * preference order, de-duplicated by effect key). Each is taken at the variant
 * nearest the scene's intensity level. Its {@code oneshotFrequencyPerMin} is
 * scaled by intensity (higher intensity &rarr; more frequent).
 */
public final class SoundscapeSelector {

    // ---- tunables (recorded in the handoff) -------------------------------

    /** Bed sits low in the mix. */
    static final int BED_VOLUME = 15;
    /** One-shots sit a bit higher than the bed. */
    static final int ONESHOT_VOLUME = 25;
    /** Max number of one-shot layers per scene. */
    static final int MAX_ONESHOTS = 2;
    /** One-shot frequency (per minute) = this * intensityLevel (1..4 -> 2,4,6,8). */
    static final int ONESHOT_FREQ_PER_LEVEL = 2;

    static final String ROLE_BED = "BED";
    static final String ROLE_ONESHOT = "ONESHOT";

    private static final String CATEGORY_BED = "BED";
    private static final String CATEGORY_ONESHOT = "ONESHOT";

    private SoundscapeSelector() {}

    /**
     * Select the layers for {@code scene} from {@code catalog}.
     *
     * @return BED first (when a bed exists) then 0&ndash;2 ONESHOTs; never null,
     * empty only when the catalog contains no BED asset.
     */
    public static List<SceneLayerSpec> selectLayers(SceneMood scene, List<AmbienceAsset> catalog) {
        List<SceneLayerSpec> specs = new ArrayList<>();
        if (scene == null || catalog == null || catalog.isEmpty()) {
            return specs;
        }

        AmbienceAsset bed = selectBed(scene, catalog);
        if (bed == null) {
            // No bed in the catalog -> nothing to anchor the scene; return empty.
            return specs;
        }
        specs.add(new SceneLayerSpec(bed.getId(), ROLE_BED, clampVolume(BED_VOLUME), null));

        int freq = oneshotFrequencyFor(scene.getIntensityLevel());
        for (AmbienceAsset oneshot : selectOneshots(scene, catalog)) {
            specs.add(new SceneLayerSpec(
                    oneshot.getId(), ROLE_ONESHOT, clampVolume(ONESHOT_VOLUME), freq));
        }
        return specs;
    }

    // ---- bed --------------------------------------------------------------

    private static AmbienceAsset selectBed(SceneMood scene, List<AmbienceAsset> catalog) {
        List<AmbienceAsset> beds = ofCategory(catalog, CATEGORY_BED);
        if (beds.isEmpty()) {
            return null;
        }
        String targetKey = resolveBedEffectKey(scene, beds);
        List<AmbienceAsset> withKey = withEffectKey(beds, targetKey);
        // targetKey is always one present among beds, so withKey is non-empty.
        return nearestIntensityVariant(withKey, scene.getIntensityLevel());
    }

    /**
     * The setting hint when it actually matches a bed, otherwise the effect key
     * of the V-A-nearest bed.
     */
    private static String resolveBedEffectKey(SceneMood scene, List<AmbienceAsset> beds) {
        String hint = scene.getSettingEffectKey();
        if (hint != null && !hint.isEmpty() && hasEffectKey(beds, hint)) {
            return hint;
        }
        AmbienceAsset nearest = nearestByVa(scene, beds);
        return nearest.getEffectKey();
    }

    // ---- one-shots --------------------------------------------------------

    private static List<AmbienceAsset> selectOneshots(SceneMood scene, List<AmbienceAsset> catalog) {
        List<AmbienceAsset> oneshots = ofCategory(catalog, CATEGORY_ONESHOT);
        List<AmbienceAsset> chosen = new ArrayList<>();
        if (oneshots.isEmpty()) {
            return chosen;
        }
        // Preference order: setting hint, primary atmosphere, secondary atmosphere.
        // De-dup keys so each contributes at most one layer.
        Set<String> keys = new LinkedHashSet<>();
        addIfPresent(keys, scene.getSettingEffectKey());
        addIfPresent(keys, scene.getPrimaryAtmosphere());
        addIfPresent(keys, scene.getSecondaryAtmosphere());

        for (String key : keys) {
            List<AmbienceAsset> withKey = withEffectKey(oneshots, key);
            if (withKey.isEmpty()) {
                continue;
            }
            chosen.add(nearestIntensityVariant(withKey, scene.getIntensityLevel()));
            if (chosen.size() >= MAX_ONESHOTS) {
                break;
            }
        }
        return chosen;
    }

    static int oneshotFrequencyFor(int intensityLevel) {
        int level = intensityLevel < 1 ? 1 : intensityLevel;
        return ONESHOT_FREQ_PER_LEVEL * level;
    }

    // ---- shared selection primitives -------------------------------------

    private static List<AmbienceAsset> ofCategory(List<AmbienceAsset> catalog, String category) {
        List<AmbienceAsset> out = new ArrayList<>();
        for (AmbienceAsset a : catalog) {
            if (a != null && category.equals(a.getCategory())) {
                out.add(a);
            }
        }
        return out;
    }

    private static List<AmbienceAsset> withEffectKey(List<AmbienceAsset> assets, String effectKey) {
        List<AmbienceAsset> out = new ArrayList<>();
        for (AmbienceAsset a : assets) {
            if (effectKey != null && effectKey.equals(a.getEffectKey())) {
                out.add(a);
            }
        }
        return out;
    }

    private static boolean hasEffectKey(List<AmbienceAsset> assets, String effectKey) {
        for (AmbienceAsset a : assets) {
            if (effectKey.equals(a.getEffectKey())) {
                return true;
            }
        }
        return false;
    }

    /** Nearest in squared-Euclidean V-A; ties broken by lowest asset id. */
    private static AmbienceAsset nearestByVa(SceneMood scene, List<AmbienceAsset> assets) {
        AmbienceAsset best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (AmbienceAsset a : assets) {
            double dv = scene.getValence() - a.getValence();
            double da = scene.getArousal() - a.getArousal();
            double distSq = dv * dv + da * da;
            if (distSq < bestDistSq || (distSq == bestDistSq && a.getId() < best.getId())) {
                bestDistSq = distSq;
                best = a;
            }
        }
        return best;
    }

    /**
     * Among assets that already share an effect key, the one whose intensity
     * level is closest to {@code targetLevel}. Ties on distance break toward the
     * LOWER level; ties on level break toward the LOWEST asset id.
     */
    private static AmbienceAsset nearestIntensityVariant(List<AmbienceAsset> assets, int targetLevel) {
        AmbienceAsset best = null;
        int bestDist = Integer.MAX_VALUE;
        for (AmbienceAsset a : assets) {
            int dist = Math.abs(a.getIntensityLevel() - targetLevel);
            if (dist < bestDist) {
                bestDist = dist;
                best = a;
            } else if (dist == bestDist) {
                if (a.getIntensityLevel() < best.getIntensityLevel()
                        || (a.getIntensityLevel() == best.getIntensityLevel()
                            && a.getId() < best.getId())) {
                    best = a;
                }
            }
        }
        return best;
    }

    private static void addIfPresent(Set<String> set, String key) {
        if (key != null && !key.isEmpty()) {
            set.add(key);
        }
    }

    private static int clampVolume(int v) {
        return v < 0 ? 0 : (v > 100 ? 100 : v);
    }

    // ======================================================================
    // Value types (plain POJOs — no Android/Room).
    // ======================================================================

    /**
     * The selection input: a scene's mood + setting hint + pre-derived
     * atmosphere families. {@code valence}/{@code arousal} drive V-A matching;
     * {@code intensityLevel} (1..4) picks the bed variant and scales one-shot
     * frequency; {@code settingEffectKey} (nullable) is the strongest bed hint;
     * {@code primaryAtmosphere}/{@code secondaryAtmosphere} (nullable) drive
     * one-shot matching.
     */
    public static final class SceneMood {
        private final double valence;
        private final double arousal;
        private final int intensityLevel;
        private final String settingEffectKey;   // nullable
        private final String primaryAtmosphere;  // nullable
        private final String secondaryAtmosphere;// nullable

        public SceneMood(double valence, double arousal, int intensityLevel,
                         String settingEffectKey, String primaryAtmosphere,
                         String secondaryAtmosphere) {
            this.valence = valence;
            this.arousal = arousal;
            this.intensityLevel = intensityLevel;
            this.settingEffectKey = settingEffectKey;
            this.primaryAtmosphere = primaryAtmosphere;
            this.secondaryAtmosphere = secondaryAtmosphere;
        }

        public double getValence() { return valence; }
        public double getArousal() { return arousal; }
        public int getIntensityLevel() { return intensityLevel; }
        public String getSettingEffectKey() { return settingEffectKey; }
        public String getPrimaryAtmosphere() { return primaryAtmosphere; }
        public String getSecondaryAtmosphere() { return secondaryAtmosphere; }
    }

    /**
     * One selected layer of a scene's mix (the unit task 16's mixer consumes).
     * {@code assetId} references an {@link AmbienceAsset} row; {@code role} is
     * {@code "BED"} or {@code "ONESHOT"}; {@code volume} is 0..100;
     * {@code oneshotFrequencyPerMin} is set for one-shots and {@code null} for
     * the bed.
     */
    public static final class SceneLayerSpec {
        private final int assetId;
        private final String role;
        private final int volume;
        private final Integer oneshotFrequencyPerMin; // null for a bed

        public SceneLayerSpec(int assetId, String role, int volume,
                              Integer oneshotFrequencyPerMin) {
            this.assetId = assetId;
            this.role = role;
            this.volume = volume;
            this.oneshotFrequencyPerMin = oneshotFrequencyPerMin;
        }

        public int getAssetId() { return assetId; }
        public String getRole() { return role; }
        public int getVolume() { return volume; }
        public Integer getOneshotFrequencyPerMin() { return oneshotFrequencyPerMin; }
    }
}
