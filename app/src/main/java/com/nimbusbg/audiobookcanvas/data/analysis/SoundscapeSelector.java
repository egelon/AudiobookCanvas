package com.nimbusbg.audiobookcanvas.data.analysis;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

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

    // ---- multi-source resolver tunables (Phase 4) -------------------------

    /**
     * Ambience-bus budget: all concurrent BED layers together must sit at or below
     * this. Split across beds by relative prominence so three beds don't turn to mud
     * (mirrors the single-bed {@link #BED_VOLUME}).
     */
    static final int BED_BUS_BUDGET = BED_VOLUME;
    /** At most this many concurrent BED layers per scene (lowest-prominence dropped past it). */
    static final int MAX_BEDS = 3;
    /** At most this many concurrent ONESHOT layers per scene (lowest-prominence dropped past it). */
    static final int MAX_ONESHOT_POOLS = 3;
    /** The genre-neutral bundle every project owns; used as the precedence fallback below the project genre. */
    static final String CORE_BUNDLE = "core";
    /** Cue-object {@code role} values (the {@code sound_cues} JSON), matched case-insensitively. */
    static final String CUE_ROLE_BED = "bed";
    static final String CUE_ROLE_ONESHOT = "oneshot";

    static final String ROLE_BED = "BED";
    static final String ROLE_ONESHOT = "ONESHOT";

    private static final String CATEGORY_BED = "BED";
    private static final String CATEGORY_ONESHOT = "ONESHOT";

    private static final Type CUE_LIST_TYPE = new TypeToken<List<CueJson>>() {}.getType();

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

    // ======================================================================
    // Multi-source cue -> asset resolver (Phase 4).
    //
    // A NEW path, alongside selectLayers/SceneMood (which the current bake still
    // uses). Where selectLayers derives layers from a scene's *mood*, this path
    // resolves the LLM's explicit per-scene sound_cues[] against the project's
    // OWNED asset catalog, with bundle precedence (project genre -> core ->
    // whole-category V-A fallback) and an upsell signal for cues the user does
    // not yet own. Pure, total, deterministic (ties -> lowest asset id).
    // ======================================================================

    /**
     * Parse a scene's {@code sound_cues} JSON array (as emitted by the model and carried
     * verbatim onto {@code SceneDraft}) into {@link SoundCue}s. Best-effort and total:
     * returns an empty list on null/blank/malformed input and never throws. Snake_case
     * {@code density_per_min} is mapped via {@link SerializedName}.
     */
    public static List<SoundCue> parseCues(String soundCuesJson) {
        List<SoundCue> out = new ArrayList<>();
        if (soundCuesJson == null || soundCuesJson.trim().isEmpty()) {
            return out;
        }
        List<CueJson> raw;
        try {
            raw = new Gson().fromJson(soundCuesJson, CUE_LIST_TYPE);
        } catch (RuntimeException malformed) {
            return out; // never throw — a bad cue array simply yields no cues.
        }
        if (raw == null) {
            return out;
        }
        for (CueJson c : raw) {
            if (c == null) {
                continue;
            }
            out.add(new SoundCue(c.key, c.role, c.intensity, c.prominence, c.densityPerMin, c.distance));
        }
        return out;
    }

    /**
     * Resolve a scene's {@code cues} against the project's {@code ownedCatalog} into the
     * concrete {@link SceneLayerSpec}s to play, plus the set of cue keys the user does not
     * yet own (an upsell signal).
     *
     * <p><b>Per cue (in order):</b> a cue is SKIPPED when its {@code key} is not in the
     * controlled {@link SemanticVocabulary} (review-note validation) or its {@code role} is
     * neither {@code bed} nor {@code oneshot}. Otherwise the cue's category is BED for role
     * {@code bed} and ONESHOT for role {@code oneshot}, and the candidate assets are the
     * owned assets of that category whose {@code semantic_key} equals the cue key.
     *
     * <p><b>Precedence</b> among candidates: assets from the project {@code genre} bundle,
     * else assets from the {@code core} bundle, else &mdash; when the key has no owned
     * realization at all &mdash; a fallback to the nearest asset in the WHOLE owned category
     * by V-A (neutral cue mood), with the cue key recorded in {@link ResolveResult#getUnownedKeys()}.
     * Within the chosen candidate list the intensity variant nearest {@code cue.intensity} is
     * picked ({@link #nearestIntensityVariant}).
     *
     * <p><b>Caps:</b> at most {@link #MAX_BEDS} beds and {@link #MAX_ONESHOT_POOLS} one-shots;
     * the lowest-{@code prominence} cues beyond a cap are dropped. <b>Volume:</b> concurrent
     * BED prominences are normalized so their volumes sum to at most {@link #BED_BUS_BUDGET};
     * one-shots use {@link #ONESHOT_VOLUME} scaled by prominence. One-shot frequency comes from
     * {@code cue.densityPerMin}, defaulting to {@link #oneshotFrequencyFor(int)} when null.
     *
     * @return beds first (in cue order, post-cap) then one-shots; never null.
     */
    public static ResolveResult resolveLayers(List<SoundCue> cues, String genre,
                                              List<AmbienceAsset> ownedCatalog) {
        List<SceneLayerSpec> layers = new ArrayList<>();
        // Deterministic, sorted upsell set (order independent of catalog/cue insertion).
        Set<String> unowned = new TreeSet<>();
        if (cues == null || cues.isEmpty()) {
            return new ResolveResult(layers, unowned);
        }
        List<AmbienceAsset> catalog = ownedCatalog == null ? new ArrayList<>() : ownedCatalog;

        // Resolve each valid cue to an asset, keeping the cue alongside for volume/cap math.
        List<Resolved> beds = new ArrayList<>();
        List<Resolved> oneshots = new ArrayList<>();
        for (SoundCue cue : cues) {
            if (cue == null || cue.key == null || !SemanticVocabulary.contains(cue.key)) {
                continue; // review-note validation: unknown keys are dropped.
            }
            String role = cue.role == null ? "" : cue.role.trim().toLowerCase(Locale.ROOT);
            final String category;
            if (CUE_ROLE_BED.equals(role)) {
                category = CATEGORY_BED;
            } else if (CUE_ROLE_ONESHOT.equals(role)) {
                category = CATEGORY_ONESHOT;
            } else {
                continue; // neither bed nor oneshot.
            }

            AmbienceAsset asset = resolveOne(cue, category, genre, catalog, unowned);
            if (asset == null) {
                continue; // owned category is empty for that role -> nothing to play.
            }
            Resolved r = new Resolved(cue, asset);
            if (category.equals(CATEGORY_BED)) {
                beds.add(r);
            } else {
                oneshots.add(r);
            }
        }

        // Caps: keep the highest-prominence cues, drop the rest (ties -> lowest asset id).
        beds = applyCap(beds, MAX_BEDS);
        oneshots = applyCap(oneshots, MAX_ONESHOT_POOLS);

        // Beds: normalize concurrent prominences onto the ambience-bus budget.
        int bedProminenceSum = 0;
        for (Resolved r : beds) {
            bedProminenceSum += Math.max(0, r.cue.prominence);
        }
        int bedCount = beds.size();
        for (Resolved r : beds) {
            layers.add(new SceneLayerSpec(
                    r.asset.getId(), ROLE_BED,
                    bedVolume(r.cue.prominence, bedProminenceSum, bedCount), null));
        }

        // One-shots: prominence-scaled volume; density from the cue (default by intensity).
        for (Resolved r : oneshots) {
            Integer freq = r.cue.densityPerMin != null
                    ? Math.max(0, r.cue.densityPerMin)
                    : oneshotFrequencyFor(r.cue.intensity);
            layers.add(new SceneLayerSpec(
                    r.asset.getId(), ROLE_ONESHOT, oneshotVolume(r.cue.prominence), freq));
        }

        return new ResolveResult(layers, unowned);
    }

    /**
     * Pick the concrete asset for one already-validated cue: candidates are the owned
     * {@code category} assets whose {@code semantic_key} equals the cue key, restricted first
     * to the project genre bundle, else the core bundle. If the key has NO owned realization,
     * fall back to the whole owned category by nearest V-A and record the key as unowned.
     */
    private static AmbienceAsset resolveOne(SoundCue cue, String category, String genre,
                                            List<AmbienceAsset> catalog, Set<String> unowned) {
        List<AmbienceAsset> categoryAssets = ofCategory(catalog, category);
        List<AmbienceAsset> withKey = withSemanticKey(categoryAssets, cue.key);
        if (!withKey.isEmpty()) {
            List<AmbienceAsset> genreCandidates = ofBundle(withKey, genre);
            if (!genreCandidates.isEmpty()) {
                return nearestIntensityVariant(genreCandidates, cue.intensity);
            }
            List<AmbienceAsset> coreCandidates = ofBundle(withKey, CORE_BUNDLE);
            if (!coreCandidates.isEmpty()) {
                return nearestIntensityVariant(coreCandidates, cue.intensity);
            }
            // Owned under some other bundle: still an owned realization of the key.
            return nearestIntensityVariant(withKey, cue.intensity);
        }
        // No owned realization of this key -> upsell signal, whether or not the owned
        // category has anything to fall back to.
        unowned.add(cue.key);
        if (categoryAssets.isEmpty()) {
            return null; // nothing of this category owned at all -> no layer, just the upsell.
        }
        return nearestByVa(neutralMoodFor(cue), categoryAssets);
    }

    /** Keep the {@code cap} highest-prominence resolutions; ties break toward the lowest asset id. */
    private static List<Resolved> applyCap(List<Resolved> resolved, int cap) {
        if (resolved.size() <= cap) {
            return resolved;
        }
        List<Resolved> sorted = new ArrayList<>(resolved);
        // Higher prominence first; on a tie, lower asset id first (deterministic drop).
        sorted.sort(new Comparator<Resolved>() {
            @Override
            public int compare(Resolved a, Resolved b) {
                int byProminence = Integer.compare(b.cue.prominence, a.cue.prominence);
                if (byProminence != 0) {
                    return byProminence;
                }
                return Integer.compare(a.asset.getId(), b.asset.getId());
            }
        });
        return new ArrayList<>(sorted.subList(0, cap));
    }

    /**
     * One bed's slice of the ambience-bus budget: {@code prominence / sum(prominences)} of
     * {@link #BED_BUS_BUDGET}, so concurrent beds together stay at or below the budget. A single
     * bed gets the whole budget; a degenerate all-zero-prominence set splits it evenly.
     */
    private static int bedVolume(int prominence, int prominenceSum, int bedCount) {
        if (prominenceSum <= 0) {
            // Degenerate: no prominence signal at all -> split the bus budget EVENLY across the
            // concurrent beds so together they stay within budget (not the whole budget each).
            return clampVolume(BED_BUS_BUDGET / Math.max(1, bedCount));
        }
        int p = Math.max(0, prominence);
        return clampVolume((int) Math.round((double) BED_BUS_BUDGET * p / prominenceSum));
    }

    /** A one-shot's volume: {@link #ONESHOT_VOLUME} scaled by {@code prominence}/100. */
    private static int oneshotVolume(int prominence) {
        int p = prominence < 0 ? 0 : (prominence > 100 ? 100 : prominence);
        return clampVolume((int) Math.round((double) ONESHOT_VOLUME * p / 100.0));
    }

    private static List<AmbienceAsset> withSemanticKey(List<AmbienceAsset> assets, String key) {
        List<AmbienceAsset> out = new ArrayList<>();
        for (AmbienceAsset a : assets) {
            if (a != null && key != null && key.equals(a.getSemanticKey())) {
                out.add(a);
            }
        }
        return out;
    }

    private static List<AmbienceAsset> ofBundle(List<AmbienceAsset> assets, String bundleId) {
        List<AmbienceAsset> out = new ArrayList<>();
        if (bundleId == null) {
            return out;
        }
        // The project genre is a free-text LLM label (e.g. "Fantasy", "sci-fi"); bundle ids are
        // canonical lowercase (e.g. "fantasy"). Match case-insensitively so the genre tier isn't
        // silently defeated by casing. ("core" is already canonical, so this is a no-op there.)
        String target = bundleId.trim().toLowerCase(Locale.ROOT);
        for (AmbienceAsset a : assets) {
            if (a != null && a.getBundleId() != null
                    && target.equals(a.getBundleId().trim().toLowerCase(Locale.ROOT))) {
                out.add(a);
            }
        }
        return out;
    }

    /**
     * A neutral-mood {@link SceneMood} for a cue, used only to drive the whole-category V-A
     * fallback ({@link #nearestByVa} reads valence/arousal/id). Neutral V-A (0,0) means the
     * fallback picks the category asset nearest the V-A origin, deterministically.
     */
    private static SceneMood neutralMoodFor(SoundCue cue) {
        int level = cue == null ? 1 : cue.intensity;
        return new SceneMood(0.0, 0.0, level, cue == null ? null : cue.key, null, null);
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

    /**
     * One item of a scene's {@code sound_cues} array (Phase 4). Mirrors the model's cue JSON:
     * a genre-neutral {@code key} (from {@link SemanticVocabulary}), a {@code role}
     * ({@code "bed"} or {@code "oneshot"}), a per-source {@code intensity} (1..4, picks the
     * variant), a {@code prominence} (0..100, drives volume + cap ordering), a nullable
     * {@code densityPerMin} (one-shot fire rate) and a {@code distance} hint
     * ({@code far}/{@code mid}/{@code near}).
     */
    public static final class SoundCue {
        private final String key;
        private final String role;
        private final int intensity;
        private final int prominence;
        private final Integer densityPerMin; // one-shots only; null -> default by intensity
        private final String distance;       // far|mid|near (advisory)

        public SoundCue(String key, String role, int intensity, int prominence,
                        Integer densityPerMin, String distance) {
            this.key = key;
            this.role = role;
            this.intensity = intensity;
            this.prominence = prominence;
            this.densityPerMin = densityPerMin;
            this.distance = distance;
        }

        public String getKey() { return key; }
        public String getRole() { return role; }
        public int getIntensity() { return intensity; }
        public int getProminence() { return prominence; }
        public Integer getDensityPerMin() { return densityPerMin; }
        public String getDistance() { return distance; }
    }

    /**
     * The result of {@link #resolveLayers}: the concrete {@link SceneLayerSpec}s to play plus
     * the set of cue keys the user does not yet own (a bundle-upsell signal). {@code layers} is
     * beds-then-one-shots; {@code unownedKeys} is a deterministic (sorted) set so callers can
     * surface a stable upsell list.
     */
    public static final class ResolveResult {
        private final List<SceneLayerSpec> layers;
        private final Set<String> unownedKeys;

        public ResolveResult(List<SceneLayerSpec> layers, Set<String> unownedKeys) {
            this.layers = layers;
            this.unownedKeys = unownedKeys;
        }

        public List<SceneLayerSpec> getLayers() { return layers; }
        public Set<String> getUnownedKeys() { return unownedKeys; }
    }

    /** A validated cue bound to the asset it resolved to (internal to {@link #resolveLayers}). */
    private static final class Resolved {
        private final SoundCue cue;
        private final AmbienceAsset asset;

        private Resolved(SoundCue cue, AmbienceAsset asset) {
            this.cue = cue;
            this.asset = asset;
        }
    }

    /** Gson DTO for a raw {@code sound_cues} item; snake_case fields via {@link SerializedName}. */
    private static final class CueJson {
        String key;
        String role;
        int intensity;
        int prominence;
        @SerializedName("density_per_min")
        Integer densityPerMin;
        String distance;
    }
}
