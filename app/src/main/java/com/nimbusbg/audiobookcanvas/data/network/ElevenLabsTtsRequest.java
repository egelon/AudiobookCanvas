package com.nimbusbg.audiobookcanvas.data.network;

import androidx.annotation.Nullable;

/**
 * Body of {@code POST https://api.elevenlabs.io/v1/text-to-speech/{voice_id}}. The voice id is in
 * the path and the key in the {@code xi-api-key} header, so neither is in the body. Field names
 * are the wire names (Gson serializes them verbatim).
 */
public class ElevenLabsTtsRequest {
    private final String text;
    private final String model_id;
    @Nullable
    private final String language_code;

    public ElevenLabsTtsRequest(String text, String modelId, @Nullable String languageCode) {
        this.text = text;
        this.model_id = modelId;
        this.language_code = languageCode;
    }

    public String getText() {
        return text;
    }

    public String getModelId() {
        return model_id;
    }

    @Nullable
    public String getLanguageCode() {
        return language_code;
    }
}
