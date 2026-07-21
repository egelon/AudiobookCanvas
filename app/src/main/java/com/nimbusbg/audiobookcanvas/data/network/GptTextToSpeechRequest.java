package com.nimbusbg.audiobookcanvas.data.network;

public class GptTextToSpeechRequest
{
    private String model;
    private String input;
    private String voice;
    private String response_format;
    private float speed;
    // Optional performance direction (emotion/pacing/tone) — supported by gpt-4o-mini-tts,
    // rejected by tts-1/tts-1-hd. Gson omits the field entirely while it is null.
    private String instructions;

    public GptTextToSpeechRequest(String model, String input, String voice, String response_format)
    {
        this.model = model;
        this.input = input;
        this.voice = voice;
        this.response_format = response_format;
        this.speed = 1.0f;
        this.instructions = null;
    }
    
    public String getModel()
    {
        return model;
    }
    
    public void setModel(String model)
    {
        this.model = model;
    }
    
    public String getInput()
    {
        return input;
    }
    
    public void setInput(String input)
    {
        this.input = input;
    }
    
    public String getVoice()
    {
        return voice;
    }
    
    public void setVoice(String voice)
    {
        this.voice = voice;
    }
    
    public String getResponse_format()
    {
        return response_format;
    }
    
    public void setResponse_format(String response_format)
    {
        this.response_format = response_format;
    }
    
    public float getSpeed()
    {
        return speed;
    }

    public void setSpeed(float speed)
    {
        this.speed = speed;
    }

    public String getInstructions()
    {
        return instructions;
    }

    public void setInstructions(String instructions)
    {
        this.instructions = instructions;
    }
}
