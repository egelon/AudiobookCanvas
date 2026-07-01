package com.nimbusbg.audiobookcanvas.data.repository;

import com.google.gson.annotations.SerializedName;

/**
 * One parsed entry from the bundled ambience manifest
 * ({@code app/src/main/assets/ambience/manifest.json}). This is the pure POJO the
 * {@link AmbienceManifestParser} produces; the loader maps each shippable (CC0) entry
 * to an {@link com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset} row.
 *
 * <p>Fields mirror the manifest JSON (snake_case via {@link SerializedName}):
 * <ul>
 *   <li>{@code effect_key} — selection key; consistent with the on-device setting
 *       dictionary (task 09: {@code fireplace, rain, tavern, forest, combat, ocean,
 *       wind, city}) and the {@link com.nimbusbg.audiobookcanvas.util.MoodVocabulary}
 *       families (task 06: {@code calm, tender, wonder, triumph, tension, dread, fear,
 *       grief, mundane, action}).</li>
 *   <li>{@code category} — {@code "BED" | "ONESHOT" | "MUSIC"}.</li>
 *   <li>{@code intensity_level} — 1..4 (matches {@code MoodVocabulary.levelCount()}).</li>
 *   <li>{@code file} — path under {@code assets/ambience/...} (or a {@code raw} ref).</li>
 *   <li>{@code valence}/{@code arousal} — V-A coordinates for nearest-mood matching.</li>
 *   <li>{@code license} — MUST be CC0/public-domain to ship; see {@link #isCc0()}.</li>
 *   <li>{@code provenance} — source URL (Kenney / OpenGameArt-CC0 / PD).</li>
 * </ul>
 */
public class AmbienceManifestEntry {

    @SerializedName("effect_key")
    private String effectKey;

    /**
     * {@code semantic_key} — the per-bundle {@code bundle.json} (Phase 4) selection key,
     * the successor to {@code effect_key}. Optional in the constructor; populated by Gson
     * from a bundle manifest and via {@link #setSemanticKey(String)}.
     */
    @SerializedName("semantic_key")
    private String semanticKey;

    @SerializedName("category")
    private String category;

    @SerializedName("intensity_level")
    private int intensityLevel;

    @SerializedName("file")
    private String file;

    @SerializedName("valence")
    private double valence;

    @SerializedName("arousal")
    private double arousal;

    @SerializedName("license")
    private String license;

    @SerializedName("provenance")
    private String provenance;

    public AmbienceManifestEntry() {
        // Gson / tests.
    }

    public AmbienceManifestEntry(String effectKey, String category, int intensityLevel,
                                 String file, double valence, double arousal,
                                 String license, String provenance) {
        this.effectKey = effectKey;
        this.category = category;
        this.intensityLevel = intensityLevel;
        this.file = file;
        this.valence = valence;
        this.arousal = arousal;
        this.license = license;
        this.provenance = provenance;
    }

    public String getEffectKey() {
        return effectKey;
    }

    /**
     * @return the {@code semantic_key} from a per-bundle {@code bundle.json} (Phase 4),
     *     or {@code null} for legacy {@code manifest.json} entries that use
     *     {@link #getEffectKey() effect_key} instead.
     */
    public String getSemanticKey() {
        return semanticKey;
    }

    /** Set the {@code semantic_key} (optional; not part of the 8-arg constructor). */
    public void setSemanticKey(String semanticKey) {
        this.semanticKey = semanticKey;
    }

    public String getCategory() {
        return category;
    }

    public int getIntensityLevel() {
        return intensityLevel;
    }

    public String getFile() {
        return file;
    }

    public double getValence() {
        return valence;
    }

    public double getArousal() {
        return arousal;
    }

    public String getLicense() {
        return license;
    }

    public String getProvenance() {
        return provenance;
    }

    /**
     * @return {@code true} iff this entry's {@code license} is CC0 / public-domain and
     *     may therefore ship as a bundled raw file. Delegates to the single guardrail
     *     in {@link AmbienceManifestParser#isCc0OrPublicDomain(String)}.
     */
    public boolean isCc0() {
        return AmbienceManifestParser.isCc0OrPublicDomain(license);
    }
}
