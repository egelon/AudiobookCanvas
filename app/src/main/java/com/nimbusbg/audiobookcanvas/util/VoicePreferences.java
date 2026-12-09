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
 * consumed by the voice-routing flow to decide whether a character line is synthesized by the
 * Android engine, the on-device Supertonic or KittenTTS model, or OpenAI's network TTS, and to validate/select
 * OpenAI voice names.</p>
 */
public final class VoicePreferences {

    /** How a character line should be voiced. */
    public enum VoiceMode {
        /** Synthesize on the device via the Android {@code TextToSpeech} engine. */
        ON_DEVICE,
        /** Synthesize through OpenAI's network TTS endpoint. */
        OPENAI,
        /** Synthesize on the device with the downloaded Supertonic 3 neural model (sherpa-onnx). */
        LOCAL_NEURAL,
        /** Synthesize on the device with the downloaded KittenTTS 2 expressive model (English only). */
        KITTEN,
        /** Synthesize through Soniox's cloud TTS on the user's own key (premium; never falls back). */
        SONIOX,
        /** Synthesize through ElevenLabs' cloud TTS on the user's own key (premium; never falls back). */
        ELEVENLABS,
        /**
         * Synthesize on the device with the downloaded Bulgarian model, bgmtts2 ({@code :bgtts}). NEVER
         * chosen or stored in Settings ({@link #resolveMode} never returns it): it is what an on-device
         * MODEL choice ({@link #LOCAL_NEURAL} or {@link #KITTEN}) means for Bulgarian speech while the
         * switch {@link VoicePreferences#KEY_BG_DEDICATED_MODEL} is on and that model is installed
         * ({@link VoicePreferences#forSpeech}).
         */
        BG_NEURAL
    }

    /** Preference key for the "Voice engine" choice (ListPreference: system / local_neural / kitten / openai / soniox / elevenlabs). */
    public static final String KEY_VOICE_ENGINE = "voice_engine";

    public static final String ENGINE_SYSTEM = "system";
    public static final String ENGINE_LOCAL_NEURAL = "local_neural";
    public static final String ENGINE_OPENAI = "openai";
    public static final String ENGINE_KITTEN = "kitten";
    public static final String ENGINE_SONIOX = "soniox";
    public static final String ENGINE_ELEVENLABS = "elevenlabs";

    /**
     * Preference key of the switch "Use a dedicated Bulgarian voice model" (Settings → Voice, shown
     * only for the on-device model engines). Off by default: the Bulgarian model ({@link VoiceMode#BG_NEURAL})
     * reads Bulgarian speech ONLY while this is on AND its model is downloaded.
     */
    public static final String KEY_BG_DEDICATED_MODEL = "bg_dedicated_voice_model";
    /** Default of {@link #KEY_BG_DEDICATED_MODEL}; MUST match the XML default. */
    public static final boolean DEFAULT_BG_DEDICATED_MODEL = false;

    /**
     * LEGACY preference key of the old "use high quality (network) voices" switch, replaced by
     * {@link #KEY_VOICE_ENGINE}. Still read as the fallback while {@code voice_engine} is unset,
     * so an existing "on" keeps meaning OpenAI.
     */
    public static final String KEY_USE_HQ = "useHighQualityVoices";

    /**
     * Name of the OBSOLETE marker file that used to sit next to an audiobook's cached per-line
     * clips and record which {@link VoiceMode} synthesized them. Nothing writes it any more
     * (the clip key carries the mode); every clip sweep removes a left-over one
     * ({@code LineClipSweeper}: a scene job's, a project delete's and the user's cache clear).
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
     * Resolves the active voice mode from preferences (see {@link #resolveMode}).
     *
     * @param ctx any context (uses the default shared preferences)
     * @return the resolved {@link VoiceMode}
     */
    public static VoiceMode getVoiceMode(Context ctx) {
        android.content.SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        return resolveMode(prefs.getString(KEY_VOICE_ENGINE, null), prefs.getBoolean(KEY_USE_HQ, false));
    }

