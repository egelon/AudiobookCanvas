package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.util.BgTtsVoices;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;
import com.nimbusbg.bgtts.BgTtsEngine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The Bulgarian model's routing rules, voices, clip key and install pins (pure statics only). */
public class BgTtsModeTest
{
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void onDeviceModelChoices_speakBulgarianWithTheBulgarianModel_whenReady()
    {
        for (VoiceMode preferred : new VoiceMode[]{VoiceMode.LOCAL_NEURAL, VoiceMode.KITTEN})
        {
            assertEquals(VoiceMode.BG_NEURAL,
                    SceneAudioOrchestrator.resolveEffectiveMode(preferred, true, true, true));
            assertEquals("whatever the chosen model's own readiness", VoiceMode.BG_NEURAL,
                    SceneAudioOrchestrator.resolveEffectiveMode(preferred, false, false, true));
        }
        // Not ready: the old rules (Supertonic speaks Bulgarian; Kitten falls back to Android).
        assertEquals(VoiceMode.LOCAL_NEURAL,
                SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.LOCAL_NEURAL, true, false, false));
        assertEquals(VoiceMode.ON_DEVICE,
                SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.KITTEN, false, false, false));
    }

    @Test
    public void otherEngines_neverBecomeTheBulgarianModel()
    {
        for (VoiceMode preferred : new VoiceMode[]{VoiceMode.ON_DEVICE, VoiceMode.OPENAI,
                VoiceMode.SONIOX, VoiceMode.ELEVENLABS})
        {
            assertEquals(preferred, SceneAudioOrchestrator.resolveEffectiveMode(preferred, false, false, true));
            assertFalse(VoicePreferences.prefersBulgarianModel(preferred, "bg_BG", true));
            assertEquals(preferred, VoicePreferences.forSpeech(preferred, "bg_BG", true));
        }
    }

    @Test
    public void prefersBulgarianModel_onlyForBulgarianSpeech()
    {
        assertTrue(VoicePreferences.prefersBulgarianModel(VoiceMode.LOCAL_NEURAL, "bg_BG", true));
        assertTrue(VoicePreferences.prefersBulgarianModel(VoiceMode.KITTEN, "bg", true));
        assertFalse(VoicePreferences.prefersBulgarianModel(VoiceMode.LOCAL_NEURAL, "en_US", true));
        assertFalse(VoicePreferences.prefersBulgarianModel(VoiceMode.KITTEN, null, true));
        assertEquals(VoiceMode.BG_NEURAL, VoicePreferences.forSpeech(VoiceMode.KITTEN, "bg_BG", true));
        assertEquals(VoiceMode.KITTEN, VoicePreferences.forSpeech(VoiceMode.KITTEN, "bg_BG", false));
        assertEquals(VoiceMode.KITTEN, VoicePreferences.forSpeech(VoiceMode.KITTEN, "en_US", true));
    }

    @Test
    public void switchOff_neverPrefersTheBulgarianModel()
    {
        // "Use a dedicated Bulgarian voice model" off: a Bulgarian book keeps the chosen engine.
        for (VoiceMode preferred : VoiceMode.values())
        {
            assertFalse(VoicePreferences.prefersBulgarianModel(preferred, "bg_BG", false));
        }
        assertFalse("off by default", VoicePreferences.DEFAULT_BG_DEDICATED_MODEL);
        // ...and its Bulgarian clips are orphans like any other engine's.
        assertEquals(EnumSet.of(VoiceMode.LOCAL_NEURAL),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.LOCAL_NEURAL, VoiceMode.LOCAL_NEURAL, "bg_BG", false));
        assertEquals(EnumSet.of(VoiceMode.KITTEN, VoiceMode.ON_DEVICE),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.KITTEN, VoiceMode.ON_DEVICE, "bg_BG", false));
    }

    @Test
    public void bgNeuralIsNeverAStoredChoice()
    {
        for (String value : new String[]{null, "", "system", "local_neural", "kitten", "openai", "soniox",
                "elevenlabs", "bg_neural", "BG_NEURAL"})
        {
            assertNotEquals(VoiceMode.BG_NEURAL, VoicePreferences.resolveMode(value, false));
            assertNotEquals(VoiceMode.BG_NEURAL, VoicePreferences.resolveMode(value, true));
        }
    }

    @Test
    public void gc_keepsBulgarianClips_whileTheModelIsMissingForABulgarianBook_switchOn()
    {
        // The model is being re-downloaded: the job falls back to Supertonic, the Bulgarian clips stay.
        VoiceMode effective = SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.LOCAL_NEURAL, true, false, false);
        assertEquals(EnumSet.of(VoiceMode.LOCAL_NEURAL, VoiceMode.BG_NEURAL),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.LOCAL_NEURAL, effective, "bg_BG", true));
        assertEquals(EnumSet.of(VoiceMode.KITTEN, VoiceMode.ON_DEVICE, VoiceMode.BG_NEURAL),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.KITTEN, VoiceMode.ON_DEVICE, "bg_BG", true));
        // An English book, or another engine, keeps no Bulgarian clips.
        assertEquals(EnumSet.of(VoiceMode.KITTEN),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.KITTEN, VoiceMode.KITTEN, "en_US", true));
        assertEquals(EnumSet.of(VoiceMode.OPENAI),
                SceneAudioOrchestrator.gcLiveModes(VoiceMode.OPENAI, VoiceMode.OPENAI, "bg_BG", true));
    }

    @Test
    public void clipModeKey_carriesTheModelAndFrontend()
    {
        String key = SceneAudioOrchestrator.clipModeKey(VoiceMode.BG_NEURAL);
        assertEquals("BG_NEURAL/" + BgTtsRepository.CLIP_KEY, key);
        assertTrue(key.contains(BgTtsModelRepository.MODEL_DIR_NAME));
        assertTrue(key.endsWith("/fe" + BgTtsRepository.FRONTEND_VERSION));
        Set<String> keys = new HashSet<>();
        for (VoiceMode m : VoiceMode.values())
        {
            assertTrue("clip mode keys are distinct: " + m, keys.add(SceneAudioOrchestrator.clipModeKey(m)));
        }
    }

    @Test
    public void bgNeural_rendersPlainText()
    {
        CharacterLine line = new CharacterLine(1, "Анна", "Здравей!");
        line.setMood("happy");
        line.setPerformance("<laughs> Здравей!");
        SceneAudioOrchestrator.SpokenInput in =
                SceneAudioOrchestrator.renderFor(VoiceMode.BG_NEURAL, line, "Здравей!", false);
        assertEquals("Здравей!", in.text);
        assertEquals(null, in.instructions);
    }

    @Test
    public void resolveVoice_keepsABulgarianVoiceElseAStableDefault()
    {
        Scene scene = new Scene(1, 1, 0, 100);
        Map<String, StoryCharacter> byName = SceneAudioOrchestrator.rosterByName(Arrays.asList(
                new StoryCharacter("Анна", "female", "bg2:woman3", 1),
                new StoryCharacter("Борис", "male", "sup:M1", 1),
                new StoryCharacter("Narrator", "none", "kit:Bella", 1)));
        assertEquals("bg2:woman3", SceneAudioOrchestrator.resolveVoice(
                new CharacterLine(1, "Анна", "Да."), scene, byName, VoiceMode.BG_NEURAL));
        String boris = SceneAudioOrchestrator.resolveVoice(
                new CharacterLine(1, "Борис", "Не."), scene, byName, VoiceMode.BG_NEURAL);
        assertEquals(BgTtsVoices.defaultVoiceFor("Борис", "male", false), boris);
        assertTrue(BgTtsVoices.MALE_VOICES.contains(boris));
        assertEquals(BgTtsVoices.NARRATOR_VOICE, SceneAudioOrchestrator.resolveVoice(
                new CharacterLine(1, "Narrator", "После."), scene, byName, VoiceMode.BG_NEURAL));
    }

    @Test
    public void modelPins_matchTheEngine()
    {
        assertEquals(BgTtsEngine.MODEL_FILES.size(), BgTtsModelRepository.FILES.length);
        long sum = 0;
        for (int i = 0; i < BgTtsModelRepository.FILES.length; i++)
        {
            BgTtsModelRepository.ModelFile f = BgTtsModelRepository.FILES[i];
            assertEquals(BgTtsEngine.MODEL_FILES.get(i), f.fileName);
            assertTrue(f.url.startsWith("https://huggingface.co/monydochev/bgmtts2/resolve/"));
            assertTrue("pinned to one revision", f.url.matches(".*/resolve/[0-9a-f]{40}/" + f.fileName));
            assertEquals("https://huggingface.co/monydochev/bgmtts2/resolve/main/" + f.fileName, f.fallbackUrl);
            assertTrue(f.sha256.matches("[0-9a-f]{64}"));
            sum += f.bytes;
        }
        assertEquals(sum, BgTtsModelRepository.DOWNLOAD_BYTES);
    }

    @Test
    public void isComplete_needsEveryFileAtItsPinnedSize() throws IOException
    {
        File dir = tmp.newFolder("bgmtts2");
        assertFalse(BgTtsModelRepository.isComplete(dir));
        for (BgTtsModelRepository.ModelFile f : BgTtsModelRepository.FILES)
        {
            try (RandomAccessFile raf = new RandomAccessFile(new File(dir, f.fileName), "rw"))
            {
                raf.setLength(f.bytes);
            }
        }
        assertTrue(BgTtsModelRepository.isComplete(dir));
        try (RandomAccessFile raf = new RandomAccessFile(new File(dir, "decoder.onnx"), "rw"))
        {
            raf.setLength(BgTtsModelRepository.FILES[1].bytes - 1);
        }
        assertFalse("a short file is a partial install", BgTtsModelRepository.isComplete(dir));
        assertFalse(BgTtsModelRepository.isComplete(null));
    }
}
