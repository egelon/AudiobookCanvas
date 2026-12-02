package com.nimbusbg.audiobookcanvas.util;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The voice catalog for the ElevenLabs cloud engine ({@link VoicePreferences.VoiceMode#ELEVENLABS}).
 * Pure — JVM-tested.
 *
 * <p>Voice ids are engine-prefixed ({@code el:<voice_id>}) so they can never be mistaken for
 * another engine's voice stored in the same {@code StoryCharacter.voice} column. The bare
 * {@link #voiceName} is the ElevenLabs {@code voice_id} that goes into the request path, so ONLY
 * catalog ids may ever reach it. The pool is ElevenLabs' account-independent default voices.</p>
 */
public final class ElevenLabsVoices
{
    public static final String PREFIX = "el:";

    public static final List<String> FEMALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "el:EXAVITQu4vr4xnSDxMaL",   // Sarah
            "el:FGY2WhTYpPnrIDTdsKH5",   // Laura
            "el:Xb7hH8MSUJpSbSDYk0k2",   // Alice
            "el:XrExE9yKIg1WjnnlVkGX",   // Matilda
            "el:cgSgspJ2msm6clMCkdW9",   // Jessica
            "el:pFZP5JQG7iQjIQuC4Bku")); // Lily

    public static final List<String> MALE_VOICES = Collections.unmodifiableList(Arrays.asList(
            "el:JBFqnCBsd6RMkjVDRZzb",   // George
            "el:CwhRBWXzGAHq8TQ4Fs17",   // Roger
            "el:N2lVS1w4EtoT3dr4eOWO",   // Callum
            "el:TX3LPaxmHKxFdv7VOQHJ",   // Liam
            "el:nPczCjzI2devNBz1zQrb",   // Brian
            "el:onwK4e9ZLuTAKqWW03F9")); // Daniel

    /** George. */
    public static final String NARRATOR_VOICE = "el:JBFqnCBsd6RMkjVDRZzb";

    /** Every character voice (female then male) — the pool for an unknown gender. */
    public static final List<String> CHARACTER_VOICES;

    /** The whole catalog: character voices + the narrator voice (already one of them). */
    public static final List<String> ALL_VOICES;

    private static final Map<String, String> NAMES;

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

        Map<String, String> n = new HashMap<>();
        n.put("el:EXAVITQu4vr4xnSDxMaL", "Sarah");
        n.put("el:FGY2WhTYpPnrIDTdsKH5", "Laura");
        n.put("el:Xb7hH8MSUJpSbSDYk0k2", "Alice");
        n.put("el:XrExE9yKIg1WjnnlVkGX", "Matilda");
        n.put("el:cgSgspJ2msm6clMCkdW9", "Jessica");
        n.put("el:pFZP5JQG7iQjIQuC4Bku", "Lily");
        n.put("el:JBFqnCBsd6RMkjVDRZzb", "George");
        n.put("el:CwhRBWXzGAHq8TQ4Fs17", "Roger");
        n.put("el:N2lVS1w4EtoT3dr4eOWO", "Callum");
        n.put("el:TX3LPaxmHKxFdv7VOQHJ", "Liam");
        n.put("el:nPczCjzI2devNBz1zQrb", "Brian");
        n.put("el:onwK4e9ZLuTAKqWW03F9", "Daniel");
        NAMES = Collections.unmodifiableMap(n);
    }

    private ElevenLabsVoices()
    {
    }

    public static boolean isElevenLabsVoice(@Nullable String voice)
    {
        return voice != null && ALL_VOICES.contains(voice.trim());
    }

    /** {@code "el:JBFq..."} → {@code "JBFq..."} (the voice_id). Non-prefixed input is returned trimmed. */
    public static String voiceName(String voice)
    {
        String v = voice.trim();
        return v.startsWith(PREFIX) ? v.substring(PREFIX.length()) : v;
    }

    /** {@code "el:JBFqnCBsd6RMkjVDRZzb"} → {@code "George"}. Unknown ids are returned unchanged. */
    public static String displayName(String voice)
    {
        String name = NAMES.get(voice.trim());
        return name != null ? name : voice;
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
     * A stable voice for a character that has no ElevenLabs voice stored yet: same name → same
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
