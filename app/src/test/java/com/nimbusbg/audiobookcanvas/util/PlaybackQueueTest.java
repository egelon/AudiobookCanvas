package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * JVM tests for the scene-page playback queue (Phase 4/5 of the 2026-07-04
 * scene-anchored plan): ordering by {@code start_offset}, existence == validity
 * filtering, and the resume-index lookup.
 */
public class PlaybackQueueTest
{
    private static final int PROJECT = 42;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static Scene scene(int id, long start, long end)
    {
        Scene s = new Scene(PROJECT, 1, start, end);
        s.setId(id);
        return s;
    }

    /** Creates a non-empty page file for {@code sceneId} in the temp audiobook folder. */
    private void bakePage(int sceneId) throws IOException
    {
        bakePage(sceneId, null);
    }

    /** Creates a non-empty {@code lang} page file (null = original language). */
    private void bakePage(int sceneId, String lang) throws IOException
    {
        File page = new File(folder.getRoot(),
                AudioFileNames.scenePageFileName(PROJECT, sceneId, lang));
        try (FileOutputStream out = new FileOutputStream(page))
        {
            out.write(new byte[]{1, 2, 3});
        }
    }

    @Test
    public void orders_bySceneStartOffset_notById() throws IOException
    {
        // Ids deliberately out of book order.
        List<Scene> scenes = Arrays.asList(
                scene(9, 0, 100), scene(3, 200, 300), scene(7, 100, 200));
        bakePage(9);
        bakePage(3);
        bakePage(7);

        List<PlaybackQueue.PlayableBlock> queue =
                PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot());

        assertEquals(3, queue.size());
        assertEquals(9, queue.get(0).blockId);
        assertEquals(7, queue.get(1).blockId);
        assertEquals(3, queue.get(2).blockId);
    }

    @Test
    public void skips_scenesWithoutABakedPage() throws IOException
    {
        List<Scene> scenes = Arrays.asList(scene(1, 0, 100), scene(2, 100, 200));
        bakePage(2); // scene 1 has no page yet

        List<PlaybackQueue.PlayableBlock> queue =
                PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot());

        assertEquals(1, queue.size());
        assertEquals(2, queue.get(0).blockId);
    }

    @Test
    public void skips_emptyPageFiles() throws IOException
    {
        List<Scene> scenes = Arrays.asList(scene(1, 0, 100));
        // Zero-byte page = not playable (existence == validity needs non-empty).
        File page = new File(folder.getRoot(), AudioFileNames.scenePageFileName(PROJECT, 1));
        assertTrue(page.createNewFile());

        assertTrue(PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot()).isEmpty());
    }

    @Test
    public void degenerateInputs_yieldEmptyQueue()
    {
        assertTrue(PlaybackQueue.buildPlayableScenes(PROJECT, null, folder.getRoot()).isEmpty());
        assertTrue(PlaybackQueue.buildPlayableScenes(PROJECT, new ArrayList<Scene>(), null).isEmpty());

        List<Scene> withNull = new ArrayList<>();
        withNull.add(null);
        assertTrue(PlaybackQueue.buildPlayableScenes(PROJECT, withNull, folder.getRoot()).isEmpty());
    }

    @Test
    public void translatedPages_queueUnderTheirLanguage() throws IOException
    {
        List<Scene> scenes = Arrays.asList(scene(1, 0, 100), scene(2, 100, 200));
        bakePage(1, "bg_BG");
        bakePage(2, "bg_BG");

        List<PlaybackQueue.PlayableBlock> queue =
                PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot(), "bg_BG");

        assertEquals(2, queue.size());
        assertEquals(1, queue.get(0).blockId);
        assertEquals(2, queue.get(1).blockId);
        assertEquals(AudioFileNames.scenePageFileName(PROJECT, 1, "bg_BG"),
                queue.get(0).audioFile.getName());
    }

    @Test
    public void originalPages_doNotSatisfyALanguageQueue_noCrossLanguageFallback() throws IOException
    {
        List<Scene> scenes = Arrays.asList(scene(1, 0, 100), scene(2, 100, 200));
        bakePage(1);           // original-language page only
        bakePage(2, "bg_BG");  // translated page only

        List<PlaybackQueue.PlayableBlock> queue =
                PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot(), "bg_BG");

        // Scene 1's translated page isn't baked yet -> not playable, never a fallback.
        assertEquals(1, queue.size());
        assertEquals(2, queue.get(0).blockId);

        // And a different language sees neither page.
        assertTrue(PlaybackQueue.buildPlayableScenes(
                PROJECT, scenes, folder.getRoot(), "fr_FR").isEmpty());
    }

    @Test
    public void nullLang_matchesOnlyOriginalPages_sameAsThreeArgOverload() throws IOException
    {
        List<Scene> scenes = Arrays.asList(scene(1, 0, 100), scene(2, 100, 200));
        bakePage(1);           // original
        bakePage(2, "bg_BG");  // translated only

        List<PlaybackQueue.PlayableBlock> nullLang =
                PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot(), null);
        List<PlaybackQueue.PlayableBlock> threeArg =
                PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot());

        assertEquals(1, nullLang.size());
        assertEquals(1, nullLang.get(0).blockId);
        assertEquals(threeArg.size(), nullLang.size());
        assertEquals(threeArg.get(0).blockId, nullLang.get(0).blockId);
        assertEquals(threeArg.get(0).audioFile, nullLang.get(0).audioFile);
    }

    @Test
    public void indexOfBlock_findsResumeScene_elseStartOfBook() throws IOException
    {
        List<Scene> scenes = Arrays.asList(scene(1, 0, 100), scene(2, 100, 200));
        bakePage(1);
        bakePage(2);
        List<PlaybackQueue.PlayableBlock> queue =
                PlaybackQueue.buildPlayableScenes(PROJECT, scenes, folder.getRoot());

        assertEquals(1, PlaybackQueue.indexOfBlock(queue, 2));
        assertEquals(0, PlaybackQueue.indexOfBlock(queue, 999)); // absent -> start of book
        assertEquals(0, PlaybackQueue.indexOfBlock(null, 2));
    }
}
