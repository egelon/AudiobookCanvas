package com.nimbusbg.audiobookcanvas.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * THE naming scheme for generated audio files (Phase 4 of the 2026-07-04 scene-anchored
 * plan) — every producer and consumer resolves names through here, never by hand.
 *
 * <p><b>Per-line clips are CONTENT-ADDRESSED:</b> {@code clip_<sha256/16B-hex>.mp3},
 * where the digest covers everything that changes what the clip SOUNDS like —
 * {@code voiceMode | resolvedVoice | lang | text | emotion}. Invalidation is therefore
 * automatic by construction: change a voice, the speaker's assignment, the text, the
 * emotion direction, the speech language, or the on-device/OpenAI switch, and the key
 * simply stops matching — no coupled purge calls. The old files become orphans, removed
 * by the GC sweep ({@code SceneAudioOrchestrator}). Existence == validity still holds.
 * Note the SPEAKER IDENTITY is deliberately NOT in the key: two characters sharing a
 * voice saying the same words produce the same audio, so they share one cached clip.</p>
 *
 * <p><b>Scene pages are DERIVED, not stored:</b> {@code <projectId>_scene_<sceneId>.mp3}
 * (replaces {@code TextBlock.generatedAudioPath}), or
 * {@code <projectId>_scene_<sceneId>_<lang>.mp3} for a translated page (Phase 6 — null/empty
 * lang = original language, unsuffixed). The player rebuilds the queue from scene order +
 * file existence, so no DB column is needed.</p>
 */
public final class AudioFileNames
{
    private static final char SEP = 0x1F; // unit separator — never occurs in book text
    private static final String BAKED_PREFIX = "baked_";

    private AudioFileNames()
    {
    }

    /**
     * The content-addressed clip filename for one spoken line. Null components are
     * normalized to the empty string (e.g. a Narrator line's null emotion), so a
     * null-vs-empty difference never splits the cache.
     */
    public static String clipFileName(String voiceMode, String voice, String lang,
                                      String text, String emotion)
    {
        String key = nz(voiceMode) + SEP + nz(voice) + SEP + nz(lang) + SEP
                + nz(text) + SEP + nz(emotion);
        return "clip_" + sha256Hex16(key) + ".mp3";
    }

    /** True iff {@code fileName} is a content-addressed clip name (for GC sweeps). */
    public static boolean isClipFileName(String fileName)
    {
        return fileName != null && fileName.matches("clip_[0-9a-f]{32}\\.mp3");
    }

    /**
     * The scene's baked page filename in the ORIGINAL book language — derived, never
     * persisted. (Kept exactly as-is: a device run already validated this name.)
     */
    public static String scenePageFileName(int projectId, int sceneId)
    {
        return projectId + "_scene_" + sceneId + ".mp3";
    }

    /**
     * The scene's baked page filename for a translation target language (Phase 6,
     * amendment D): {@code <projectId>_scene_<sceneId>_<lang>.mp3}. A null/empty
     * {@code lang} means the original book language and delegates to the unsuffixed
     * two-arg name, so both language versions coexist on disk.
     */
    public static String scenePageFileName(int projectId, int sceneId, String lang)
    {
        if (lang == null || lang.isEmpty())
        {
            return scenePageFileName(projectId, sceneId);
        }
        return projectId + "_scene_" + sceneId + "_" + lang + ".mp3";
    }

    /**
     * True iff {@code fileName} is ANY scene page of {@code projectId} — original-language
     * ({@code <projectId>_scene_<id>.mp3}) or lang-suffixed
     * ({@code <projectId>_scene_<id>_<lang>.mp3}).
     */
    public static boolean isScenePageFileName(int projectId, String fileName)
    {
        return fileName != null && fileName.matches(projectId + "_scene_\\d+(_\\w+)?\\.mp3");
    }

    /**
     * The name a page is baked under before it is published: the file the bake writes next to
     * the page, and the display name of the copy in the public Music folder.
     */
    public static String bakedPageFileName(String pageFileName)
    {
        return BAKED_PREFIX + pageFileName;
    }

    /**
     * True iff {@code fileName} is the bake output of ANY scene page of {@code projectId} in
     * the app's own folder ({@code baked_<page name>}; it stays there when the move to the
     * Music folder failed).
     */
    public static boolean isBakedPageFileName(int projectId, String fileName)
    {
        return fileName != null
                && fileName.matches(BAKED_PREFIX + projectId + "_scene_\\d+(_\\w+)?\\.mp3");
    }

    /**
     * True iff {@code displayName} is a copy of ANY scene page of {@code projectId} in the
     * public Music folder: {@code baked_<page name>}, or that name with the {@code " (n)"} the
     * media library adds before the extension when a page is baked again.
     */
    public static boolean isPublicPageCopyName(int projectId, String displayName)
    {
        return displayName != null && displayName.matches(
                BAKED_PREFIX + projectId + "_scene_\\d+(_\\w+)?( \\(\\d+\\))?\\.mp3");
    }

    private static String nz(String s)
    {
        return s == null ? "" : s;
    }

    /** First 16 bytes of SHA-256 over UTF-8, lowercase hex (32 chars). */
    private static String sha256Hex16(String input)
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (int i = 0; i < 16; i++)
            {
                hex.append(Character.forDigit((hash[i] >> 4) & 0xF, 16));
                hex.append(Character.forDigit(hash[i] & 0xF, 16));
            }
            return hex.toString();
        }
        catch (NoSuchAlgorithmException e)
        {
            // SHA-256 is mandatory on every Android/JVM; unreachable in practice.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