    /**
     * Pure mode resolution. An explicit {@link #KEY_VOICE_ENGINE} value wins; while it is unset
     * (or unrecognised) the legacy HQ switch decides: on → OpenAI, off → the Android engine.
     */
    public static VoiceMode resolveMode(String engine, boolean legacyHq) {
        if (ENGINE_LOCAL_NEURAL.equals(engine)) {
            return VoiceMode.LOCAL_NEURAL;
        }
        if (ENGINE_KITTEN.equals(engine)) {
            return VoiceMode.KITTEN;
        }
        if (ENGINE_OPENAI.equals(engine)) {
            return VoiceMode.OPENAI;
        }
        if (ENGINE_SONIOX.equals(engine)) {
            return VoiceMode.SONIOX;
        }
        if (ENGINE_ELEVENLABS.equals(engine)) {
            return VoiceMode.ELEVENLABS;
        }
        if (ENGINE_SYSTEM.equals(engine)) {
            return VoiceMode.ON_DEVICE;
        }
        return legacyHq ? VoiceMode.OPENAI : VoiceMode.ON_DEVICE;
    }

    /** The {@link #KEY_VOICE_ENGINE} value that selects {@code mode} ({@code BG_NEURAL} is never stored: "system"). */
    public static String engineValueFor(VoiceMode mode) {
        switch (mode) {
            case LOCAL_NEURAL:
                return ENGINE_LOCAL_NEURAL;
            case KITTEN:
                return ENGINE_KITTEN;
            case OPENAI:
                return ENGINE_OPENAI;
            case SONIOX:
                return ENGINE_SONIOX;
            case ELEVENLABS:
                return ENGINE_ELEVENLABS;
            default:
                return ENGINE_SYSTEM;
        }
    }

    /** The stored switch "Use a dedicated Bulgarian voice model" ({@link #KEY_BG_DEDICATED_MODEL}). */
    public static boolean isBgModelEnabled(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(KEY_BG_DEDICATED_MODEL, DEFAULT_BG_DEDICATED_MODEL);
    }

    /**
     * Pure: true when Bulgarian speech under {@code preferred} goes to the Bulgarian model (if it is
     * ready): the switch is on ({@code bgEnabled}), the choice is an on-device MODEL engine
     * ({@link VoiceMode#LOCAL_NEURAL}, {@link VoiceMode#KITTEN}) and the speech is Bulgarian.
     * Callers with a Context pass {@link #isBgModelEnabled}; this is THE rule, never re-derive it.
     */
    public static boolean prefersBulgarianModel(VoiceMode preferred, String speechLang, boolean bgEnabled) {
        return bgEnabled
                && (preferred == VoiceMode.LOCAL_NEURAL || preferred == VoiceMode.KITTEN)
                && BgTtsVoices.supportsLanguage(speechLang);
    }

    /** {@link #prefersBulgarianModel(VoiceMode, String, boolean)} with the stored switch. */
    public static boolean prefersBulgarianModel(Context context, VoiceMode preferred, String speechLang) {
        return prefersBulgarianModel(preferred, speechLang, isBgModelEnabled(context));
    }

    /**
     * Pure: the engine whose voices a book in {@code speechLang} is spoken with, before any fallback
     * for a missing model: {@link VoiceMode#BG_NEURAL} when {@code bgReady} (the caller found
     * {@link #prefersBulgarianModel} true AND the Bulgarian model installed), else {@code preferred}. The voice picker and the
     * automatic voice assignment ask it; the scene job's own rule is
     * {@code SceneAudioOrchestrator.resolveEffectiveMode}, which agrees.
     */
    public static VoiceMode forSpeech(VoiceMode preferred, String speechLang, boolean bgReady) {
        return bgReady && prefersBulgarianModel(preferred, speechLang, true) ? VoiceMode.BG_NEURAL : preferred;
    }

    /**
     * True for the cloud engines that run on the user's own premium key (Soniox, ElevenLabs): a
     * failure there fails the scene, it never falls back to another engine.
     */
    public static boolean isPremium(VoiceMode mode) {
        return mode == VoiceMode.SONIOX || mode == VoiceMode.ELEVENLABS;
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
