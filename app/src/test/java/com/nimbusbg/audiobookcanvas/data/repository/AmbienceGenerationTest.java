package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.network.ElevenMusicComposeRequest;
import com.nimbusbg.audiobookcanvas.data.network.ElevenSfxRequest;

import org.junit.Test;

/**
 * Pure-JVM tests of the two early ElevenLabs request POJOs (Task 17): they serialize to the
 * expected JSON shape. The repository they were written for is gone; the scene-sound source that
 * replaced it is {@link ElevenLabsSoundRepository} (tested in {@code ElevenLabsSoundRepositoryTest}).
 */
public class AmbienceGenerationTest
{
    private final Gson gson = new Gson();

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
}
