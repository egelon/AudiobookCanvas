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
     * Name of the marker file, written next to an audiobook's cached per-line clips, that
     * records which {@link VoiceMode} synthesized them. Read/written by
     * {@code CharacterLinesViewModel.ensureClipCacheMatchesVoiceMode} (mode-flip purge) and
     * removed by {@code AudiobookRepository.clearLineClipCache} (user-driven cache clear).
     */
    public static final String CLIP_CACHE_MODE_MARKER = ".voice_mode";

    /**
     * The voices supported by OpenAI's {@code gpt-4o-mini-tts} model, in canonical order.
     * Unmodifiable. {@code marin} and {@code cedar} are OpenAI's newest, highest-quality voices.
     */
    public static final List<String> OPENAI_VOICES = Collections.unmodifiableList(Arrays.asList(
            "alloy", "ash", "ballad", "cedar", "coral", "echo", "fable", "marin",
            "nova", "onyx", "sage", "shimmer", "verse"));

    /**
     * OpenAI voices that read as masculine, in round-robin order. Unmodifiable.
     * Used to auto-assign a gender-appropriate voice to a male character in OpenAI mode.
     * {@code cedar} (OpenAI's recommended high-quality male voice) leads the pool.
     */
    public static final List<String> OPENAI_MALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "cedar", "alloy", "ballad", "echo", "fable", "onyx", "verse"));

    /**
     * OpenAI voices that read as feminine, in round-robin order. Unmodifiable.
     * Used to auto-assign a gender-appropriate voice to a female character in OpenAI mode.
     * {@code marin} (OpenAI's recommended high-quality female voice) leads the pool.
     */
    public static final List<String> OPENAI_FEMALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "marin", "shimmer", "coral", "nova", "sage"));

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
     * Picks an OpenAI voice matching a character's gender, auto-applied when synthesis runs through
     * OpenAI (a BYO API key). Male/female genders round-robin within their respective voice pools
     * ({@link #OPENAI_MALE_VOICES} / {@link #OPENAI_FEMALE_VOICES}) so distinct same-gender
     * characters get distinct voices; any other gender (e.g. {@code "unknown"}, {@code "none"} for
     * the Narrator) round-robins over the full {@link #OPENAI_VOICES} pool.
     *
     * @param gender the character's gender (e.g. {@code "male"}, {@code "female"}; {@code null} ok)
     * @param index  a monotonically increasing counter used to rotate within the pool
     * @return a canonical OpenAI voice name (never {@code null})
     */
    public static String openAiVoiceForGender(String gender, int index)
    {
        String g = (gender == null) ? "" : gender.trim().toLowerCase(java.util.Locale.ROOT);
        List<String> pool;
        if (g.equals("male")) {
            pool = OPENAI_MALE_VOICES;
        } else if (g.equals("female")) {
            pool = OPENAI_FEMALE_VOICES;
        } else {
            pool = OPENAI_VOICES;
        }
        // Math.floorMod keeps the index positive even if the counter ever wraps negative.
        return pool.get(Math.floorMod(index, pool.size()));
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
