package com.nimbusbg.audiobookcanvas.util;

import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Pure builder of the audiobook playback queue: pages are per-SCENE
 * ({@link AudioFileNames#scenePageFileName}, derived — never stored), ordered by the
 * scene's {@code start_offset} (book order), skipping scenes whose page hasn't been
 * baked yet.
 *
 * <p>Context-free by design (only {@link File} probes) so the ordering/filtering
 * rules are JVM-testable — see {@code PlaybackQueueTest}.</p>
 */
public final class PlaybackQueue
{
    /**
     * One playable page and the id of the unit it belongs to (a scene id since
     * Phase 4; historically a block id — also the resume-point key).
     */
    public static final class PlayableBlock
    {
        public final int blockId;
        public final File audioFile;

        public PlayableBlock(int blockId, File audioFile)
        {
            this.blockId = blockId;
            this.audioFile = audioFile;
        }
    }

    private PlaybackQueue()
    {
    }

    /**
     * The playable queue for {@code scenes} in the ORIGINAL book language — equivalent to
     * {@link #buildPlayableScenes(int, List, File, String)} with a null {@code lang}.
     */
    public static List<PlayableBlock> buildPlayableScenes(int projectId, List<Scene> scenes,
                                                          File audiobookFolder)
    {
        return buildPlayableScenes(projectId, scenes, audiobookFolder, null);
    }

    /**
     * The playable queue for {@code scenes}, resolved against {@code audiobookFolder}:
     * one entry per scene whose derived page file exists non-empty (existence ==
     * validity), ordered by {@code start_offset}. Entry ids are SCENE ids.
     *
     * <p>{@code lang} selects the page language (Phase 6): null/empty = the original-language
     * page ({@code <projectId>_scene_<id>.mp3}); otherwise ONLY that language's suffixed
     * pages ({@code ..._<lang>.mp3}) qualify — a scene whose translated page hasn't been
     * baked yet is simply not playable, never a cross-language fallback mid-book.</p>
     */
    public static List<PlayableBlock> buildPlayableScenes(int projectId, List<Scene> scenes,
                                                          File audiobookFolder, String lang)
    {
        List<PlayableBlock> playable = new ArrayList<>();
        if (scenes == null || audiobookFolder == null)
        {
            return playable;
        }
        List<Scene> ordered = new ArrayList<>(scenes);
        Collections.sort(ordered, new Comparator<Scene>()
        {
            @Override
            public int compare(Scene a, Scene b)
            {
                return Long.compare(a.getStartOffset(), b.getStartOffset());
            }
        });
        for (Scene scene : ordered)
        {
            if (scene == null)
            {
                continue;
            }
            File pageFile = new File(audiobookFolder,
                    AudioFileNames.scenePageFileName(projectId, scene.getId(), lang));
            if (pageFile.isFile() && pageFile.length() > 0)
            {
                playable.add(new PlayableBlock(scene.getId(), pageFile));
            }
        }
        return playable;
    }

    /** Index of {@code blockId} in {@code queue}, or 0 (start of book) when absent. */
    public static int indexOfBlock(List<PlayableBlock> queue, int blockId)
    {
        if (queue != null)
        {
            for (int i = 0; i < queue.size(); i++)
            {
                if (queue.get(i).blockId == blockId)
                {
                    return i;
                }
            }
        }
        return 0;
    }
}
