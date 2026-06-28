package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.preference.PreferenceManager;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Thin, pure-ish reader for the "Voice" settings (defined in
 * {@code res/xml/root_preferences.xml} and hosted by {@code SettingsFragment}).
 *
 * <p>The keys and defaults here MUST stay in lock-step with that preference screen. This is
 * consumed by the voice-routing flow to decide whether a character line is synthesized on-device
 * or through OpenAI's network TTS, and to validate/select OpenAI voice names.</p>
 */
public final class VoicePreferences {

    /** How a character line should be voiced. */
    public enum VoiceMode {
        /** Synthesize on the device via the Android {@code TextToSpeech} engine. */
        ON_DEVICE,
        /** Synthesize through OpenAI's network TTS endpoint. */
        OPENAI
    }

    /** Preference key for the "use high quality (network) voices" toggle (SwitchPreference). */
    public static final String KEY_USE_HQ = "useHighQualityVoices";

    /** Preference key for the network voice provider (ListPreference). */
    public static final String KEY_PROVIDER = "network_voice_provider";

    /**
     * The voices supported by OpenAI's {@code gpt-4o-mini-tts} model, in canonical order.
     * Unmodifiable.
     */
    public static final List<String> OPENAI_VOICES = Collections.unmodifiableList(Arrays.asList(
            "alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse"));

    private VoicePreferences() {
        // Utility class — not instantiable.
    }

    /**
     * Resolves the active voice mode from preferences.
     *
     * <p>If the {@link #KEY_USE_HQ} toggle is off (default), lines are voiced {@link VoiceMode#ON_DEVICE}.
     * Otherwise they go through the network provider, which is OpenAI-only now, so any non-empty
     * provider resolves to {@link VoiceMode#OPENAI}.</p>
     *
     * @param ctx any context (uses the default shared preferences)
     * @return the resolved {@link VoiceMode}
     */
    public static VoiceMode getVoiceMode(Context ctx) {
        boolean useHq = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean(KEY_USE_HQ, false);
        if (!useHq) {
            return VoiceMode.ON_DEVICE;
        }
        return VoiceMode.OPENAI;
    }

    /**
     * @return the default OpenAI voice name ({@code "alloy"}).
     */
    public static String defaultOpenAiVoice() {
        return "alloy";
    }

    /**
     * @param v a voice name (may be {@code null})
     * @return {@code true} iff {@code v}, trimmed and compared case-insensitively, is one of
     *         {@link #OPENAI_VOICES}
     */
    public static boolean isOpenAiVoice(String v) {
        if (v == null) {
            return false;
        }
        String normalized = v.trim().toLowerCase(java.util.Locale.ROOT);
        for (String voice : OPENAI_VOICES) {
            if (voice.equals(normalized)) {
                return true;
            }
        }
        return false;
    }
}
