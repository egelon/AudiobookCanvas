package com.nimbusbg.audiobookcanvas.data.listeners;

public interface VoiceNameProvider
{
    /**
     * Resolves a voice name for a freshly-minted character.
     *
     * @param gender the character's gender (e.g. {@code "male"}, {@code "female"},
     *               {@code "unknown"}, {@code "none"}); used to pick a gender-appropriate
     *               voice in OpenAI mode and ignored by the on-device path.
     * @return the voice id/name to persist on the character
     */
    String nextVoiceName(String gender);
}
