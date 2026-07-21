package com.nimbusbg.audiobookcanvas.util;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Whole-audiobook progress snapshot for the Project Setup screen: extraction progress
 * (chunks), what the LLM passes recognized (scenes, characters), and how much audio
 * exists on disk per language (scene pages resolved via {@link AudioFileNames} —
 * existence == validity, same convention as the player queue).
 *
 * <p>Pure {@code compute} (entities + {@link File} probes only) so the counting rules
 * are JVM-testable — see {@code ProjectStatsTest}.</p>
 */
public final class ProjectStats
{
    /** Chunks whose extraction finished (NOT_REVIEWED/REVIEWED both mean "done"). */
    public final int blocksProcessed;
    public final int blocksTotal;
    public final int scenesTotal;
    /** Scenes the user explicitly marked reviewed ({@code scene.state == REVIEWED}). */
    public final int scenesReviewed;
    public final int charactersTotal;
    /** Scenes whose ORIGINAL-language page exists non-empty. */
    public final int scenesWithOriginalAudio;
    /** Per target language (e.g. bg_BG): scenes whose translated page exists non-empty. */
    public final Map<String, Integer> scenesWithAudioByLang;

    private ProjectStats(int blocksProcessed, int blocksTotal, int scenesTotal,
                         int scenesReviewed, int charactersTotal, int scenesWithOriginalAudio,
                         Map<String, Integer> scenesWithAudioByLang)
    {
        this.blocksProcessed = blocksProcessed;
        this.blocksTotal = blocksTotal;
        this.scenesTotal = scenesTotal;
        this.scenesReviewed = scenesReviewed;
        this.charactersTotal = charactersTotal;
        this.scenesWithOriginalAudio = scenesWithOriginalAudio;
        this.scenesWithAudioByLang = scenesWithAudioByLang;
    }

    /**
     * Count everything from the loaded entities + the audiobook folder. Null inputs
     * count as empty; a null folder yields zero audio counts (project not on disk yet).
     */
    public static ProjectStats compute(int projectId, List<TextBlock> blocks,
                                       List<Scene> scenes, List<StoryCharacter> characters,
                                       File audiobookFolder, String[] targetLangs)
    {
        int blocksTotal = 0;
        int blocksProcessed = 0;
        if (blocks != null)
        {
            for (TextBlock block : blocks)
            {
                if (block == null)
                {
                    continue;
                }
                blocksTotal++;
                BlockState state = block.getState();
                if (state == BlockState.NOT_REVIEWED || state == BlockState.REVIEWED)
                {
                    blocksProcessed++;
                }
            }
        }

        int scenesTotal = 0;
        int scenesReviewed = 0;
        int withOriginalAudio = 0;
        Map<String, Integer> byLang = new HashMap<>();
        String[] langs = targetLangs != null ? targetLangs : new String[0];
        for (String lang : langs)
        {
            byLang.put(lang, 0);
        }
        if (scenes != null)
        {
            for (Scene scene : scenes)
            {
                if (scene == null)
                {
                    continue;
                }
                scenesTotal++;
                if ("REVIEWED".equals(scene.getState()))
                {
                    scenesReviewed++;
                }
                if (audiobookFolder != null)
                {
                    if (pageExists(audiobookFolder, projectId, scene.getId(), null))
                    {
                        withOriginalAudio++;
                    }
                    for (String lang : langs)
                    {
                        if (pageExists(audiobookFolder, projectId, scene.getId(), lang))
                        {
                            byLang.put(lang, byLang.get(lang) + 1);
                        }
                    }
                }
            }
        }

        int charactersTotal = 0;
        if (characters != null)
        {
            for (StoryCharacter character : characters)
            {
                if (character != null)
                {
                    charactersTotal++;
                }
            }
        }

        return new ProjectStats(blocksProcessed, blocksTotal, scenesTotal, scenesReviewed,
                charactersTotal, withOriginalAudio, byLang);
    }

    private static boolean pageExists(File folder, int projectId, int sceneId, String lang)
    {
        File page = new File(folder, AudioFileNames.scenePageFileName(projectId, sceneId, lang));
        return page.isFile() && page.length() > 0;
    }
}
