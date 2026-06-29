package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.nimbusbg.audiobookcanvas.data.repository.AmbienceManifestParser.AmbienceManifestException;

import org.junit.Test;

import java.util.List;

/**
 * Pure-JVM unit tests for {@link AmbienceManifestParser} (task 12).
 *
 * <p>The parser is the load-bearing licensing guardrail: only CC0 / public-domain
 * audio may ship as bundled raw files, so the parser must surface (reject) any entry
 * whose {@code license} is not CC0/PD, parse well-formed manifests into typed POJOs,
 * and fail loudly (not silently) on malformed JSON.
 */
public class AmbienceManifestParserTest {

    // A small well-formed manifest: one CC0 BED + one CC0 ONESHOT.
    private static final String VALID_JSON =
            "{\n"
            + "  \"assets\": [\n"
            + "    {\n"
            + "      \"effect_key\": \"rain\",\n"
            + "      \"category\": \"BED\",\n"
            + "      \"intensity_level\": 2,\n"
            + "      \"file\": \"ambience/bed/rain_l2.ogg\",\n"
            + "      \"valence\": -0.2,\n"
            + "      \"arousal\": 0.45,\n"
            + "      \"license\": \"CC0-1.0\",\n"
            + "      \"provenance\": \"https://opengameart.org/content/rain-cc0\"\n"
            + "    },\n"
            + "    {\n"
            + "      \"effect_key\": \"combat\",\n"
            + "      \"category\": \"ONESHOT\",\n"
            + "      \"intensity_level\": 4,\n"
            + "      \"file\": \"ambience/oneshot/sword_clash.ogg\",\n"
            + "      \"valence\": -0.1,\n"
            + "      \"arousal\": 0.95,\n"
            + "      \"license\": \"CC0\",\n"
            + "      \"provenance\": \"https://kenney.nl/assets/impact-sounds\"\n"
            + "    }\n"
            + "  ]\n"
            + "}";

    @Test
    public void parse_validManifest_yieldsTypedEntriesWithCorrectFields() {
        List<AmbienceManifestEntry> entries = AmbienceManifestParser.parse(VALID_JSON);

        assertEquals(2, entries.size());

        AmbienceManifestEntry rain = entries.get(0);
        assertEquals("rain", rain.getEffectKey());
        assertEquals("BED", rain.getCategory());
        assertEquals(2, rain.getIntensityLevel());
        assertEquals("ambience/bed/rain_l2.ogg", rain.getFile());
        assertEquals(-0.2, rain.getValence(), 1e-9);
        assertEquals(0.45, rain.getArousal(), 1e-9);
        assertEquals("CC0-1.0", rain.getLicense());
        assertEquals("https://opengameart.org/content/rain-cc0", rain.getProvenance());
        assertTrue(rain.isCc0());

        AmbienceManifestEntry clash = entries.get(1);
        assertEquals("combat", clash.getEffectKey());
        assertEquals("ONESHOT", clash.getCategory());
        assertEquals(4, clash.getIntensityLevel());
        assertTrue(clash.isCc0());
    }

    @Test
    public void parseAndValidate_nonCc0Entry_isRejectedNotShippable() {
        String json =
                "{\n"
                + "  \"assets\": [\n"
                + "    {\n"
                + "      \"effect_key\": \"forest\",\n"
                + "      \"category\": \"BED\",\n"
                + "      \"intensity_level\": 1,\n"
                + "      \"file\": \"ambience/bed/forest_l1.ogg\",\n"
                + "      \"valence\": 0.4,\n"
                + "      \"arousal\": 0.2,\n"
                + "      \"license\": \"CC0-1.0\",\n"
                + "      \"provenance\": \"https://opengameart.org/forest-cc0\"\n"
                + "    },\n"
                + "    {\n"
                + "      \"effect_key\": \"tavern\",\n"
                + "      \"category\": \"BED\",\n"
                + "      \"intensity_level\": 2,\n"
                + "      \"file\": \"ambience/bed/tavern_pixabay.ogg\",\n"
                + "      \"valence\": 0.3,\n"
                + "      \"arousal\": 0.4,\n"
                + "      \"license\": \"Pixabay Content License\",\n"
                + "      \"provenance\": \"https://pixabay.com/sound-effects/tavern\"\n"
                + "    }\n"
                + "  ]\n"
                + "}";

        AmbienceManifestParser.Result result = AmbienceManifestParser.parseAndValidate(json);

        // Only the CC0 entry is shippable; the Pixabay entry is rejected and must NOT
        // be bundled as a raw file.
        assertEquals(1, result.getShippable().size());
        assertEquals("forest", result.getShippable().get(0).getEffectKey());

        assertEquals(1, result.getRejected().size());
        assertEquals("tavern", result.getRejected().get(0).getEffectKey());
        assertFalse(result.getRejected().get(0).isCc0());

        for (AmbienceManifestEntry e : result.getShippable()) {
            assertFalse("Non-CC0 file must never be shippable: " + e.getFile(),
                    e.getFile().contains("pixabay"));
        }
    }

    @Test
    public void isCc0OrPublicDomain_acceptsCc0AndPublicDomainVariants_rejectsOthers() {
        assertTrue(AmbienceManifestParser.isCc0OrPublicDomain("CC0"));
        assertTrue(AmbienceManifestParser.isCc0OrPublicDomain("CC0-1.0"));
        assertTrue(AmbienceManifestParser.isCc0OrPublicDomain("cc0 1.0 universal"));
        assertTrue(AmbienceManifestParser.isCc0OrPublicDomain("Public Domain"));
        assertTrue(AmbienceManifestParser.isCc0OrPublicDomain("PD"));

        assertFalse(AmbienceManifestParser.isCc0OrPublicDomain("Pixabay Content License"));
        assertFalse(AmbienceManifestParser.isCc0OrPublicDomain("CC-BY 4.0"));
        assertFalse(AmbienceManifestParser.isCc0OrPublicDomain("Uppbeat"));
        assertFalse(AmbienceManifestParser.isCc0OrPublicDomain(""));
        assertFalse(AmbienceManifestParser.isCc0OrPublicDomain(null));
    }

    @Test
    public void parse_malformedJson_throwsClearException_notSilentEmptyList() {
        try {
            AmbienceManifestParser.parse("{ this is not valid json ");
            fail("Expected AmbienceManifestException on malformed JSON");
        } catch (AmbienceManifestException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test
    public void parse_missingAssetsArray_throwsClearException() {
        try {
            AmbienceManifestParser.parse("{ \"version\": 1 }");
            fail("Expected AmbienceManifestException when 'assets' is absent");
        } catch (AmbienceManifestException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
