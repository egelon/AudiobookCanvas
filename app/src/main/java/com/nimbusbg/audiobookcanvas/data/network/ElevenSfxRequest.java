package com.nimbusbg.audiobookcanvas.data.network;

/**
 * Request body for ElevenLabs prompt-driven sound effects / ambience generation.
 *
 * <p>Endpoint (BYO-key, Task 17): {@code POST /v1/sound-generation}. The prompt is
 * sent as {@code text}; {@code duration_seconds} sizes the clip; {@code prompt_influence}
 * controls how literally the prompt is followed. Field names match the JSON wire
 * format (Gson serializes them verbatim).
 *
 * <p><b>RE-VERIFY before shipping:</b> endpoint path, field names, pricing and terms
 * (snapshot mid-2026; ~$0.12/min). BYO-key only — the user's own ElevenLabs account
 * holds the commercial license.
 */
public class ElevenSfxRequest
{
    private String text;
    private double duration_seconds;
    private double prompt_influence;

    public ElevenSfxRequest(String text, double durationSeconds)
    {
        this.text = text;
        this.duration_seconds = durationSeconds;
        this.prompt_influence = 0.3;
    }

    public String getText()
    {
        return text;
    }

    public void setText(String text)
    {
        this.text = text;
    }

    public double getDuration_seconds()
    {
        return duration_seconds;
    }

    public void setDuration_seconds(double duration_seconds)
    {
        this.duration_seconds = duration_seconds;
    }

    public double getPrompt_influence()
    {
        return prompt_influence;
    }

    public void setPrompt_influence(double prompt_influence)
    {
        this.prompt_influence = prompt_influence;
    }
}
