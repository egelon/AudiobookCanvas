package com.nimbusbg.audiobookcanvas.util;

import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The voice catalog + language mapping for the on-device Supertonic 3 engine
 * ({@link VoicePreferences.VoiceMode#LOCAL_NEURAL}). Pure — JVM-tested.
 *
 * <p>Voice ids are engine-prefixed ({@code st3:F1}…{@code st3:M5}) so they can never be
 * mistaken for an OpenAI or Android voice stored in the same {@code StoryCharacter.voice}
 * column. The speaker id (sid) order follows sherpa-onnx's {@code voice.bin}, built from
 * the sorted preset files: F1–F5 = sid 0–4, M1–M5 = sid 5–9.</p>
 */
public final class SupertonicVoices
{
    public static final String PREFIX = "st3:";

    public static final List<String> FEMALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "st3:F1", "st3:F2", "st3:F3", "st3:F4", "st3:F5"));

    public static final List<String> MALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "st3:M1", "st3:M2", "st3:M3", "st3:M4", "st3:M5"));

    /** All voices in sid order (index == sid). */
    public static final List<String> ALL_VOICES = Collections.unmodifiableList(Arrays.asList(
            "st3:F1", "st3:F2", "st3:F3", "st3:F4", "st3:F5",
            "st3:M1", "st3:M2", "st3:M3", "st3:M4", "st3:M5"));

    /** M5 is the vendor's "warm, soft-spoken ... natural storytelling quality" voice. */
    public static final String NARRATOR_VOICE = "st3:M5";

    /** The 31 ISO-639-1 codes Supertonic 3 accepts as its {@code lang} input. */
    private static final Set<String> LANGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi",
            "hr", "hu", "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv",
            "tr", "uk", "vi")));

    private SupertonicVoices()
    {
    }

    public static boolean isSupertonicVoice(@Nullable String voice)
    {
        return voice != null && ALL_VOICES.contains(voice.trim());
    }

    /** @return the engine speaker id for a catalog voice, or -1 if it isn't one. */
    public static int sidFor(@Nullable String voice)
    {
        return voice == null ? -1 : ALL_VOICES.indexOf(voice.trim());
    }

    /** {@code "st3:F2"} → {@code "Female 2"}. Unknown ids are returned unchanged. */
    public static String displayName(String voice)
    {
        if (!isSupertonicVoice(voice))
        {
            return voice;
        }
        String id = voice.trim().substring(PREFIX.length());
        return (id.charAt(0) == 'F' ? "Female " : "Male ") + id.substring(1);
    }

    /**
     * Round-robin voice for a character's gender, mirroring
     * {@link VoicePreferences#openAiVoiceForGender}: male/female rotate within their pool,
     * anything else (unknown, the Narrator's "none") over all ten.
     */
    public static String voiceForGender(@Nullable String gender, int index)
    {
        List<String> pool = poolFor(gender);
        return pool.get(Math.floorMod(index, pool.size()));
    }

    /**
     * A stable voice for a character that has no Supertonic voice stored yet (e.g. it was
     * assigned an OpenAI/Android voice before the engine switch): same name → same voice on
     * every run, so clip keys stay warm. The Narrator gets {@link #NARRATOR_VOICE}.
     */
    public static String defaultVoiceFor(@Nullable String characterName, @Nullable String gender,
                                         boolean isNarrator)
    {
        if (isNarrator)
        {
            return NARRATOR_VOICE;
        }
        String name = characterName == null ? "" : characterName.trim();
        return voiceForGender(gender, name.hashCode());
    }

    /**
     * Maps the app's language code ({@code bg_BG}, {@code en_US}, {@code en-GB}, {@code en})
     * to Supertonic's {@code lang} input, or {@code null} when the language isn't supported.
     */
    @Nullable
    public static String langFor(@Nullable String appLang)
    {
        if (appLang == null)
        {
            return null;
        }
        String code = appLang.trim().toLowerCase(Locale.ROOT);
        int cut = indexOfSeparator(code);
        if (cut >= 0)
        {
            code = code.substring(0, cut);
        }
        return LANGS.contains(code) ? code : null;
    }

    private static int indexOfSeparator(String code)
    {
        int underscore = code.indexOf('_');
        int dash = code.indexOf('-');
        if (underscore < 0)
        {
            return dash;
        }
        return dash < 0 ? underscore : Math.min(underscore, dash);
    }

    private static List<String> poolFor(@Nullable String gender)
    {
        String g = gender == null ? "" : gender.trim().toLowerCase(Locale.ROOT);
        if (g.equals("male"))
        {
            return MALE_VOICES;
        }
        if (g.equals("female"))
        {
            return FEMALE_VOICES;
        }
        return ALL_VOICES;
    }
}
