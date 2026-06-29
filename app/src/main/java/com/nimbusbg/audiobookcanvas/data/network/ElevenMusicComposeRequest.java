package com.nimbusbg.audiobookcanvas.data.network;

/**
 * Request body for ElevenLabs prompt-driven instrumental music composition.
 *
 * <p>Endpoint (BYO-key, Task 17): {@code POST /v1/music/compose}. The prompt drives
 * the composition; {@code music_length_ms} sets the length; {@code force_instrumental}
 * is forced to {@code true} so the bed never contains vocals/speech under narration.
 * Field names match the JSON wire format (Gson serializes them verbatim).
 *
 * <p><b>RE-VERIFY before shipping:</b> endpoint path, model id, field names, pricing
 * and terms (snapshot mid-2026; ~$0.15/min). BYO-key only — the user's own ElevenLabs
 * account holds the commercial license. Do NOT route this to Suno/Udio/MusicGen/AIVA.
 */
public class ElevenMusicComposeRequest
{
    private String model_id;
    private String prompt;
    private long music_length_ms;
    private boolean force_instrumental;

    public ElevenMusicComposeRequest(String prompt, long musicLengthMs)
    {
        this.model_id = "music_v1";
        this.prompt = prompt;
        this.music_length_ms = musicLengthMs;
        this.force_instrumental = true;
    }

    public String getModel_id()
    {
        return model_id;
    }

    public void setModel_id(String model_id)
    {
        this.model_id = model_id;
    }

    public String getPrompt()
    {
        return prompt;
    }

    public void setPrompt(String prompt)
    {
        this.prompt = prompt;
    }

    public long getMusic_length_ms()
    {
        return music_length_ms;
    }

    public void setMusic_length_ms(long music_length_ms)
    {
        this.music_length_ms = music_length_ms;
    }

    public boolean isForce_instrumental()
    {
        return force_instrumental;
    }

    public void setForce_instrumental(boolean force_instrumental)
    {
        this.force_instrumental = force_instrumental;
    }
}
