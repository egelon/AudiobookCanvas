package com.nimbusbg.audiobookcanvas.util;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The voice catalog for the Soniox cloud engine ({@link VoicePreferences.VoiceMode#SONIOX}).
 * Pure — JVM-tested.
 *
 * <p>Voice ids are engine-prefixed ({@code snx:Maya}) so they can never be mistaken for another
 * engine's voice stored in the same {@code StoryCharacter.voice} column. The bare name
 * ({@link #voiceName}) is what the Soniox request carries, so ONLY catalog names may ever reach
 * it. The names are voices of the official {@code tts-models} list without a strong regional
 * accent.</p>
 */
public final class SonioxVoices
{
    public static final String PREFIX = "snx:";

    public static final List<String> FEMALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "snx:Maya", "snx:Nina", "snx:Emma", "snx:Claire", "snx:Grace", "snx:Mina"));

    public static final List<String> MALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "snx:Daniel", "snx:Noah", "snx:Jack", "snx:Adrian", "snx:Owen", "snx:Kenji"));

    public static final String NARRATOR_VOICE = "snx:Daniel";

    /** Every character voice (female then male) — the pool for an unknown gender. */
    public static final List<String> CHARACTER_VOICES;

    /** The whole catalog: character voices + the narrator voice (already one of them). */
    public static final List<String> ALL_VOICES;

    static
    {
        List<String> chars = new ArrayList<>(FEMALE_VOICES);
        chars.addAll(MALE_VOICES);
        CHARACTER_VOICES = Collections.unmodifiableList(chars);
        List<String> all = new ArrayList<>(chars);
        if (!all.contains(NARRATOR_VOICE))
        {
            all.add(NARRATOR_VOICE);
        }
        ALL_VOICES = Collections.unmodifiableList(all);
    }

    private SonioxVoices()
    {
    }

    public static boolean isSonioxVoice(@Nullable String voice)
    {
        return voice != null && ALL_VOICES.contains(voice.trim());
    }

    /** {@code "snx:Maya"} → {@code "Maya"}. Non-prefixed input is returned trimmed. */
    public static String voiceName(String voice)
    {
        String v = voice.trim();
        return v.startsWith(PREFIX) ? v.substring(PREFIX.length()) : v;
    }

    /** {@code "snx:Maya"} → {@code "Maya"}. Unknown ids are returned unchanged. */
    public static String displayName(String voice)
    {
        return isSonioxVoice(voice) ? voiceName(voice) : voice;
    }

    /**
     * Round-robin voice for a character's gender: male/female rotate within their pool,
     * anything else (unknown, the Narrator's "none") over all character voices.
     */
    public static String voiceForGender(@Nullable String gender, int index)
    {
        List<String> pool = poolFor(gender);
        return pool.get(Math.floorMod(index, pool.size()));
    }

    /**
     * A stable voice for a character that has no Soniox voice stored yet: same name → same
     * voice on every run, so clip keys stay warm. The Narrator gets {@link #NARRATOR_VOICE}.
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
