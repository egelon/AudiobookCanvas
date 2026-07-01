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
 * <p>Mirrors the guardrail contract of {@link AmbienceManifestParserTest}: the bundle
 * header must parse, {@code semantic_key} must populate on each asset, and the CC0
 * licensing gate must still route non-CC0 assets to {@link BundleManifest#getRejected()
 * rejected} (never {@link BundleManifest#getShippable() shippable}). Malformed / absent
 * {@code assets} must fail loudly with {@link AmbienceManifestException}.
 */
public class BundleManifestParseTest {

    // A well-formed bundle.json header + two assets: one non-CC0 (ElevenLabs, must be
    // rejected) BED, one CC0 (must be shippable) ONESHOT — both carrying semantic_key.
    private static final String VALID_BUNDLE_JSON =
            "{\n"
            + "  \"bundle_id\": \"core\",\n"
            + "  \"display_name\": \"Core Atmospheres\",\n"
            + "  \"genre\": \"neutral\",\n"
            + "  \"version\": 1,\n"
            + "  \"tier\": \"FREE_BUILTIN\",\n"
            + "  \"sku\": null,\n"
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

    @Test
    public void parseBundle_validBundle_parsesHeaderAndAssetsWithSemanticKey() {
        BundleManifest bundle = AmbienceManifestParser.parseBundle(VALID_BUNDLE_JSON);

        // Header fields.
        assertNotNull(bundle);
        assertEquals("core", bundle.getBundleId());
        assertEquals("Core Atmospheres", bundle.getDisplayName());
        assertEquals("neutral", bundle.getGenre());
        assertEquals("FREE_BUILTIN", bundle.getTier());
        assertNull("sku is JSON null for a built-in bundle", bundle.getSku());
        assertEquals(1, bundle.getVersion());

        // Two assets total, partitioned 1 shippable (CC0) + 1 rejected (ElevenLabs).
        assertEquals(1, bundle.getShippable().size());
        assertEquals(1, bundle.getRejected().size());

        // semantic_key populated on both partitions.
        AmbienceManifestEntry rejected = bundle.getRejected().get(0);
        assertEquals("rain", rejected.getSemanticKey());
        assertEquals("BED", rejected.getCategory());
        assertEquals(1, rejected.getIntensityLevel());
        assertEquals("bed/rain_light.mp3", rejected.getFile());
        assertEquals(-0.05, rejected.getValence(), 1e-9);
        assertEquals(0.25, rejected.getArousal(), 1e-9);

        AmbienceManifestEntry shippable = bundle.getShippable().get(0);
        assertEquals("thunder", shippable.getSemanticKey());
        assertEquals("ONESHOT", shippable.getCategory());
    }

    @Test
    public void parseBundle_nonCc0LicenseIsRejected_cc0IsShippable() {
        BundleManifest bundle = AmbienceManifestParser.parseBundle(VALID_BUNDLE_JSON);

        // The CC0 asset is the only shippable one.
        assertEquals(1, bundle.getShippable().size());
        AmbienceManifestEntry shippable = bundle.getShippable().get(0);
        assertEquals("thunder", shippable.getSemanticKey());
        assertEquals("CC0-1.0", shippable.getLicense());
        assertTrue(shippable.isCc0());

        // The ElevenLabs-Generated asset lands in rejected and must NOT be shippable.
        assertEquals(1, bundle.getRejected().size());
        AmbienceManifestEntry rejected = bundle.getRejected().get(0);
        assertEquals("rain", rejected.getSemanticKey());
        assertEquals("ElevenLabs-Generated", rejected.getLicense());
        assertFalse(rejected.isCc0());

        // Guardrail: nothing generated by ElevenLabs may ever be shippable.
        for (AmbienceManifestEntry e : bundle.getShippable()) {
            assertTrue("Shippable asset must be CC0/PD: " + e.getFile(), e.isCc0());
            assertFalse("ElevenLabs asset must never be shippable: " + e.getFile(),
                    "ElevenLabs-Generated".equals(e.getLicense()));
        }
    }

    @Test
    public void parseBundle_inputStreamOverload_matchesStringOverload() {
        InputStream in = new ByteArrayInputStream(
                VALID_BUNDLE_JSON.getBytes(StandardCharsets.UTF_8));
        BundleManifest bundle = AmbienceManifestParser.parseBundle(in);

        assertEquals("core", bundle.getBundleId());
        assertEquals(1, bundle.getShippable().size());
        assertEquals(1, bundle.getRejected().size());
        assertEquals("thunder", bundle.getShippable().get(0).getSemanticKey());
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
