package com.nimbusbg.audiobookcanvas.data.repository;

import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.SpokenInput;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The orphan sweep of a per-line clip folder (Robolectric-tested over an in-memory database).
 *
 * <p><b>The live set is every project's, never one project's.</b> A clip's name is a digest of
 * what it sounds like and carries no project, and the folder
 * ({@code <external files>/<output_audiobook_path>/}) is shared by every project imported under
 * the same audiobook name (all of them, by default). So nothing on disk says whose a clip is,
 * and two projects may even share one. The only safe question is "does ANY project still
 * produce this name?", asked of ALL projects: also those stored under another folder name, so
 * no comparison of folder names (case, renames) can ever cost a clip.</p>
 *
 * <p><b>Cost:</b> the sweep runs before every scene job. It stops reading projects as soon as
 * every clip in the folder is claimed, and starts with the project the caller names (the job's
 * own, which most often claims them), so a folder without orphans costs what it did when only
 * one project was read, plus the projects that really have clips there. Only a folder that
 * holds an orphan reads every project, once: the orphan is then gone.</p>
 *
 * <p>Synchronous: call it on a background thread (a scene-job thread or the DB write executor).</p>
 */
final class LineClipSweeper
{
    private static final String TAG = "LineClipSweeper";

    /** {@code startWithProjectId} when there is no project to start with. */
    static final int NO_PROJECT = -1;

    /** The voice modes whose clips a project keeps live. */
    interface LiveModes
    {
        /** Asked on the sweeping thread: file probes at most. {@code bookLang} is the project's detected language, null if unknown. */
        Set<VoiceMode> forProject(int projectId, String bookLang);
    }

    private LineClipSweeper()
    {
    }

    /** A premium clip's staging file this old was left by a killed process, never by a live write. */
    static final long STALE_TEMP_MILLIS = 60L * 60 * 1000;

    /**
     * Pure: whether {@code name} is a premium clip's unique staging file ({@code premium-*.tmp},
     * {@code soniox-*.tmp}, see {@code PremiumHttp}) last written more than
     * {@link #STALE_TEMP_MILLIS} before {@code now}.
     */
    static boolean isStalePremiumTemp(String name, long lastModified, long now)
    {
        return name.endsWith(".tmp") && (name.startsWith("premium-") || name.startsWith("soniox-"))
                && now - lastModified > STALE_TEMP_MILLIS;
    }

    /**
     * Delete every audio file in {@code folder} that no CURRENT line of ANY project produces:
     * content-keyed clips no project claims, ALL legacy block-named clips, the obsolete
     * {@code .voice_mode} marker, and premium staging files a killed download left behind
     * ({@link #isStalePremiumTemp}). Scene pages are never touched.
     *
     * @param startWithProjectId the project to read first (a scene job's own), or
     *                           {@link #NO_PROJECT}; it only orders the work, never the result
     * @param modes              each project's live modes, asked once per project that is read
     * @return the number of files removed
     */
    static int sweep(AudiobookProjectDatabase database, File folder, int startWithProjectId,
                     LiveModes modes)
    {
        File[] files = folder.listFiles();
        if (files == null || files.length == 0)
        {
            return 0;
        }
        // The clips in the folder that no project has claimed yet. Whatever is left when every
        // project has been read is an orphan.
        Set<String> unclaimed = new HashSet<>();
        for (File f : files)
        {
            if (AudioFileNames.isClipFileName(f.getName()))
            {
                unclaimed.add(f.getName());
            }
        }
        if (!unclaimed.isEmpty())
        {
            for (ProjectWithMetadata project : startingWith(startWithProjectId,
                    database.projectWithMetadataDao().getAllProjectWithMetadataSync()))
            {
                claimLiveKeys(database, project, modes, unclaimed);
                if (unclaimed.isEmpty())
                {
                    break;
                }
            }
        }
        int removed = 0;
        long now = System.currentTimeMillis();
        for (File f : files)
        {
            String name = f.getName();
            boolean orphanClip = unclaimed.contains(name);
            boolean legacyClip = TextBlock.isLineAudioFileName(name);
            boolean staleMarker = VoicePreferences.CLIP_CACHE_MODE_MARKER.equals(name);
            boolean staleTemp = isStalePremiumTemp(name, f.lastModified(), now);
            if ((orphanClip || legacyClip || staleMarker || staleTemp) && f.delete())
            {
                removed++;
            }
        }
        if (removed > 0)
        {
            Log.d(TAG, "removed " + removed + " stale file(s) from " + folder.getName());
        }
        return removed;
    }

