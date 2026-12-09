package com.nimbusbg.audiobookcanvas.util;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The voice catalog of the on-device Bulgarian engine, bgmtts2
 * ({@link VoicePreferences.VoiceMode#BG_NEURAL}). Pure, JVM-tested.
 *
 * <p>Voice ids are engine-prefixed ({@code bg2:woman}), so they can never be mistaken for another
 * engine's voice in the same {@code StoryCharacter.voice} column. The bare name ({@link #voiceName})
 * is one of the model's five voices ({@code BgTtsEngine.VOICES}); only catalog ids reach the engine.</p>
 */
public final class BgTtsVoices
{
    public static final String PREFIX = "bg2:";

    public static final List<String> FEMALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "bg2:woman", "bg2:woman2", "bg2:woman3"));

    public static final List<String> MALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "bg2:man", "bg2:man2"));

    /** The Narrator's default: the model's own default voice. */
    public static final String NARRATOR_VOICE = "bg2:woman";

    /** Every voice, in the model's order (woman, man, woman2, man2, woman3): the picker's list. */
    public static final List<String> ALL_VOICES = Collections.unmodifiableList(Arrays.asList(
            "bg2:woman", "bg2:man", "bg2:woman2", "bg2:man2", "bg2:woman3"));

    /** Female then male: the pool for an unknown gender. */
    private static final List<String> CHARACTER_VOICES;

    static
    {
        List<String> all = new ArrayList<>(FEMALE_VOICES);
        all.addAll(MALE_VOICES);
        CHARACTER_VOICES = Collections.unmodifiableList(all);
    }

    private BgTtsVoices()
    {
    }

    public static boolean isBgVoice(@Nullable String voice)
    {
        return voice != null && ALL_VOICES.contains(voice.trim());
    }

    /** {@code "bg2:woman2"} → {@code "woman2"} (the model's voice name). Non-prefixed input is returned trimmed. */
    public static String voiceName(String voice)
    {
        String v = voice.trim();
        return v.startsWith(PREFIX) ? v.substring(PREFIX.length()) : v;
    }

    /** {@code "bg2:woman2"} → {@code "Woman 2"}. Unknown ids are returned unchanged. */
    public static String displayName(String voice)
    {
        if (!isBgVoice(voice))
        {
            return voice;
        }
        String name = voiceName(voice);
        boolean female = name.startsWith("woman");
        String number = name.substring(female ? "woman".length() : "man".length());
        return (female ? "Woman " : "Man ") + (number.isEmpty() ? "1" : number);
    }

    /** Round-robin voice for a character's gender, as the other catalogs do. */
    public static String voiceForGender(@Nullable String gender, int index)
    {
        List<String> pool = poolFor(gender);
        return pool.get(Math.floorMod(index, pool.size()));
    }

    /**
     * A stable voice for a character that has no Bulgarian voice stored: same name → same voice on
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

    /** True iff the app language code ({@code bg_BG}, {@code bg-BG}, {@code bg}) is Bulgarian. */
    public static boolean supportsLanguage(@Nullable String appLang)
    {
        return "bg".equals(SupertonicVoices.langFor(appLang));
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
        return CHARACTER_VOICES;
    }
}
