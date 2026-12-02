package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure-logic tests for {@link SoundGenPrompts}: the phrase table and the two prompt templates. */
public class SoundGenPromptsTest {

    private static final List<String> MOOD_KEYS = Arrays.asList(
            "dread", "tension", "eerie", "wonder", "serene", "melancholy", "triumphant", "romance",
            "mystery", "hope");

    // ---- phrase table ------------------------------------------------------

    @Test
    public void everyVocabularyKeyHasAPhrase() {
        for (String key : SemanticVocabulary.KEYS) {
            String phrase = SoundGenPrompts.phrase(key);
            assertNotNull("no phrase for " + key, phrase);
            assertFalse("blank phrase for " + key, phrase.trim().isEmpty());
        }
    }

    @Test
    public void tableCoversExactlyTheVocabulary() {
        // No fallback hides a missing entry, and no orphan entry outlives a removed key.
        assertEquals(new HashSet<>(SemanticVocabulary.KEYS), SoundGenPrompts.PHRASES.keySet());
        assertEquals(150, SoundGenPrompts.PHRASES.size());
    }

    @Test
    public void unknownKeyIsRejectedNotGuessed() {
        assertThrows(IllegalArgumentException.class, () -> SoundGenPrompts.phrase("not_a_key"));
        assertThrows(IllegalArgumentException.class, () -> SoundGenPrompts.phrase(null));
    }

    @Test
    public void specExamplePhrases() {
        assertEquals("open desert wind over dunes, blowing sand hiss", SoundGenPrompts.phrase("desert"));
        assertEquals("footsteps", SoundGenPrompts.phrase("footsteps"));
    }

    @Test
    public void moodKeysNeverSayMusicWithoutNo() {
        for (String key : MOOD_KEYS) {
            String phrase = SoundGenPrompts.phrase(key);
            assertFalse(key + " phrase says music: " + phrase, phrase.contains("music"));
        }
    }

    @Test
    public void moodKeysAreAmbientDronesOrTextures() {
        for (String key : MOOD_KEYS) {
            String phrase = SoundGenPrompts.phrase(key);
            assertTrue(key + " is not drone/texture phrasing: " + phrase,
                    phrase.contains("ambient drone") || phrase.contains("ambient texture"));
        }
    }

    @Test
    public void noPhraseSaysMusic() {
        // The bed template appends "no music"; a phrase asking for music would contradict it.
        for (String key : SemanticVocabulary.KEYS) {
            assertFalse(key, SoundGenPrompts.phrase(key).contains("music"));
        }
    }

    @Test
    public void phrasesAreShortAndPlain() {
        // The model drops parts of long multi-idea prompts: keep every phrase short, lower-case
        // ASCII, trimmed, and at most two comma-separated ideas.
        for (String key : SemanticVocabulary.KEYS) {
            String phrase = SoundGenPrompts.phrase(key);
            assertEquals(key + " not trimmed", phrase.trim(), phrase);
            assertEquals(key + " not lower-case", phrase.toLowerCase(Locale.ROOT), phrase);
            assertTrue(key + " not plain ASCII: " + phrase, phrase.matches("[a-z][a-z ,'-]*[a-z]"));
            assertTrue(key + " too long: " + phrase, phrase.split("\\s+").length <= 8);
            assertTrue(key + " has more than two ideas: " + phrase, phrase.split(",").length <= 2);
        }
    }

    @Test
    public void phrasesLeaveIntensityAndRoleWordsToTheTemplate() {
        // build() adds the loudness word and the role wrapper; a phrase that carries its own would
        // produce prompts like "soft heavy rain" or "… ambience, continuous ambience".
        Set<String> templateWords = new HashSet<>(Arrays.asList(
                "soft", "moderate", "intense", "loud", "quiet", "gentle", "faint", "heavy", "light",
                "single", "short", "isolated", "continuous", "ambience", "effect", "loop", "voices",
                "speech"));
        for (String key : SemanticVocabulary.KEYS) {
            for (String word : SoundGenPrompts.phrase(key).split("[ ,]+")) {
                assertFalse(key + " phrase uses template word '" + word + "'",
                        templateWords.contains(word));
            }
        }
    }

