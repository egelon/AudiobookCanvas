package com.nimbusbg.audiobookcanvas.data.network;

import androidx.annotation.Nullable;

/**
 * Body of {@code POST https://tts-rt.soniox.com/tts}. Field names are the wire names (Gson
 * serializes them verbatim; a null field is left out); the key goes in the Authorization header,
 * never in the body.
 */
public class SonioxTtsRequest {
    private final String model;
    @Nullable
    private final String language;
    private final String voice;
    private final String audio_format;
    @Nullable
    private final Integer sample_rate;
    private final String text;

    public SonioxTtsRequest(String model, @Nullable String language, String voice, String audioFormat,
                            @Nullable Integer sampleRate, String text) {
        this.model = model;
        this.language = language;
        this.voice = voice;
        this.audio_format = audioFormat;
        this.sample_rate = sampleRate;
        this.text = text;
    }

    public String getModel() {
        return model;
    }

    @Nullable
    public String getLanguage() {
        return language;
    }

    public String getVoice() {
        return voice;
    }

    public String getAudioFormat() {
        return audio_format;
    }

    @Nullable
    public Integer getSampleRate() {
        return sample_rate;
    }

    public String getText() {
        return text;
    }
}