    /** {@code projects} with project {@code firstId} moved to the front (unchanged if absent). */
    private static List<ProjectWithMetadata> startingWith(int firstId, List<ProjectWithMetadata> projects)
    {
        List<ProjectWithMetadata> ordered = new ArrayList<>();
        if (projects != null)
        {
            for (ProjectWithMetadata p : projects)
            {
                if (p == null || p.project == null)
                {
                    continue;
                }
                if (p.project.getId() == firstId)
                {
                    ordered.add(0, p);
                }
                else
                {
                    ordered.add(p);
                }
            }
        }
        return ordered;
    }

    /**
     * Takes every clip name one project's lines produce out of {@code unclaimed}: per line and
     * live mode the original-language key (the project's OWN language + the line's own text)
     * plus, for each supported translation target, the translated key wherever a translation row
     * exists. Everything is the project's own: its language, roster, scenes (the Narrator→POV
     * redirect of the line's scene) and live modes. The voice does not depend on the language.
     */
    private static void claimLiveKeys(AudiobookProjectDatabase database, ProjectWithMetadata project,
                                      LiveModes modes, Set<String> unclaimed)
    {
        int projectId = project.project.getId();
        String bookLang = project.audiobookData != null ? project.audiobookData.getLanguage() : null;
        Set<VoiceMode> liveModes = modes.forProject(projectId, bookLang);
        List<CharacterLine> lines = database.characterLineDao()
                .getLinesInRangeSync(projectId, 0, Long.MAX_VALUE);
        if (lines == null || lines.isEmpty() || liveModes == null || liveModes.isEmpty())
        {
            return;
        }
        // One project-wide overlay load per supported target language (lineId → text).
        Map<String, Map<Integer, String>> translationsByLang = new HashMap<>();
        for (String targetLang : SceneAudioOrchestrator.TRANSLATION_TARGET_LANGS)
        {
            Map<Integer, String> byLineId = new HashMap<>();
            for (LineTranslation row : database.lineTranslationDao()
                    .getForRangeSync(projectId, 0, Long.MAX_VALUE, targetLang))
            {
                byLineId.put(row.getLineId(), row.getText());
            }
            translationsByLang.put(targetLang, byLineId);
        }
        Map<String, StoryCharacter> byName = SceneAudioOrchestrator.rosterByName(
                database.projectWithTextBlocksDao().getActiveCharactersForProjectSync(projectId));
        List<Scene> scenes = database.sceneDao().getScenesByProjectIdSync(projectId);
        for (CharacterLine line : lines)
        {
            Scene owner = SceneAudioOrchestrator.sceneContaining(scenes, line.getStartOffset());
            Scene scene = owner != null ? owner : new Scene(projectId, 0, 0, 0);
            for (VoiceMode mode : liveModes)
            {
                String modeKey = SceneAudioOrchestrator.clipModeKey(mode);
                String voice = SceneAudioOrchestrator.resolveVoice(line, scene, byName, mode);
                SpokenInput orig = SceneAudioOrchestrator.renderFor(mode, line, line.getLine(), false);
                unclaimed.remove(AudioFileNames.clipFileName(
                        modeKey, voice, bookLang, orig.text, orig.instructions));
                for (String targetLang : SceneAudioOrchestrator.TRANSLATION_TARGET_LANGS)
                {
                    String translated = translationsByLang.get(targetLang).get(line.getId());
                    if (translated != null)
                    {
                        SpokenInput tin = SceneAudioOrchestrator.renderFor(mode, line, translated, true);
                        unclaimed.remove(AudioFileNames.clipFileName(
                                modeKey, voice, targetLang, tin.text, tin.instructions));
                    }
                }
            }
            if (unclaimed.isEmpty())
            {
                return;
            }
        }
    }
}
