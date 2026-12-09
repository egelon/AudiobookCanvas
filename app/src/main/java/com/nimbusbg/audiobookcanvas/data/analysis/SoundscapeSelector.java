package com.nimbusbg.audiobookcanvas.data.analysis;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure cue&nbsp;&rarr;&nbsp;asset resolution (soundscape Phases 4&ndash;5).
 *
 * <p>{@link #parseCues} turns a scene's raw {@code sound_cues} JSON (as emitted by
 * the model) into {@link SoundCue}s; {@link #resolveLayers} resolves those cues
 * into the {@link SceneLayerSpec}s the bake plays, plus the set of cue keys the
 * user does not yet own (an upsell signal).
 *
 * <p><b>Two parts.</b> The selection core
 * ({@link #resolveLayers(List, AssetLookup)}) owns everything that does not depend
 * on where the sounds come from: the vocabulary/role filter, the caps, the bed
 * budget, and the one-shot volume and frequency. Which asset realizes a cue is the
 * {@link AssetLookup}'s decision. {@link #packLookup} is the lookup over the
 * project's OWNED {@link AmbienceAsset} catalog.
 *
 * <p><b>Pack precedence per cue:</b> owned assets realizing the cue's key in the
 * project genre bundle, else the {@link #CORE_BUNDLE}, else any other owned
 * bundle; a key with no owned realization at all falls back to the nearest asset
 * in the whole owned category by V-A (from the neutral origin). <b>Caps:</b> at
 * most {@link #MAX_BEDS} beds and {@link #MAX_ONESHOT_POOLS} one-shots per scene,
 * dropping the lowest-prominence cues first; concurrent bed volumes are
 * normalized onto the {@link #BED_BUS_BUDGET} ambience-bus budget.
 *
 * <p><b>Cue scale:</b> a cue's {@code intensity} and {@code prominence} are whole
 * numbers from 1 to 10, on every analysis path. Pack assets come in intensity
 * levels 1..4, so intensity goes through {@link #packIntensityLevel} before a
 * variant is picked; a one-shot's volume is {@link #ONESHOT_VOLUME} scaled by
 * prominence out of 10 ({@link #oneshotVolume}). Bed volumes are relative
 * prominence shares, so they do not depend on the scale.
 *
 * <p>With the pack lookup the whole path is a <b>pure, total, deterministic</b>
 * function of the {@code (cues, genre, catalog)} triple: it never touches
 * Room/Android, it never throws on malformed input, and ties always break toward
 * the lowest asset id, so identical cues over the same catalog resolve to the same
 * asset ids. The core is as deterministic as the lookup it is given.
 */
public final class SoundscapeSelector {

    // ---- tunables (recorded in the handoff) -------------------------------

    /** One-shots sit a bit higher than the bed. */
    static final int ONESHOT_VOLUME = 25;
    /** One-shot frequency (per minute) = this * pack intensity level (1..4 -> 2,4,6,8). */
    static final int ONESHOT_FREQ_PER_LEVEL = 2;
    /** Top of the cue scale: the analysis emits cue {@code intensity} and {@code prominence} as 1..10. */
    static final int CUE_SCALE_MAX = 10;

    // ---- multi-source resolver tunables (Phase 4) -------------------------

    /**
     * Ambience-bus budget: all concurrent BED layers together must sit at or below
     * this. Split across beds by relative prominence so four beds don't turn to mud
     * (a lone bed takes the whole budget and still sits low in the mix).
     */
    static final int BED_BUS_BUDGET = 15;
    /**
     * At most this many concurrent BED layers per scene (lowest-prominence dropped past it):
     * the place bed, up to two layered beds the text describes (weather, fire, a crowd, a
     * vehicle) and a mood bed (owner decision 2026-12-03, raised from 3).
     */
    static final int MAX_BEDS = 4;
    /**
     * At most this many ONESHOT layers (distinct keys) per scene, lowest-prominence dropped past it; each
     * fires at its text moments (owner decision 2026-12-02, raised from 3).
     */
    static final int MAX_ONESHOT_POOLS = 6;
    /**
     * A one-shot the timing pass looked at and could not pin to a text moment (an empty {@code at}) fires at
     * most this often, at random: sparse, never a pattern (owner decision 2026-12-02). A one-shot it never
     * looked at (no timing: a failed timing pass, a book made before it) keeps the
     * cue's density.
     */
    static final int UNTIMED_ONESHOT_MAX_PER_MIN = 1;
    /** The genre-neutral bundle every project owns; used as the precedence fallback below the project genre. */
    static final String CORE_BUNDLE = "core";
    /** Cue-object {@code role} values (the {@code sound_cues} JSON), matched case-insensitively. */
    static final String CUE_ROLE_BED = "bed";
    static final String CUE_ROLE_ONESHOT = "oneshot";

    static final String ROLE_BED = "BED";
    static final String ROLE_ONESHOT = "ONESHOT";

    /** The asset category a {@code bed} cue asks an {@link AssetLookup} for. */
    public static final String CATEGORY_BED = "BED";
    /** The asset category a {@code oneshot} cue asks an {@link AssetLookup} for. */
    public static final String CATEGORY_ONESHOT = "ONESHOT";

    private static final Type CUE_LIST_TYPE = new TypeToken<List<CueJson>>() {}.getType();

    private SoundscapeSelector() {}

    // ======================================================================
    // Multi-source cue -> asset resolver (Phase 4).
    //
    // Resolves the LLM's explicit per-scene sound_cues[] into layers. The core
    // filters, caps and sets volumes; an AssetLookup picks each cue's asset.
    // The pack lookup uses the project's OWNED asset catalog, with bundle
    // precedence (project genre -> core -> whole-category V-A fallback) and an
    // upsell signal for cues the user does not yet own. Pure, total,
    // deterministic (ties -> lowest asset id).
    // ======================================================================

    /**
     * Picks the asset that realizes one cue. The selection core
     * ({@link #resolveLayers(List, AssetLookup)}) calls it once for every cue that passed
     * the vocabulary and role filter, in cue order.
     *
     * <p>A lookup takes the cue's role from {@code category}, never from {@link SoundCue#getRole()}
     * (the model's own casing and spacing; the core has already normalized it). It must not throw,
     * and it must not add null to {@code unownedOut}.
     */
    public interface AssetLookup {
        /**
         * @param cue        the cue, already validated: its key is in the
         *                   {@link SemanticVocabulary} and its role is {@code bed} or
         *                   {@code oneshot} (in any casing).
         * @param category   {@link #CATEGORY_BED} or {@link #CATEGORY_ONESHOT}, from the cue's role.
         * @param unownedOut the result's upsell set; add the cue key here when the user does
         *                   not own a realization of it. Returning null does not add it.
         * @return the asset to play, or null when there is none. Null drops only this cue.
         */
        @Nullable
        AmbienceAsset find(SoundCue cue, String category, Set<String> unownedOut);
    }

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
        List<CueTiming> timing = new ArrayList<>();
        try {
            raw = new Gson().fromJson(soundCuesJson, CUE_LIST_TYPE);
            if (raw != null) {
                JsonArray items = JsonParser.parseString(soundCuesJson).getAsJsonArray();
                for (JsonElement item : items) {
                    timing.add(item.isJsonObject() ? CueTiming.fromCue(item.getAsJsonObject()) : null);
                }
            }
        } catch (RuntimeException malformed) {
            return out; // never throw — a bad cue array simply yields no cues.
        }
        if (raw == null) {
            return out;
        }
        for (int i = 0; i < raw.size(); i++) {
            CueJson c = raw.get(i);
            if (c == null) {
                continue;
            }
            out.add(new SoundCue(c.key, c.role, c.intensity, c.prominence, c.densityPerMin, c.distance,
                    i < timing.size() ? timing.get(i) : null));
        }
        return out;
    }

    /**
     * Resolve a scene's {@code cues} against the project's {@code ownedCatalog} into the
     * concrete {@link SceneLayerSpec}s to play, plus the set of cue keys the user does not
     * yet own (an upsell signal). This is the selection core
     * ({@link #resolveLayers(List, AssetLookup)}) over {@link #packLookup}: see the first for
     * the filter, caps and volumes, and the second for which owned asset a cue gets.
     *
     * @return beds first (in cue order, post-cap) then one-shots; never null.
     */
    public static ResolveResult resolveLayers(List<SoundCue> cues, String genre,
                                              List<AmbienceAsset> ownedCatalog) {
        return resolveLayers(cues, packLookup(genre, ownedCatalog));
    }

    /**
     * The lookup over the project's OWNED pack catalog. The candidate assets for a cue are
     * the owned assets of the cue's category whose {@code semantic_key} equals the cue key.
     *
     * <p><b>Precedence</b> among candidates: assets from the project {@code genre} bundle,
     * else assets from the {@code core} bundle, else &mdash; when the key has no owned
     * realization at all &mdash; a fallback to the nearest asset in the WHOLE owned category
     * by V-A (neutral cue mood), with the cue key recorded as unowned
     * ({@link ResolveResult#getUnownedKeys()}). Within the chosen candidate list the
     * intensity variant nearest the cue's pack level ({@link #packIntensityLevel} of
     * {@code cue.intensity}) is picked ({@link #nearestIntensityVariant}).
     *
     * @param ownedCatalog the owned assets; null is read as an empty catalog.
     */
    public static AssetLookup packLookup(String genre, List<AmbienceAsset> ownedCatalog) {
        final List<AmbienceAsset> catalog =
                ownedCatalog == null ? new ArrayList<>() : ownedCatalog;
        return (cue, category, unownedOut) ->
                resolveOne(cue, category, genre, catalog, unownedOut);
    }

    /**
     * The selection core: resolve a scene's {@code cues} into the concrete
     * {@link SceneLayerSpec}s to play, asking {@code lookup} for each cue's asset.
     *
     * <p><b>Per cue (in order):</b> a cue is SKIPPED when its {@code key} is not in the
     * controlled {@link SemanticVocabulary} (review-note validation) or its {@code role} is
     * neither {@code bed} nor {@code oneshot}. Otherwise the cue's category is
     * {@link #CATEGORY_BED} for role {@code bed} and {@link #CATEGORY_ONESHOT} for role
     * {@code oneshot}, and {@code lookup} is asked for the asset. A null answer drops only
     * that cue. A cue with a {@link SemanticVocabulary#BODY_KEYS} key (a character's own body or
     * voice sound) is skipped on every path: the voice engines perform those.
     *
     * <p><b>Caps:</b> at most {@link #MAX_BEDS} beds and {@link #MAX_ONESHOT_POOLS} one-shots;
     * the lowest-{@code prominence} cues beyond a cap are dropped (ties keep the lowest asset
     * id), except that the scene's overall bed (its first {@link SemanticVocabulary#isSettingKey}
     * bed) is always kept, first. <b>Volume:</b> concurrent BED prominences are normalized so
     * their volumes sum to at most {@link #BED_BUS_BUDGET}; one-shots use {@link #ONESHOT_VOLUME}
     * scaled by prominence out of 10. One-shot frequency comes from {@code cue.densityPerMin},
     * defaulting to {@link #oneshotFrequencyFor(int)} when null; at most
     * {@link #UNTIMED_ONESHOT_MAX_PER_MIN} for a one-shot the timing pass found no moment for. Each layer
     * carries its cue's {@link CueTiming} (null = untimed).
     *
     * @param lookup picks each cue's asset; a null lookup resolves nothing.
     * @return beds first (in cue order, post-cap) then one-shots, plus whatever keys the
     *         lookup recorded as unowned; never null.
     */
    public static ResolveResult resolveLayers(List<SoundCue> cues, AssetLookup lookup) {
        List<SceneLayerSpec> layers = new ArrayList<>();
        // Deterministic, sorted upsell set (order independent of catalog/cue insertion).
        Set<String> unowned = new TreeSet<>();
        if (cues == null || cues.isEmpty() || lookup == null) {
            return new ResolveResult(layers, unowned);
        }

        // Resolve each valid cue to an asset, keeping the cue alongside for volume/cap math.
        List<Resolved> beds = new ArrayList<>();
        List<Resolved> oneshots = new ArrayList<>();
        for (SoundCue cue : cues) {
            if (cue == null || cue.key == null || !SemanticVocabulary.contains(cue.key)) {
                continue; // review-note validation: unknown keys are dropped.
            }
            if (SemanticVocabulary.BODY_KEYS.contains(cue.key)) {
                continue; // a character's own body / voice sound is the voice engine's, never an effect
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

            AmbienceAsset asset = lookup.find(cue, category, unowned);
            if (asset == null) {
                continue; // the lookup has nothing for this cue -> nothing to play.
            }
            Resolved r = new Resolved(cue, asset);
            if (category.equals(CATEGORY_BED)) {
                beds.add(r);
            } else {
                oneshots.add(r);
            }
        }

        // Caps: keep the highest-prominence cues, drop the rest (ties -> lowest asset id). The
        // scene's OVERALL bed (its first setting-key bed, the place itself) is always kept: a
        // layered bed may start late, and without it the scene would be silent until then.
        Resolved overall = null;
        for (Resolved r : beds) {
            if (SemanticVocabulary.isSettingKey(r.cue.key)) {
                overall = r;
                break;
            }
        }
        if (overall != null && beds.size() > MAX_BEDS) {
            List<Resolved> others = new ArrayList<>(beds);
            others.remove(overall);
            List<Resolved> kept = new ArrayList<>();
            kept.add(overall);
            kept.addAll(applyCap(others, MAX_BEDS - 1));
            beds = kept;
        } else {
            beds = applyCap(beds, MAX_BEDS);
        }
        oneshots = applyCap(oneshots, MAX_ONESHOT_POOLS);

        // Beds: normalize concurrent prominences onto the ambience-bus budget.
        int bedProminenceSum = 0;
        for (Resolved r : beds) {
            bedProminenceSum += Math.max(0, r.cue.prominence);
        }
        int bedCount = beds.size();
        int[] bedVolumes = new int[bedCount];
        int bedVolumeSum = 0;
        for (int i = 0; i < bedCount; i++) {
            bedVolumes[i] = bedVolume(beds.get(i).cue.prominence, bedProminenceSum, bedCount);
            bedVolumeSum += bedVolumes[i];
        }
        // Each share is rounded on its own, so the rounded shares can pass the budget (4.5 + 4 +
        // 3.5 + 3 -> 16). Take the excess back one unit at a time from the bed that rounding
        // raised the most (ties: the later bed). A set that fits keeps its volumes unchanged.
        while (bedVolumeSum > BED_BUS_BUDGET && bedProminenceSum > 0) {
            int pick = -1;
            double most = -Double.MAX_VALUE;
            for (int i = 0; i < bedCount; i++) {
                double exact = (double) BED_BUS_BUDGET * Math.max(0, beds.get(i).cue.prominence)
                        / bedProminenceSum;
                double raised = bedVolumes[i] - exact;
                if (bedVolumes[i] > 0 && raised >= most) {
                    most = raised;
                    pick = i;
                }
            }
            if (pick < 0) {
                break;
            }
            bedVolumes[pick]--;
            bedVolumeSum--;
        }
        for (int i = 0; i < bedCount; i++) {
            layers.add(new SceneLayerSpec(beds.get(i).asset.getId(), ROLE_BED, bedVolumes[i], null,
                    beds.get(i).cue.timing));
        }

        // One-shots: prominence-scaled volume; density from the cue (default by intensity). A one-shot
        // the timing pass looked at and could not pin to a text moment (an EMPTY 'at') fires sparsely;
        // one it was never asked about (no timing: a failed pass, an older book) keeps it.
        for (Resolved r : oneshots) {
            Integer freq = r.cue.densityPerMin != null
                    ? Math.max(0, r.cue.densityPerMin)
                    : oneshotFrequencyFor(r.cue.intensity);
            if (r.cue.timing != null && r.cue.timing.isAtGiven() && r.cue.timing.getAt().isEmpty()) {
                freq = Math.min(freq, UNTIMED_ONESHOT_MAX_PER_MIN);
            }
            layers.add(new SceneLayerSpec(
                    r.asset.getId(), ROLE_ONESHOT, oneshotVolume(r.cue.prominence), freq, r.cue.timing));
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
            // Cue intensity is 1..10; pack variants are levels 1..4.
            int level = packIntensityLevel(cue.intensity);
            List<AmbienceAsset> genreCandidates = ofBundle(withKey, genre);
            if (!genreCandidates.isEmpty()) {
                return nearestIntensityVariant(genreCandidates, level);
            }
            List<AmbienceAsset> coreCandidates = ofBundle(withKey, CORE_BUNDLE);
            if (!coreCandidates.isEmpty()) {
                return nearestIntensityVariant(coreCandidates, level);
            }
            // Owned under some other bundle: still an owned realization of the key.
            return nearestIntensityVariant(withKey, level);
        }
        // No owned realization of this key -> upsell signal, whether or not the owned
        // category has anything to fall back to.
        unowned.add(cue.key);
        if (categoryAssets.isEmpty()) {
            return null; // nothing of this category owned at all -> no layer, just the upsell.
        }
        // The cue fallback deliberately queries the neutral V-A origin (deterministic).
        return nearestByVa(0.0, 0.0, categoryAssets);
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

    /**
     * A one-shot's volume: {@link #ONESHOT_VOLUME} scaled by {@code prominence} out of 10
     * (the cue scale). Prominence is clamped into 0..10 first, so 10 or more is the full
     * one-shot volume and 1 is still audible.
     */
    static int oneshotVolume(int prominence) {
        int p = prominence < 0 ? 0 : (prominence > CUE_SCALE_MAX ? CUE_SCALE_MAX : prominence);
        return clampVolume((int) Math.round((double) ONESHOT_VOLUME * p / CUE_SCALE_MAX));
    }

    /**
     * The pack intensity level (1..4, the bundled assets' {@code intensity_level}) for a cue
     * intensity on the 1..10 cue scale: 1&ndash;2 &rarr; 1, 3&ndash;5 &rarr; 2, 6&ndash;8 &rarr; 3,
     * 9&ndash;10 &rarr; 4. Out-of-range input is clamped (below 1 &rarr; 1, above 10 &rarr; 4).
     */
    static int packIntensityLevel(int cueIntensity) {
        if (cueIntensity <= 2) {
            return 1;
        }
        if (cueIntensity <= 5) {
            return 2;
        }
        if (cueIntensity <= 8) {
            return 3;
        }
        return 4;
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

    // ---- one-shots --------------------------------------------------------

    /** Default one-shot fire rate (per minute) for a cue intensity on the 1..10 cue scale. */
    static int oneshotFrequencyFor(int cueIntensity) {
        return ONESHOT_FREQ_PER_LEVEL * packIntensityLevel(cueIntensity);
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

    /** Nearest to {@code (valence, arousal)} in squared-Euclidean V-A; ties broken by lowest asset id. */
    private static AmbienceAsset nearestByVa(double valence, double arousal,
                                             List<AmbienceAsset> assets) {
        AmbienceAsset best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (AmbienceAsset a : assets) {
            double dv = valence - a.getValence();
            double da = arousal - a.getArousal();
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

    private static int clampVolume(int v) {
        return v < 0 ? 0 : (v > 100 ? 100 : v);
    }

    // ======================================================================
    // Value types (plain POJOs — no Android/Room).
    // ======================================================================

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
        @Nullable private final CueTiming timing;     // where it is heard; null = untimed

        public SceneLayerSpec(int assetId, String role, int volume,
                              Integer oneshotFrequencyPerMin) {
            this(assetId, role, volume, oneshotFrequencyPerMin, null);
        }

        public SceneLayerSpec(int assetId, String role, int volume,
                              Integer oneshotFrequencyPerMin, @Nullable CueTiming timing) {
            this.assetId = assetId;
            this.role = role;
            this.volume = volume;
            this.oneshotFrequencyPerMin = oneshotFrequencyPerMin;
            this.timing = timing;
        }

        public int getAssetId() { return assetId; }
        public String getRole() { return role; }
        public int getVolume() { return volume; }
        public Integer getOneshotFrequencyPerMin() { return oneshotFrequencyPerMin; }
        @Nullable public CueTiming getTiming() { return timing; }
    }

    /**
     * One item of a scene's {@code sound_cues} array (Phase 4). Mirrors the model's cue JSON:
     * a genre-neutral {@code key} (from {@link SemanticVocabulary}), a {@code role}
     * ({@code "bed"} or {@code "oneshot"}), a per-source {@code intensity} (1..10, picks the
     * variant via {@link #packIntensityLevel}), a {@code prominence} (1..10, drives volume +
     * cap ordering), a nullable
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
        @Nullable private final CueTiming timing; // where in the text it is heard; null = untimed

        public SoundCue(String key, String role, int intensity, int prominence,
                        Integer densityPerMin, String distance) {
            this(key, role, intensity, prominence, densityPerMin, distance, null);
        }

        public SoundCue(String key, String role, int intensity, int prominence,
                        Integer densityPerMin, String distance, @Nullable CueTiming timing) {
            this.key = key;
            this.role = role;
            this.intensity = intensity;
            this.prominence = prominence;
            this.densityPerMin = densityPerMin;
            this.distance = distance;
            this.timing = timing;
        }

        public String getKey() { return key; }
        public String getRole() { return role; }
        public int getIntensity() { return intensity; }
        public int getProminence() { return prominence; }
        public Integer getDensityPerMin() { return densityPerMin; }
        public String getDistance() { return distance; }
        @Nullable public CueTiming getTiming() { return timing; }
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
