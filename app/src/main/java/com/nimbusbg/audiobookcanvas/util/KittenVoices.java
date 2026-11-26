package com.nimbusbg.audiobookcanvas.util;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The voice catalog for the on-device KittenTTS 2 engine
 * ({@link VoicePreferences.VoiceMode#KITTEN}). Pure — JVM-tested.
 *
 * <p>Voice ids are engine-prefixed ({@code kit:Bella}) so they can never be mistaken for a
 * Supertonic, OpenAI or Android voice stored in the same {@code StoryCharacter.voice} column.
 * The bare name ({@link #voiceName}) is a {@code voices/<name>.json} file in the model folder,
 * so ONLY catalog names may ever reach the engine. Kitten v1 speaks English books only.</p>
 */
public final class KittenVoices
{
    public static final String PREFIX = "kit:";

    public static final List<String> FEMALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "kit:Kiki", "kit:Bella", "kit:Claire", "kit:Diana",
            "kit:Eleanor", "kit:Grace", "kit:Iris", "kit:Luna"));

    public static final List<String> MALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "kit:Bruno", "kit:Alfred", "kit:Dante", "kit:Elliot",
            "kit:Frank", "kit:Hugo", "kit:Marcus", "kit:Victor"));

    /** Upstream's dedicated long-form narration voice. */
    public static final String NARRATOR_VOICE = "kit:AudiobookNarratorFemale";

    /** Every character voice (female then male) — the pool for an unknown gender. */
    public static final List<String> CHARACTER_VOICES;

    /** The whole catalog: character voices + the narrator voice. */
    public static final List<String> ALL_VOICES;

    static
    {
        List<String> chars = new ArrayList<>(FEMALE_VOICES);
        chars.addAll(MALE_VOICES);
        CHARACTER_VOICES = Collections.unmodifiableList(chars);
        List<String> all = new ArrayList<>(chars);
        all.add(NARRATOR_VOICE);
        ALL_VOICES = Collections.unmodifiableList(all);
    }

    private KittenVoices()
    {
    }

    public static boolean isKittenVoice(@Nullable String voice)
    {
        return voice != null && ALL_VOICES.contains(voice.trim());
    }

    /** {@code "kit:Bella"} → {@code "Bella"} (the voice file name). Non-prefixed input is returned trimmed. */
    public static String voiceName(String voice)
    {
        String v = voice.trim();
        return v.startsWith(PREFIX) ? v.substring(PREFIX.length()) : v;
    }

    /** {@code "kit:Bella"} → {@code "Bella"}. Unknown ids are returned unchanged. */
    public static String displayName(String voice)
    {
        return isKittenVoice(voice) ? voiceName(voice) : voice;
    }

    /**
     * Round-robin voice for a character's gender, mirroring
     * {@link SupertonicVoices#voiceForGender}: male/female rotate within their pool,
     * anything else (unknown, the Narrator's "none") over all character voices.
     */
    public static String voiceForGender(@Nullable String gender, int index)
    {
        List<String> pool = poolFor(gender);
        return pool.get(Math.floorMod(index, pool.size()));
    }

    /**
     * A stable voice for a character that has no Kitten voice stored yet: same name → same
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

    /** True iff the app language code ({@code en_US}, {@code en-GB}, {@code en}) is English. */
    public static boolean supportsLanguage(@Nullable String appLang)
    {
        return appLang != null && appLang.trim().toLowerCase(Locale.ROOT).startsWith("en");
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
