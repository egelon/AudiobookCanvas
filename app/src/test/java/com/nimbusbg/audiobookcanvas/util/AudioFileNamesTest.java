package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** JVM tests for the Phase-4 audio naming scheme (content-addressed clips + scene pages). */
public class AudioFileNamesTest
{
    private static final String MODE = "OPENAI";
    private static final String VOICE = "nova";
    private static final String LANG = "en_US";
    private static final String TEXT = "“Run,” she whispered.";
    private static final String EMOTION = "urgent whisper";

    @Test
    public void sameComponents_sameName()
    {
        assertEquals(AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT, EMOTION),
                AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT, EMOTION));
    }

    @Test
    public void eachComponentChange_changesName()
    {
        String base = AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT, EMOTION);
        assertNotEquals(base, AudioFileNames.clipFileName("ON_DEVICE", VOICE, LANG, TEXT, EMOTION));
        assertNotEquals(base, AudioFileNames.clipFileName(MODE, "onyx", LANG, TEXT, EMOTION));
        assertNotEquals(base, AudioFileNames.clipFileName(MODE, VOICE, "bg_BG", TEXT, EMOTION));
        assertNotEquals(base, AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT + "!", EMOTION));
        assertNotEquals(base, AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT, "calm"));
    }

    @Test
    public void nullAndEmptyComponents_areEquivalent()
    {
        // A Narrator line's null emotion must hit the same cache entry as "".
        assertEquals(AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT, null),
                AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT, ""));
    }

    @Test
    public void componentBoundaries_doNotCollide()
    {
        // "ab" + "c" vs "a" + "bc" — the separator must keep these distinct.
        assertNotEquals(AudioFileNames.clipFileName(MODE, "ab", "c", TEXT, EMOTION),
                AudioFileNames.clipFileName(MODE, "a", "bc", TEXT, EMOTION));
    }

    @Test
    public void multiByteText_isStable()
    {
        String bg = "— Бягай! — прошепна тя.";
        assertEquals(AudioFileNames.clipFileName(MODE, VOICE, "bg_BG", bg, null),
                AudioFileNames.clipFileName(MODE, VOICE, "bg_BG", bg, null));
    }

    @Test
    public void clipName_matchesItsOwnRecognizer()
    {
        String name = AudioFileNames.clipFileName(MODE, VOICE, LANG, TEXT, EMOTION);
        assertTrue(AudioFileNames.isClipFileName(name));
    }

    @Test
    public void recognizer_rejectsForeignNames()
    {
        assertFalse(AudioFileNames.isClipFileName(null));
        assertFalse(AudioFileNames.isClipFileName("textBlock_3_Line_7.mp3"));
        assertFalse(AudioFileNames.isClipFileName("clip_zzzz.mp3"));
        assertFalse(AudioFileNames.isClipFileName("clip_" + "0".repeat(32) + ".wav"));
        assertFalse(AudioFileNames.isClipFileName("12_scene_4.mp3"));
    }

    @Test
    public void scenePageName_roundTrips()
    {
        String name = AudioFileNames.scenePageFileName(12, 4);
        assertEquals("12_scene_4.mp3", name);
        assertTrue(AudioFileNames.isScenePageFileName(12, name));
        assertFalse(AudioFileNames.isScenePageFileName(13, name));
        assertFalse(AudioFileNames.isScenePageFileName(12, "clip_" + "0".repeat(32) + ".mp3"));
        assertFalse(AudioFileNames.isScenePageFileName(12, null));
    }

    @Test
    public void scenePageName_nullOrEmptyLang_equalsTheOriginalName()
    {
        // The original-language page name must stay byte-identical to the 2-arg form —
        // a device run already validated it.
        assertEquals(AudioFileNames.scenePageFileName(12, 4),
                AudioFileNames.scenePageFileName(12, 4, null));
        assertEquals(AudioFileNames.scenePageFileName(12, 4),
                AudioFileNames.scenePageFileName(12, 4, ""));
    }

    @Test
    public void scenePageName_langSuffixForm()
    {
        assertEquals("12_scene_4_bg_BG.mp3", AudioFileNames.scenePageFileName(12, 4, "bg_BG"));
        assertEquals("12_scene_4_fr_FR.mp3", AudioFileNames.scenePageFileName(12, 4, "fr_FR"));
    }

    @Test
    public void scenePageRecognizer_matchesBothForms_rejectsForeignNames()
    {
        assertTrue(AudioFileNames.isScenePageFileName(12,
                AudioFileNames.scenePageFileName(12, 4)));
        assertTrue(AudioFileNames.isScenePageFileName(12,
                AudioFileNames.scenePageFileName(12, 4, "bg_BG")));
        assertTrue(AudioFileNames.isScenePageFileName(12,
                AudioFileNames.scenePageFileName(12, 4, "fr_FR")));

        // Wrong project, wrong extension, clips, legacy names — still rejected.
        assertFalse(AudioFileNames.isScenePageFileName(13, "12_scene_4_bg_BG.mp3"));
        assertFalse(AudioFileNames.isScenePageFileName(12, "12_scene_4_bg_BG.wav"));
        assertFalse(AudioFileNames.isScenePageFileName(12, "12_scene__bg_BG.mp3"));
        assertFalse(AudioFileNames.isScenePageFileName(12, "12_scene_4_bg-BG.mp3"));
        assertFalse(AudioFileNames.isScenePageFileName(12, "clip_" + "0".repeat(32) + ".mp3"));
        assertFalse(AudioFileNames.isScenePageFileName(12, "textBlock_3_Line_7.mp3"));
    }
}