    /**
     * Keys whose sound IS a creature's or a person's voice: only these may use a voice word.
     * The generator takes a voice word literally. "Wildfire flames roaring" came out as gliding,
     * voice-like tones in 44–61% of its frames, on 2 of 3 seeds; "wildfire, flames crackling and
     * rushing" came out at 0–11%.
     */
    private static final Set<String> VOICE_KEYS = new HashSet<>(Arrays.asList(
            "distant_howls", "beast_howl", "creature_roar", "creature_screech", "creature_growl",
            "whispers", "scream", "sobbing", "sigh", "battle_cry", "commotion"));

    /** Words that name a voice, also when they describe wind, fire, a machine or a mood. */
    private static final java.util.regex.Pattern VOICE_WORD = java.util.regex.Pattern.compile(
            "\\b(howl|wail|roar|moan|groan|scream|shriek|screech|whine|whimper|growl|snarl|sob"
                    + "|sigh|whisper|mourn|shout|yell)(s|es|ed|ing|bing|ful)?\\b"
                    + "|\\bcr(y|ies|ied|ying)\\b");

    @Test
    public void onlyVoiceSoundsUseVoiceWords() {
        for (String key : SemanticVocabulary.KEYS) {
            if (VOICE_KEYS.contains(key)) {
                continue;
            }
            String phrase = SoundGenPrompts.phrase(key);
            assertFalse(key + " is not a voice but its phrase names one: " + phrase,
                    VOICE_WORD.matcher(phrase).find());
        }
    }

    @Test
    public void voiceWordPatternCatchesTheFiguresOfSpeech() {
        for (String figure : Arrays.asList("rainstorm with howling wind", "siren wailing",
                "fire roaring", "mournful drone", "wind moans", "crying gulls", "sobbing")) {
            assertTrue(figure, VOICE_WORD.matcher(figure).find());
        }
        for (String plain : Arrays.asList("crackling coals", "crystal chimes", "sober room tone",
                "gusting wind", "rushing water")) {
            assertFalse(plain, VOICE_WORD.matcher(plain).find());
        }
    }

    @Test
    public void everyVoiceKeyIsInTheVocabulary() {
        for (String key : VOICE_KEYS) {
            assertTrue(key + " is not a vocabulary key", SemanticVocabulary.contains(key));
        }
    }

    @Test
    public void forgeIsItsFireNotTheSmithy() {
        // "blacksmith" brings anvil ringing into a bed: with it, 35-84% of the frames were tonal on
        // 3 seeds, with or without "roaring"; "forge fire, bellows and crackling coals" stayed under
        // 5% on 5 seeds.
        assertEquals("forge fire, bellows and crackling coals", SoundGenPrompts.phrase("forge"));
    }

    // ---- templates ---------------------------------------------------------

    @Test
    public void bedPromptShape() {
        String p = SoundGenPrompts.build("bed", "desert", 3, "science fiction");
        assertTrue(p, p.startsWith("intense "));
        assertTrue(p, p.contains("no music"));
        assertTrue(p, p.endsWith(", science fiction"));
        assertEquals("intense open desert wind over dunes, blowing sand hiss, continuous ambience, "
                + "no music, no voices, science fiction", p);
    }

    @Test
    public void vocalBedSaysNoClearSpeech() {
        // A crowd bed IS voices: asking for "no voices" would fight the phrase.
        String p = SoundGenPrompts.build("bed", "crowd_murmur", 2, null);
        assertTrue(p, p.contains("no clear speech"));
        assertFalse(p, p.contains("no voices"));
        assertEquals("moderate crowd murmur, indistinct chatter, continuous ambience, no music, "
                + "no clear speech", p);
        assertEquals("soft people whispering, continuous ambience, no music, no clear speech, fantasy",
                SoundGenPrompts.build("bed", "whispers", 1, "fantasy"));
    }

    @Test
    public void nonVocalBedStillSaysNoVoices() {
        String p = SoundGenPrompts.build("bed", "desert", 2, null);
        assertTrue(p, p.endsWith(", continuous ambience, no music, no voices"));
        assertFalse(p, p.contains("no clear speech"));
    }

    @Test
    public void everyVocalBedKeyIsInTheVocabulary() {
        for (String key : SoundGenPrompts.VOCAL_BEDS) {
            assertTrue(key + " is not a vocabulary key", SemanticVocabulary.contains(key));
        }
    }

    @Test
    public void vocalBedsAreThePinnedSet() {
        // Adding or removing a key changes that key's bed prompt: do it on purpose.
        assertEquals(new HashSet<>(Arrays.asList(
                "crowd_murmur", "festive_crowd", "market", "whispers", "children_play",
                "encampment", "plaza",
                "cheer", "scream", "laughter", "sobbing", "commotion", "battle_cry")),
                SoundGenPrompts.VOCAL_BEDS);
    }

