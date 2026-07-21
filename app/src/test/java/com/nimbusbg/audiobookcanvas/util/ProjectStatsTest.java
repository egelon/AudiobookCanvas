package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** JVM tests for the Project Setup progress snapshot's counting rules. */
public class ProjectStatsTest
{
    private static final int PROJECT = 7;
    private static final String[] LANGS = {"bg_BG", "fr_FR"};

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static TextBlock block(BlockState state)
    {
        TextBlock b = new TextBlock(PROJECT, "x.mp3", "text");
        b.setState(state);
        return b;
    }

    private static Scene scene(int id, String state)
    {
        Scene s = new Scene(PROJECT, 1, id * 100L, id * 100L + 100);
        s.setId(id);
        s.setState(state);
        return s;
    }

    private void bakePage(int sceneId, String lang) throws IOException
    {
        File page = new File(folder.getRoot(),
                AudioFileNames.scenePageFileName(PROJECT, sceneId, lang));
        try (FileOutputStream out = new FileOutputStream(page))
        {
            out.write(new byte[]{1});
        }
    }

    @Test
    public void countsBlocks_processedMeansExtractionFinished()
    {
        List<TextBlock> blocks = Arrays.asList(
                block(BlockState.NOT_REQUESTED), block(BlockState.WAITING_RESPONSE),
                block(BlockState.ERROR), block(BlockState.NOT_REVIEWED),
                block(BlockState.REVIEWED), null);

        ProjectStats stats = ProjectStats.compute(PROJECT, blocks, null, null,
                folder.getRoot(), LANGS);

        assertEquals(5, stats.blocksTotal);
        assertEquals(2, stats.blocksProcessed);
    }

    @Test
    public void countsScenes_reviewedAndAudioPerLanguage() throws IOException
    {
        List<Scene> scenes = Arrays.asList(
                scene(1, "DETECTED"), scene(2, "REVIEWED"), scene(3, "DETECTED"));
        bakePage(1, null);        // original audio for scene 1
        bakePage(2, null);        // original audio for scene 2
        bakePage(2, "bg_BG");     // Bulgarian audio for scene 2

        ProjectStats stats = ProjectStats.compute(PROJECT, null, scenes, null,
                folder.getRoot(), LANGS);

        assertEquals(3, stats.scenesTotal);
        assertEquals(1, stats.scenesReviewed);
        assertEquals(2, stats.scenesWithOriginalAudio);
        assertEquals(Integer.valueOf(1), stats.scenesWithAudioByLang.get("bg_BG"));
        assertEquals(Integer.valueOf(0), stats.scenesWithAudioByLang.get("fr_FR"));
    }

    @Test
    public void countsCharacters()
    {
        List<StoryCharacter> chars = new ArrayList<>();
        chars.add(new StoryCharacter("Elena", "female", "nova", PROJECT));
        chars.add(null);
        chars.add(new StoryCharacter("Narrator", "unknown", "onyx", PROJECT));

        ProjectStats stats = ProjectStats.compute(PROJECT, null, null, chars,
                folder.getRoot(), LANGS);

        assertEquals(2, stats.charactersTotal);
    }

    @Test
    public void degenerateInputs_allZero()
    {
        ProjectStats stats = ProjectStats.compute(PROJECT, null, null, null, null, null);
        assertEquals(0, stats.blocksTotal);
        assertEquals(0, stats.scenesTotal);
        assertEquals(0, stats.charactersTotal);
        assertEquals(0, stats.scenesWithOriginalAudio);
        assertEquals(0, stats.scenesWithAudioByLang.size());
    }
}
