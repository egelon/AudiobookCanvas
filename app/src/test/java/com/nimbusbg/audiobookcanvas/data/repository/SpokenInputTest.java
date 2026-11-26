package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.util.PerformanceTags;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import org.junit.Test;

public class SpokenInputTest
{
    private static CharacterLine line()
    {
        CharacterLine l = new CharacterLine(1, "Anna", "I suppose so.");
        l.setEmotion("weary");
        l.setMood("sad");
        l.setPerformance("I suppose <sigh> so.");
        return l;
    }

    @Test
    public void openAiUntranslatedGetsCueNotes()
    {
        CharacterLine l = line();
        SceneAudioOrchestrator.SpokenInput in =
                SceneAudioOrchestrator.renderFor(VoiceMode.OPENAI, l, "I suppose so.", false);
        assertEquals("I suppose so.", in.text);
        assertEquals(PerformanceTags.openAiInstructions("weary", "I suppose <sigh> so."),
                in.instructions);
    }

    @Test
    public void openAiTranslatedGetsEmotionOnly()
    {
        SceneAudioOrchestrator.SpokenInput in =
                SceneAudioOrchestrator.renderFor(VoiceMode.OPENAI, line(), "Мисля, че да.", true);
        assertEquals("Мисля, че да.", in.text);
        assertEquals("weary", in.instructions);
    }

    @Test
    public void supertonicAndAndroidGetPlainTextNoInstructions()
    {
        for (VoiceMode m : new VoiceMode[]{VoiceMode.ON_DEVICE, VoiceMode.LOCAL_NEURAL})
        {
            SceneAudioOrchestrator.SpokenInput in =
                    SceneAudioOrchestrator.renderFor(m, line(), "I suppose so.", false);
            assertEquals("I suppose so.", in.text);
            assertNull(in.instructions);
        }
    }
}
