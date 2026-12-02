package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.util.AudioFileNames;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.File;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Removes the audio a deleted project leaves on the device (Robolectric-tested through
 * {@code AudiobookRepository}'s delete methods, {@code ProjectDeleteCleanupTest}), and the line
 * clips of one book when the user clears its cache ({@code ClearAudioCacheTest}).
 *
 * <p>Everything here is matched by the project's id in the file NAME, in the project's own
 * folder only, and the folder is shared with other projects: a name is this project's only when
 * the whole name says so ({@link AudioFileNames}; project 1 never matches project 13's files).
 * Nothing here throws: a step that fails is logged and the next one still runs.</p>
 *
 * <p>Synchronous: call it on a background thread. Everything but the cache clear runs AFTER
 * the project's rows are deleted.</p>
 */
final class ProjectAudioCleanup
{
    private static final String TAG = "ProjectAudioCleanup";

    /** One audio file in the public Music collection, as the media library lists it. */
    static final class PublicAudio
    {
        final long id;
        final String displayName;
        /** The library's own form, e.g. {@code Music/AudiobookCanvas/New Audiobook/}. */
        final String relativePath;

        PublicAudio(long id, String displayName, String relativePath)
        {
            this.id = id;
            this.displayName = displayName;
            this.relativePath = relativePath;
        }
    }

    /**
     * The public Music collection, through the API the app writes its page copies with (the
     * media library; production: {@link MediaStorageRepository}). Both methods may throw: a
     * caller must expect a file that is gone or that the app may not delete.
     */
    interface PublicMusic
    {
        /**
         * The audio files the app can see under {@code Music/<musicSubDir>/}. It may answer with
         * more (deeper folders, similar names): the caller decides which are its own.
         */
        List<PublicAudio> listPublicAudio(String musicSubDir);

        /** True when the file was removed. */
        boolean deletePublicAudio(PublicAudio file);
    }

    private ProjectAudioCleanup()
    {
    }

    /**
     * Remove everything the DELETED projects {@code ids} left on the device: each one's baked
     * pages ({@link #removePages}), its generated and ElevenLabs sounds
     * ({@link SoundGenRepository#deleteProjectFiles}, {@link ElevenLabsSoundRepository#deleteProjectFiles})
     * and, once per folder, the line clips no
     * remaining project needs ({@link #sweepClips}). The copy of the imported book stays.
     *
     * <p>Call it AFTER the rows are gone. It has two callers, and may run twice for one project,
     * also at the same time (every step only removes, so a second run finds nothing): the
     * delete itself ({@code AudiobookRepository}), and a scene job that finds its project
     * deleted when it ends ({@code SceneAudioOrchestrator}), for what that job wrote after the
     * delete had cleaned up.</p>
     *
     * @param folderNames each project's {@code output_audiobook_path}, read while its row was
     *                    still there. A project without an entry has no known folder: only its
     *                    generated and ElevenLabs sounds are removed, nothing is guessed for the rest
     */
    static void removeAudioOfDeletedProjects(Context context, AudiobookProjectDatabase database,
                                             PublicMusic music, List<Integer> ids,
                                             Map<Integer, String> folderNames)
    {
        try
        {
            File appExternalDir = context.getExternalFilesDir(null);
            // Swept once per folder, after every project of this delete is gone from the database.
            Set<String> clipFolders = new LinkedHashSet<>();
            for (Integer id : ids)
            {
                String folderName = folderNames.get(id);
                if (folderName != null && appExternalDir != null)
                {
                    removePages(appExternalDir, music, id, folderName);
                    clipFolders.add(folderName);
                }
                SoundGenRepository.deleteProjectFiles(context, id);
                ElevenLabsSoundRepository.deleteProjectFiles(context, id);
            }
            for (String folderName : clipFolders)
            {
                sweepClips(database, new File(appExternalDir, folderName));
            }
        }
        catch (RuntimeException e)
        {
            Log.w(TAG, "audio of deleted project(s) " + ids + " not fully removed: " + e);
        }
    }

    /**
     * Delete the deleted project's baked pages: the pages and any bake output left in
     * {@code <appExternalDir>/<folderName>/}, and the copies in the public
     * {@code Music/AudiobookCanvas/<folderName>/}.
     */
    static void removePages(File appExternalDir, PublicMusic music, int projectId, String folderName)
    {
        try
        {
            removeAppFolderPages(new File(appExternalDir, folderName), projectId);
        }
        catch (RuntimeException e)
        {
            Log.w(TAG, "project " + projectId + ": pages not removed: " + e);
        }
        try
        {
            removePublicCopies(music, projectId, folderName);
        }
        catch (RuntimeException e)
        {
            // The media library could not be read (no volume, a provider error).
            Log.w(TAG, "project " + projectId + ": Music copies not removed: " + e);
        }
    }

    /**
     * Delete the line clips in {@code folder} that no REMAINING project needs. The folder is
     * shared and clips are content-addressed, so this is the all-projects sweep
     * ({@link LineClipSweeper}), and it keeps a remaining project's clips under EVERY voice
     * engine: a delete must not cost another book a clip its next job would reuse, whatever
     * engine is selected by then.
     */
    static void sweepClips(AudiobookProjectDatabase database, File folder)
    {
        sweepClipsNoOtherProjectNeeds(database, folder, LineClipSweeper.NO_PROJECT);
    }

    /**
     * Delete the line clips in {@code folder} that no project OTHER than {@code projectId}
     * needs: the same sweep, in which that one project keeps nothing. It is "clear this book's
     * audio cache" for a project that still has its rows, and the delete's own sweep when
     * nobody is left out ({@link LineClipSweeper#NO_PROJECT}: the rows are gone already). Like
     * every sweep it also removes the clips no project produces at all, the legacy block-named
     * clips and the old voice-mode marker; pages are never touched.
     *
     * @return the number of files removed
     */
    static int sweepClipsNoOtherProjectNeeds(AudiobookProjectDatabase database, File folder, int projectId)
    {
        try
        {
            return LineClipSweeper.sweep(database, folder, LineClipSweeper.NO_PROJECT,
                    (id, bookLang) -> id == projectId
                            ? EnumSet.noneOf(VoiceMode.class)
                            : EnumSet.allOf(VoiceMode.class));
        }
        catch (RuntimeException e)
        {
            Log.w(TAG, "clips in " + folder.getName() + " not swept: " + e);
            return 0;
        }
    }

    private static void removeAppFolderPages(File folder, int projectId)
    {
        File[] files = folder.listFiles();
        if (files == null)
        {
            return;
        }
        for (File f : files)
        {
            String name = f.getName();
            boolean own = AudioFileNames.isScenePageFileName(projectId, name)
                    || AudioFileNames.isBakedPageFileName(projectId, name);
            if (own && f.isFile() && !f.delete())
            {
                Log.w(TAG, "could not delete " + f);
            }
        }
    }

    private static void removePublicCopies(PublicMusic music, int projectId, String folderName)
    {
        String subDir = MediaStorageRepository.musicSubDir(folderName);
        String ownDir = normalized(Environment.DIRECTORY_MUSIC + "/" + subDir);
        List<PublicAudio> listed = music.listPublicAudio(subDir);
        if (listed == null)
        {
            return;
        }
        for (PublicAudio file : listed)
        {
            // Decided here, on the whole name and the whole folder: the library's own filter
            // is a LIKE, in which '_' matches any character.
            if (file == null || !AudioFileNames.isPublicPageCopyName(projectId, file.displayName)
                    || !ownDir.equalsIgnoreCase(normalized(file.relativePath)))
            {
                continue;
            }
            try
            {
                if (!music.deletePublicAudio(file))
                {
                    Log.d(TAG, "already gone: " + file.displayName);
                }
            }
            catch (RuntimeException e)
            {
                // Not this app's file any more (SecurityException after a reinstall), or gone.
                Log.w(TAG, "could not delete Music copy " + file.displayName + ": " + e);
            }
        }
    }

    /** A relative folder path without the slashes around it, '/'-separated. */
    private static String normalized(String relativePath)
    {
        String p = relativePath == null ? "" : relativePath.replace('\\', '/');
        int start = 0;
        int end = p.length();
        while (start < end && p.charAt(start) == '/')
        {
            start++;
        }
        while (end > start && p.charAt(end - 1) == '/')
        {
            end--;
        }
        return p.substring(start, end);
    }
}
