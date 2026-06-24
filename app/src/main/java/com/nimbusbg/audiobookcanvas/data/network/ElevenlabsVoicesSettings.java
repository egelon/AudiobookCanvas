package com.nimbusbg.audiobookcanvas.data.network;

public class ElevenlabsVoicesSettings
{
    float stability;
    float similarity_boost;
    int style;
    boolean use_speaker_bost;
    
    public ElevenlabsVoicesSettings(float stability, float similarity_boost)
    {
        this.stability = stability;
        this.similarity_boost = similarity_boost;
    }
    
    public float getStability()
    {
        return stability;
    }
    
    public void setStability(float stability)
    {
        this.stability = stability;
    }
    
    public float getSimilarity_boost()
    {
        return similarity_boost;
    }
    
    public void setSimilarity_boost(float similarity_boost)
    {
        this.similarity_boost = similarity_boost;
    }
    
    public int getStyle()
    {
        return style;
    }
    
    public void setStyle(int style)
    {
        this.style = style;
    }
    
    public boolean isUse_speaker_bost()
    {
        return use_speaker_bost;
    }
    
    public void setUse_speaker_bost(boolean use_speaker_bost)
    {
        this.use_speaker_bost = use_speaker_bost;
    }
}
