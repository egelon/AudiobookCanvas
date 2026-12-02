package com.nimbusbg.audiobookcanvas.data.network;

import androidx.annotation.Nullable;

/**
 * Body of {@code POST https://api.elevenlabs.io/v1/sound-generation} (sound effects). The key is in
 * the {@code xi-api-key} header and the output format in the query, so neither is in the body.
 * Field names are the wire names (Gson serializes them verbatim and leaves out a null field).
 *
 * <ul>
 *   <li>{@code model_id} is set explicitly ({@code eleven_text_to_sound_v3}).</li>
 *   <li>{@code duration_seconds}: a bed asks for the API maximum, 30 s; a one-shot sends none, so
 *       the API picks its length.</li>
 *   <li>No {@code loop}: the app makes its own loop out of a bed (owner decision; the flag is
 *       documented for {@code eleven_text_to_sound_v2} only).</li>
 * </ul>
 */
public class ElevenLabsSoundRequest {
    private final String text;
    private final String model_id;
    @Nullable
    private final Double duration_seconds;

    public ElevenLabsSoundRequest(String text, String modelId, @Nullable Double durationSeconds) {
        this.text = text;
        this.model_id = modelId;
        this.duration_seconds = durationSeconds;
    }

    public String getText() {
        return text;
    }

    public String getModelId() {
        return model_id;
    }

    @Nullable
    public Double getDurationSeconds() {
        return duration_seconds;
    }
}