    @Test
    public void placesWhosePhraseNamesNoVoicesKeepNoVoices() {
        // Their phrases are steel, water and stone reverberation: nothing for "no voices" to fight.
        for (String key : Arrays.asList("battle_distant", "temple", "harbor")) {
            String p = SoundGenPrompts.build("bed", key, 2, null);
            assertTrue(p, p.endsWith(", continuous ambience, no music, no voices"));
        }
    }

    @Test
    public void vocalOneShotIsUnchanged() {
        assertEquals("single short moderate crowd cheer sound effect, isolated",
                SoundGenPrompts.build("oneshot", "cheer", 2, null));
        assertEquals("single short loud crowd murmur, indistinct chatter sound effect, isolated",
                SoundGenPrompts.build("oneshot", "crowd_murmur", 3, null));
    }

    @Test
    public void oneShotPromptShape() {
        assertEquals("single short loud footsteps sound effect, isolated, fantasy",
                SoundGenPrompts.build("oneshot", "footsteps", 3, "fantasy"));
    }

    @Test
    public void nullGenreOmitsSuffix() {
        assertEquals("soft open desert wind over dunes, blowing sand hiss, continuous ambience, "
                + "no music, no voices", SoundGenPrompts.build("bed", "desert", 1, null));
        assertEquals("single short moderate footsteps sound effect, isolated",
                SoundGenPrompts.build("oneshot", "footsteps", 2, null));
    }

    @Test
    public void blankGenreOmitsSuffixAndGenreIsTrimmed() {
        assertEquals(SoundGenPrompts.build("bed", "rain", 2, null),
                SoundGenPrompts.build("bed", "rain", 2, "   "));
        assertEquals(SoundGenPrompts.build("bed", "rain", 2, null),
                SoundGenPrompts.build("bed", "rain", 2, ""));
        assertTrue(SoundGenPrompts.build("bed", "rain", 2, " fantasy ").endsWith(", fantasy"));
    }

    @Test
    public void tierWordsPerRole() {
        assertTrue(SoundGenPrompts.build("bed", "rain", 1, null).startsWith("soft "));
        assertTrue(SoundGenPrompts.build("bed", "rain", 2, null).startsWith("moderate "));
        assertTrue(SoundGenPrompts.build("bed", "rain", 3, null).startsWith("intense "));
        assertTrue(SoundGenPrompts.build("oneshot", "knock", 1, null).startsWith("single short soft "));
        assertTrue(SoundGenPrompts.build("oneshot", "knock", 2, null).startsWith("single short moderate "));
        assertTrue(SoundGenPrompts.build("oneshot", "knock", 3, null).startsWith("single short loud "));
    }

    @Test
    public void outOfRangeTierIsClamped() {
        assertEquals(SoundGenPrompts.build("bed", "rain", 1, null), SoundGenPrompts.build("bed", "rain", 0, null));
        assertEquals(SoundGenPrompts.build("bed", "rain", 3, null), SoundGenPrompts.build("bed", "rain", 9, null));
    }

    @Test
    public void unknownRoleIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SoundGenPrompts.build("BED", "rain", 1, null));
        assertThrows(IllegalArgumentException.class, () -> SoundGenPrompts.build("ambient", "rain", 1, null));
        assertThrows(IllegalArgumentException.class, () -> SoundGenPrompts.build(null, "rain", 1, null));
    }

    @Test
    public void everyKeyBuildsForBothRolesAndAllTiers() {
        for (String key : SemanticVocabulary.KEYS) {
            for (int tier = 1; tier <= 3; tier++) {
                String bed = SoundGenPrompts.build("bed", key, tier, null);
                String ending = SoundGenPrompts.VOCAL_BEDS.contains(key)
                        ? ", continuous ambience, no music, no clear speech"
                        : ", continuous ambience, no music, no voices";
                assertTrue(bed, bed.endsWith(ending));
                // "music" appears only in the template's "no music".
                assertEquals(bed, bed.indexOf("music"), bed.lastIndexOf("music"));
                String shot = SoundGenPrompts.build("oneshot", key, tier, null);
                assertTrue(shot, shot.startsWith("single short "));
                assertTrue(shot, shot.endsWith(" sound effect, isolated"));
            }
        }
    }
}
