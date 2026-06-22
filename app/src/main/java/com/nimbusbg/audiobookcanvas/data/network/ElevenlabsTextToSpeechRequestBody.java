package com.nimbusbg.audiobookcanvas.data.network;

public class ElevenlabsTextToSpeechRequestBody
{
    String text;
    String model_id;
    String language_code;
    ElevenlabsVoicesSettings voice_settings;
    int seed;
    
    public ElevenlabsTextToSpeechRequestBody(String text, ElevenlabsVoicesSettings voice_settings)
    {
        this.text = text;
        this.voice_settings = voice_settings;
    }
    
    public String getText()
    {
        return text;
    }
    
    public void setText(String text)
    {
        this.text = text;
    }
    
    public String getModel_id()
    {
        return model_id;
    }
    
    public void setModel_id(String model_id)
    {
        this.model_id = model_id;
    }
    
    public String getLanguage_code()
    {
        return language_code;
    }
    
    public void setLanguage_code(String language_code)
    {
        this.language_code = language_code;
    }
    
    public ElevenlabsVoicesSettings getVoice_settings()
    {
        return voice_settings;
    }
    
    public void setVoice_settings(ElevenlabsVoicesSettings voice_settings)
    {
        this.voice_settings = voice_settings;
    }
    
    public int getSeed()
    {
        return seed;
    }
    
    public void setSeed(int seed)
    {
        this.seed = seed;
    }
}
