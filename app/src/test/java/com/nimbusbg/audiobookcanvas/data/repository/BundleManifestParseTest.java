package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.nimbusbg.audiobookcanvas.data.repository.AmbienceManifestParser.AmbienceManifestException;
import com.nimbusbg.audiobookcanvas.data.repository.AmbienceManifestParser.BundleManifest;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Pure-JVM unit tests for {@link AmbienceManifestParser#parseBundle} — the per-bundle
 * {@code bundle.json} format (Phase 4).
 *
 * <p>Pins the TIER-AWARE licensing guardrail
 * ({@link AmbienceManifestParser#isShippableForTier}): CC0/PD ships in any tier;
 * ElevenLabs-generated audio ships ONLY pre-baked in {@code FREE_BUILTIN} bundles
 * (per ElevenLabs support — §9c forbids selling it, so IAP bundles reject it); other
 * licenses never ship raw. Licenses are never relabeled. Malformed / absent
 * {@code assets} must fail loudly with {@link AmbienceManifestException}.
 */
public class BundleManifestParseTest {

    // Two assets — one ElevenLabs-generated BED, one CC0 ONESHOT — under a given tier.
    private static String bundleJson(String tier, String sku) {
        return "{\n"
                + "  \"bundle_id\": \"core\",\n"
                + "  \"display_name\": \"Core Atmospheres\",\n"
                + "  \"genre\": \"neutral\",\n"
                + "  \"version\": 1,\n"
                + "  \"tier\": \"" + tier + "\",\n"
                + "  \"sku\": " + (sku == null ? "null" : "\"" + sku + "\"") + ",\n"
                + "  \"assets\": [\n"
                + "    {\n"
                + "      \"semantic_key\": \"rain\",\n"
                + "      \"category\": \"BED\",\n"
                + "      \"intensity_level\": 1,\n"
                + "      \"file\": \"bed/rain_light.mp3\",\n"
                + "      \"valence\": -0.05,\n"
                + "      \"arousal\": 0.25,\n"
                + "      \"license\": \"ElevenLabs-Generated\",\n"
                + "      \"provenance\": \"ElevenLabs eleven_text_to_sound_v2 | prompt: gentle rain\"\n"
                + "    },\n"
                + "    {\n"
                + "      \"semantic_key\": \"thunder\",\n"
                + "      \"category\": \"ONESHOT\",\n"
                + "      \"intensity_level\": 4,\n"
                + "      \"file\": \"oneshot/thunder_close.mp3\",\n"
                + "      \"valence\": -0.4,\n"
                + "      \"arousal\": 0.85,\n"
                + "      \"license\": \"CC0-1.0\",\n"
                + "      \"provenance\": \"https://opengameart.org/thunder-cc0\"\n"
                + "    }\n"
                + "  ]\n"
                + "}";
    }

    private static final String FREE_BUILTIN_JSON = bundleJson("FREE_BUILTIN", null);
    private static final String IAP_JSON = bundleJson("IAP", "bundle_core_iap");

    @Test
    public void parseBundle_validBundle_parsesHeaderAndAssetsWithSemanticKey() {
        BundleManifest bundle = AmbienceManifestParser.parseBundle(FREE_BUILTIN_JSON);

        // Header fields.
        assertNotNull(bundle);
        assertEquals("core", bundle.getBundleId());
        assertEquals("Core Atmospheres", bundle.getDisplayName());
        assertEquals("neutral", bundle.getGenre());
        assertEquals("FREE_BUILTIN", bundle.getTier());
        assertNull("sku is JSON null for a built-in bundle", bundle.getSku());
        assertEquals(1, bundle.getVersion());

        // FREE_BUILTIN: BOTH assets shippable (CC0 always; ElevenLabs pre-baked free).
        assertEquals(2, bundle.getShippable().size());
        assertEquals(0, bundle.getRejected().size());

        // semantic_key + fields populated, manifest order preserved.
        AmbienceManifestEntry rain = bundle.getShippable().get(0);
        assertEquals("rain", rain.getSemanticKey());
        assertEquals("BED", rain.getCategory());
        assertEquals(1, rain.getIntensityLevel());
        assertEquals("bed/rain_light.mp3", rain.getFile());
        assertEquals(-0.05, rain.getValence(), 1e-9);
        assertEquals(0.25, rain.getArousal(), 1e-9);

        AmbienceManifestEntry thunder = bundle.getShippable().get(1);
        assertEquals("thunder", thunder.getSemanticKey());
        assertEquals("ONESHOT", thunder.getCategory());
    }

    @Test
    public void parseBundle_freeBuiltinTier_elevenLabsShippable_trueLicenseKept() {
        BundleManifest bundle = AmbienceManifestParser.parseBundle(FREE_BUILTIN_JSON);

        assertEquals(2, bundle.getShippable().size());
        AmbienceManifestEntry rain = bundle.getShippable().get(0);
        // Shippable via the tier allowance — but the license is NEVER relabeled.
        assertEquals("ElevenLabs-Generated", rain.getLicense());
        assertFalse(rain.isCc0());
    }

    @Test
    public void parseBundle_iapTier_elevenLabsRejected_cc0StillShippable() {
        BundleManifest bundle = AmbienceManifestParser.parseBundle(IAP_JSON);

        assertEquals("IAP", bundle.getTier());
        assertEquals("bundle_core_iap", bundle.getSku());

        // Sold bundles must stay CC0/commissioned (§9c: no selling ElevenLabs output
        // as standalone files).
        assertEquals(1, bundle.getShippable().size());
        assertEquals("thunder", bundle.getShippable().get(0).getSemanticKey());
        assertTrue(bundle.getShippable().get(0).isCc0());

        assertEquals(1, bundle.getRejected().size());
        AmbienceManifestEntry rejected = bundle.getRejected().get(0);
        assertEquals("rain", rejected.getSemanticKey());
        assertEquals("ElevenLabs-Generated", rejected.getLicense());

        for (AmbienceManifestEntry e : bundle.getShippable()) {
            assertTrue("IAP shippable asset must be CC0/PD: " + e.getFile(), e.isCc0());
        }
    }

    @Test
    public void isShippableForTier_gateMatrix() {
        // CC0/PD: any tier.
        assertTrue(AmbienceManifestParser.isShippableForTier("CC0-1.0", "FREE_BUILTIN"));
        assertTrue(AmbienceManifestParser.isShippableForTier("Public Domain", "IAP"));
        assertTrue(AmbienceManifestParser.isShippableForTier("CC0", null));

        // ElevenLabs-generated: FREE_BUILTIN only; unknown/absent tier is conservative.
        assertTrue(AmbienceManifestParser.isShippableForTier(
                "ElevenLabs-Generated", "FREE_BUILTIN"));
        assertFalse(AmbienceManifestParser.isShippableForTier(
                "ElevenLabs-Generated", "IAP"));
        assertFalse(AmbienceManifestParser.isShippableForTier(
                "ElevenLabs-Generated", null));
        assertFalse(AmbienceManifestParser.isShippableForTier(
                "ElevenLabs-Generated", "SOMETHING_ELSE"));

        // Attribution/usage-restricted licenses: never raw, in any tier.
        assertFalse(AmbienceManifestParser.isShippableForTier(
                "Pixabay Content License", "FREE_BUILTIN"));
        assertFalse(AmbienceManifestParser.isShippableForTier("CC-BY 4.0", "FREE_BUILTIN"));
        assertFalse(AmbienceManifestParser.isShippableForTier(null, "FREE_BUILTIN"));
    }

    @Test
    public void parseBundle_inputStreamOverload_matchesStringOverload() {
        InputStream in = new ByteArrayInputStream(
                FREE_BUILTIN_JSON.getBytes(StandardCharsets.UTF_8));
        BundleManifest bundle = AmbienceManifestParser.parseBundle(in);

        assertEquals("core", bundle.getBundleId());
        assertEquals(2, bundle.getShippable().size());
        assertEquals(0, bundle.getRejected().size());
        assertEquals("rain", bundle.getShippable().get(0).getSemanticKey());
    }

    @Test
    public void parseBundle_malformedJson_throwsClearException_notSilentEmptyBundle() {
        try {
            AmbienceManifestParser.parseBundle("{ \"bundle_id\": \"core\", not valid ");
            fail("Expected AmbienceManifestException on malformed bundle JSON");
        } catch (AmbienceManifestException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test
    public void parseBundle_missingAssetsArray_throwsClearException() {
        try {
            AmbienceManifestParser.parseBundle(
                    "{ \"bundle_id\": \"core\", \"version\": 1 }");
            fail("Expected AmbienceManifestException when 'assets' is absent");
        } catch (AmbienceManifestException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test
    public void parseBundle_emptyOrNull_throwsClearException() {
        try {
            AmbienceManifestParser.parseBundle("   ");
            fail("Expected AmbienceManifestException on empty bundle JSON");
        } catch (AmbienceManifestException expected) {
            assertNotNull(expected.getMessage());
        }
        try {
            AmbienceManifestParser.parseBundle((String) null);
            fail("Expected AmbienceManifestException on null bundle JSON");
        } catch (AmbienceManifestException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
