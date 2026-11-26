package com.nimbusbg.audiobookcanvas.data.network;

public class GptCharacterLine
{
    String reasoning;
    String line;
    String character;
    String surface_form;
    String canonical_name;
    boolean is_new_entity;
    double confidence;
    // Short performance direction for dialogue lines (emotion/pacing/tone), fed to the
    // TTS 'instructions' field; empty for narration/neutral lines. Null on legacy responses.
    String emotion;
    // Closed-vocabulary delivery mood (PerformanceTags.MOODS) or "" for narration; null on legacy responses.
    String mood;
    // The line verbatim with optional voice-acting markup, or "" for narration; null on legacy responses.
    String performance;

    public String getReasoning()
    {
        return reasoning;
    }

    public void setReasoning(String reasoning)
    {
        this.reasoning = reasoning;
    }

    public String getLine()
    {
        return line;
    }

    public void setLine(String line)
    {
        this.line = line;
    }

    public String getCharacter()
    {
        return character;
    }

    public void setCharacter(String character)
    {
        this.character = character;
    }

    public String getSurface_form()
    {
        return surface_form;
    }

    public void setSurface_form(String surface_form)
    {
        this.surface_form = surface_form;
    }

    public String getCanonical_name()
    {
        return canonical_name;
    }

    public void setCanonical_name(String canonical_name)
    {
        this.canonical_name = canonical_name;
    }

    public boolean getIs_new_entity()
    {
        return is_new_entity;
    }

    public void setIs_new_entity(boolean is_new_entity)
    {
        this.is_new_entity = is_new_entity;
    }

    public double getConfidence()
    {
        return confidence;
    }

    public void setConfidence(double confidence)
    {
        this.confidence = confidence;
    }

    public String getEmotion()
    {
        return emotion;
    }

    public void setEmotion(String emotion)
    {
        this.emotion = emotion;
    }

    public String getMood()
    {
        return mood;
    }

    public void setMood(String mood)
    {
        this.mood = mood;
    }

    public String getPerformance()
    {
        return performance;
    }

    public void setPerformance(String performance)
    {
        this.performance = performance;
    }

    public GptCharacterLine(String line, String character)
    {
        this.line = line;
        this.character = character;
    }
}
