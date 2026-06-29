package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.network.ElevenMusicComposeRequest;
import com.nimbusbg.audiobookcanvas.data.network.ElevenSfxRequest;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit tests for the BYO-key ElevenLabs ambience generation (Task 17).
 *
 * <p>Covers the THREE things the task requires to stay pure & testable:
 * (1) {@code buildPrompt} composes a genre+atmosphere+instrumental prompt;
 * (2) the request POJOs serialize to the expected ElevenLabs JSON shape;
 * (3) the dedup decision {@code shouldGenerate(existing, effectKey, level)}.
 * No network is touched here — the HTTP call / file write / DB insert are glue.
 */
public class AmbienceGenerationTest
{
    private final Gson gson = new Gson();

    // ---- (1) buildPrompt --------------------------------------------------

    @Test
    public void buildPrompt_fantasy_isFantasyFlavoredInstrumentalAndCarriesAtmosphere()
    {
        String prompt = AmbienceGenerationRepository.buildPrompt(
                "Fantasy", "a tense duel in a castle hall", "tension", "dread", 3);
        String lower = prompt.toLowerCase();

        // genre carried through
        assertTrue("prompt should mention the genre", lower.contains("fantasy"));
        // both atmosphere words present
        assertTrue("prompt should mention primary atmosphere", lower.contains("tension"));
        assertTrue("prompt should mention secondary atmosphere", lower.contains("dread"));
        // an instrumental / ambience instruction
        assertTrue("prompt should instruct instrumental/ambience",
                lower.contains("instrumental") || lower.contains("ambience"));
        // fantasy input must not bleed into a different genre flavor
        assertFalse("fantasy prompt should not be sci-fi flavored", lower.contains("sci-fi"));
    }

    @Test
    public void buildPrompt_sciFi_isSciFiFlavored()
    {
        String prompt = AmbienceGenerationRepository.buildPrompt(
                "Sci-Fi", "drifting through a derelict space station", "wonder", "calm", 2);
        String lower = prompt.toLowerCase();

        assertTrue("prompt should mention the genre", lower.contains("sci-fi"));
        assertTrue("prompt should mention primary atmosphere", lower.contains("wonder"));
        assertTrue("prompt should instruct instrumental/ambience",
                lower.contains("instrumental") || lower.contains("ambience"));
        assertFalse("sci-fi prompt should not be fantasy flavored", lower.contains("fantasy"));
    }

    @Test
    public void buildPrompt_toleratesNullOrBlankParts()
    {
        // Must not throw and must still produce an instrumental instruction.
        String prompt = AmbienceGenerationRepository.buildPrompt(null, null, "calm", null, 1);
        String lower = prompt.toLowerCase();
        assertTrue(lower.contains("calm"));
        assertTrue(lower.contains("instrumental") || lower.contains("ambience"));
    }

    // ---- (2) request POJO serialization ----------------------------------

    @Test
    public void musicComposeRequest_serializesToExpectedShape()
    {
        ElevenMusicComposeRequest req =
                new ElevenMusicComposeRequest("fantasy instrumental ambience", 30000L);
        String json = gson.toJson(req);

        assertTrue("has model id", json.contains("\"model_id\""));
        assertTrue("has prompt", json.contains("\"prompt\""));
        assertTrue("force_instrumental must be true",
                json.contains("\"force_instrumental\":true"));
        assertTrue("carries music length in ms", json.contains("\"music_length_ms\":30000"));
    }

    @Test
    public void sfxRequest_serializesToExpectedShape()
    {
        ElevenSfxRequest req = new ElevenSfxRequest("rain ambience, no vocals", 10.0);
        String json = gson.toJson(req);

        // The prompt for the SFX endpoint is the "text" field.
        assertTrue("has text/prompt", json.contains("\"text\""));
        assertTrue("carries duration in seconds", json.contains("\"duration_seconds\":10"));
    }

    // ---- (3) dedup decision ----------------------------------------------

    @Test
    public void shouldGenerate_falseWhenMatchingGeneratedAssetExists()
    {
        List<AmbienceAsset> existing = new ArrayList<>(Arrays.asList(
                generated("tension", 3),
                generated("rain", 2)));

        assertFalse("a matching GENERATED asset already exists -> do not regenerate",
                AmbienceGenerationRepository.shouldGenerate(existing, "tension", 3));
    }

    @Test
    public void shouldGenerate_trueWhenNoMatch()
    {
        List<AmbienceAsset> existing = new ArrayList<>(Arrays.asList(
                generated("tension", 3)));

        // different level
        assertTrue(AmbienceGenerationRepository.shouldGenerate(existing, "tension", 4));
        // different effect
        assertTrue(AmbienceGenerationRepository.shouldGenerate(existing, "rain", 3));
        // empty / null catalogs
        assertTrue(AmbienceGenerationRepository.shouldGenerate(new ArrayList<>(), "tension", 3));
        assertTrue(AmbienceGenerationRepository.shouldGenerate(null, "tension", 3));
    }

    @Test
    public void shouldGenerate_trueWhenSameKeyButOnlyBundled()
    {
        // A BUNDLED asset with the same (effect, level) must NOT suppress generation
        // (dedup is over GENERATED-per-project assets only).
        List<AmbienceAsset> existing = new ArrayList<>(Arrays.asList(
                bundled("tension", 3)));

        assertTrue("bundled match should not block generation",
                AmbienceGenerationRepository.shouldGenerate(existing, "tension", 3));
    }

    // ---- helpers ----------------------------------------------------------

    private static AmbienceAsset generated(String effectKey, int level)
    {
        return new AmbienceAsset(7, effectKey, "BED", level,
                "/path/gen.mp3", 0.0, 0.0, "GENERATED", null, "seed=1");
    }

    private static AmbienceAsset bundled(String effectKey, int level)
    {
        return new AmbienceAsset(null, effectKey, "BED", level,
                "assets/ambience/x.ogg", 0.0, 0.0, "BUNDLED", "CC0-1.0", null);
    }
}
