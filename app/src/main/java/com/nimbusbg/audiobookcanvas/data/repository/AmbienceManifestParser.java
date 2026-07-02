package com.nimbusbg.audiobookcanvas.data.repository;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure, {@code Context}-free parser for the bundled ambience manifest (task 12).
 *
 * <p>The manifest ({@code app/src/main/assets/ambience/manifest.json}) describes each
 * bundled soundscape asset. Parsing is kept pure (parse from a {@code String} or
 * {@code InputStream}, no Android dependency) so it can be unit-tested headlessly; the
 * DB seeding ({@link AmbienceLibraryRepository}) is thin glue on top.
 *
 * <p><b>Licensing is load-bearing.</b> The legacy {@link #parseAndValidate(String)}
 * partitions entries into {@link Result#getShippable() shippable} (CC0/PD only) and
 * {@link Result#getRejected() rejected}. The per-bundle {@link #parseBundle(String)}
 * applies the tier-aware gate {@link #isShippableForTier(String, String)}: CC0/PD ships
 * in any tier; ElevenLabs-generated audio ships ONLY pre-baked in {@code FREE_BUILTIN}
 * bundles (ElevenLabs support confirmed free, non-IAP-gated distribution is fine — §9c
 * forbids SELLING the output as files, so IAP bundles reject it); everything else
 * (a Pixabay/Uppbeat/CC-BY clip, …) never ships as a raw file.
 *
 * <p>Malformed JSON, or a manifest missing its {@code assets} array, raises a clear
 * {@link AmbienceManifestException} rather than silently returning an empty list.
 */
public final class AmbienceManifestParser {

    private AmbienceManifestParser() {
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /**
     * Parse a manifest JSON string into ALL its entries (regardless of license).
     *
     * @throws AmbienceManifestException if the JSON is malformed or has no
     *     {@code assets} array.
     */
    public static List<AmbienceManifestEntry> parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new AmbienceManifestException("Manifest is empty/null");
        }
        Manifest manifest;
        try {
            manifest = new Gson().fromJson(json, Manifest.class);
        } catch (JsonParseException ex) {
            throw new AmbienceManifestException("Malformed ambience manifest JSON", ex);
        }
        if (manifest == null || manifest.assets == null) {
            throw new AmbienceManifestException(
                    "Ambience manifest has no 'assets' array");
        }
        List<AmbienceManifestEntry> entries = new ArrayList<>();
        for (AmbienceManifestEntry e : manifest.assets) {
            if (e != null) {
                entries.add(e);
            }
        }
        return entries;
    }

    /** Parse from an {@link InputStream} (UTF-8) — used by the asset loader. */
    public static List<AmbienceManifestEntry> parse(InputStream in) {
        return parse(readAll(in));
    }

    /**
     * Parse and partition entries by license: CC0/PD entries are
     * {@link Result#getShippable() shippable}; all others are
     * {@link Result#getRejected() rejected} (the licensing guardrail).
     */
    public static Result parseAndValidate(String json) {
        List<AmbienceManifestEntry> all = parse(json);
        List<AmbienceManifestEntry> shippable = new ArrayList<>();
        List<AmbienceManifestEntry> rejected = new ArrayList<>();
        for (AmbienceManifestEntry e : all) {
            if (isCc0OrPublicDomain(e.getLicense())) {
                shippable.add(e);
            } else {
                rejected.add(e);
            }
        }
        return new Result(shippable, rejected);
    }

    /** {@code InputStream} overload of {@link #parseAndValidate(String)}. */
    public static Result parseAndValidate(InputStream in) {
        return parseAndValidate(readAll(in));
    }

    /**
     * Parse a per-bundle {@code bundle.json} (Phase 4) into its {@link BundleManifest}
     * header + license-partitioned assets.
     *
     * <p>The bundle manifest wraps the same asset shape as the legacy
     * {@code manifest.json} (each asset an {@link AmbienceManifestEntry}, now carrying a
     * {@code semantic_key}) inside a header object:
     * <pre>{@code
     * { "bundle_id": "core", "display_name": "Core Atmospheres", "genre": "neutral",
     *   "version": 1, "tier": "FREE_BUILTIN", "sku": null, "assets": [ ... ] }
     * }</pre>
     *
     * <p>Assets are partitioned by the tier-aware gate
     * {@link #isShippableForTier(String, String)}: CC0/PD entries are always
     * {@link BundleManifest#getShippable() shippable}; {@code "ElevenLabs-Generated"}
     * entries are shippable iff the bundle's tier is {@code "FREE_BUILTIN"} (pre-baked,
     * not IAP-gated); anything else is {@link BundleManifest#getRejected() rejected}.
     *
     * @throws AmbienceManifestException if the JSON is malformed or has no
     *     {@code assets} array.
     */
    public static BundleManifest parseBundle(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new AmbienceManifestException("Bundle manifest is empty/null");
        }
        BundleDto dto;
        try {
            dto = new Gson().fromJson(json, BundleDto.class);
        } catch (JsonParseException ex) {
            throw new AmbienceManifestException("Malformed ambience bundle manifest JSON", ex);
        }
        if (dto == null || dto.assets == null) {
            throw new AmbienceManifestException(
                    "Ambience bundle manifest has no 'assets' array");
        }
        List<AmbienceManifestEntry> shippable = new ArrayList<>();
        List<AmbienceManifestEntry> rejected = new ArrayList<>();
        for (AmbienceManifestEntry e : dto.assets) {
            if (e == null) {
                continue;
            }
            if (isShippableForTier(e.getLicense(), dto.tier)) {
                shippable.add(e);
            } else {
                rejected.add(e);
            }
        }
        return new BundleManifest(dto.bundleId, dto.displayName, dto.genre, dto.tier,
                dto.sku, dto.version, shippable, rejected);
    }

    /** {@code InputStream} overload of {@link #parseBundle(String)}. */
    public static BundleManifest parseBundle(InputStream in) {
        return parseBundle(readAll(in));
    }

    /**
     * The single licensing guardrail: {@code true} iff {@code license} denotes CC0 or
     * public domain. Matching is case-insensitive and tolerant of common spellings
     * (e.g. {@code "CC0"}, {@code "CC0-1.0"}, {@code "CC0 1.0 Universal"},
     * {@code "Public Domain"}, {@code "PD"}). Everything else — including permissive
     * but attribution/usage-restricted licenses (CC-BY, Pixabay, Uppbeat, …) — is
     * rejected, because those clips may NOT be shipped as raw files.
     */
    public static boolean isCc0OrPublicDomain(String license) {
        if (license == null) {
            return false;
        }
        String l = license.trim().toLowerCase(Locale.ROOT);
        if (l.isEmpty()) {
            return false;
        }
        if (l.equals("pd") || l.equals("cc0")) {
            return true;
        }
        // "cc0-1.0", "cc0 1.0 universal", "creative commons zero", "public domain", …
        return l.startsWith("cc0")
                || l.contains("creative commons zero")
                || l.contains("public domain")
                || l.contains("publicdomain");
    }

    /**
     * True iff {@code license} marks ElevenLabs-generated audio (e.g.
     * {@code "ElevenLabs-Generated"}); case-insensitive prefix match.
     */
    public static boolean isElevenLabsGenerated(String license) {
        return license != null
                && license.trim().toLowerCase(Locale.ROOT).startsWith("elevenlabs");
    }

    /**
     * The per-bundle shipping gate (used by {@link #parseBundle}): may audio under
     * {@code license} ship as a raw bundled file inside a bundle of {@code tier}?
     * <ul>
     *   <li><b>CC0 / public domain</b> — shippable in ANY tier
     *       ({@link #isCc0OrPublicDomain});</li>
     *   <li><b>ElevenLabs-generated</b> — shippable ONLY in {@code "FREE_BUILTIN"}
     *       bundles: ElevenLabs support confirmed that pre-baked, non-IAP-gated
     *       distribution is fine, while §9(c) still forbids SELLING the output as
     *       standalone files — so IAP tiers (and an absent/unknown tier, conservatively)
     *       reject it;</li>
     *   <li><b>everything else</b> (CC-BY, Pixabay, Uppbeat, …) — never shippable
     *       raw, in any tier.</li>
     * </ul>
     */
    public static boolean isShippableForTier(String license, String tier) {
        if (isCc0OrPublicDomain(license)) {
            return true;
        }
        return "FREE_BUILTIN".equals(tier) && isElevenLabsGenerated(license);
    }

    // ------------------------------------------------------------------
    // Helpers / types
    // ------------------------------------------------------------------

    private static String readAll(InputStream in) {
        if (in == null) {
            throw new AmbienceManifestException("Manifest InputStream is null");
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
        } catch (IOException ex) {
            throw new AmbienceManifestException("Failed reading ambience manifest", ex);
        }
        return sb.toString();
    }

    /** Gson DTO for the top-level manifest object. */
    private static final class Manifest {
        @SerializedName("assets")
        List<AmbienceManifestEntry> assets;
    }

    /** Gson DTO for the per-bundle {@code bundle.json} header + assets (Phase 4). */
    private static final class BundleDto {
        @SerializedName("bundle_id")
        String bundleId;
        @SerializedName("display_name")
        String displayName;
        @SerializedName("genre")
        String genre;
        @SerializedName("version")
        int version;
        @SerializedName("tier")
        String tier;
        @SerializedName("sku")
        String sku;
        @SerializedName("assets")
        List<AmbienceManifestEntry> assets;
    }

    /**
     * Outcome of {@link #parseBundle}: the {@code bundle.json} header fields plus its
     * assets partitioned into {@link #getShippable() shippable} vs
     * {@link #getRejected() rejected} by the tier-aware licensing guardrail
     * {@link #isShippableForTier(String, String)}.
     */
    public static final class BundleManifest {
        private final String bundleId;
        private final String displayName;
        private final String genre;
        private final String tier;
        private final String sku;
        private final int version;
        private final List<AmbienceManifestEntry> shippable;
        private final List<AmbienceManifestEntry> rejected;

        BundleManifest(String bundleId, String displayName, String genre, String tier,
                       String sku, int version, List<AmbienceManifestEntry> shippable,
                       List<AmbienceManifestEntry> rejected) {
            this.bundleId = bundleId;
            this.displayName = displayName;
            this.genre = genre;
            this.tier = tier;
            this.sku = sku;
            this.version = version;
            this.shippable = Collections.unmodifiableList(shippable);
            this.rejected = Collections.unmodifiableList(rejected);
        }

        /** {@code bundle_id} — stable identifier for the bundle (e.g. {@code "core"}). */
        public String getBundleId() {
            return bundleId;
        }

        /** {@code display_name} — human-facing bundle name (e.g. {@code "Core Atmospheres"}). */
        public String getDisplayName() {
            return displayName;
        }

        /** {@code genre} — bundle genre tag (e.g. {@code "neutral"}, {@code "fantasy"}). */
        public String getGenre() {
            return genre;
        }

        /** {@code tier} — entitlement tier (e.g. {@code "FREE_BUILTIN"}). */
        public String getTier() {
            return tier;
        }

        /** {@code sku} — store SKU for paid bundles, or {@code null} for built-in ones. */
        public String getSku() {
            return sku;
        }

        /** {@code version} — bundle schema/content version. */
        public int getVersion() {
            return version;
        }

        /** Assets the tier-aware gate allows as raw bundled files. */
        public List<AmbienceManifestEntry> getShippable() {
            return shippable;
        }

        /** Assets dropped — license not shippable for this bundle's tier. */
        public List<AmbienceManifestEntry> getRejected() {
            return rejected;
        }
    }

    /** Outcome of {@link #parseAndValidate}: shippable (CC0/PD) vs rejected entries. */
    public static final class Result {
        private final List<AmbienceManifestEntry> shippable;
        private final List<AmbienceManifestEntry> rejected;

        Result(List<AmbienceManifestEntry> shippable, List<AmbienceManifestEntry> rejected) {
            this.shippable = Collections.unmodifiableList(shippable);
            this.rejected = Collections.unmodifiableList(rejected);
        }

        /** Entries safe to bundle as raw files (CC0/PD only). */
        public List<AmbienceManifestEntry> getShippable() {
            return shippable;
        }

        /** Entries dropped because their license is NOT CC0/PD. */
        public List<AmbienceManifestEntry> getRejected() {
            return rejected;
        }
    }

    /** Raised on a malformed/absent manifest — never swallowed into an empty list. */
    public static final class AmbienceManifestException extends RuntimeException {
        public AmbienceManifestException(String message) {
            super(message);
        }

        public AmbienceManifestException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
