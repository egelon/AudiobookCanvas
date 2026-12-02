package com.nimbusbg.audiobookcanvas.data.analysis;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import java.nio.charset.StandardCharsets;

/**
 * Identity of an on-device generated sound: which cue it realizes, which generator made it, and
 * the seed it was made with.
 *
 * <p>A generated sound is shared by every scene of a book that asks for the same
 * {@code (role, semantic key, intensity tier)}, so that triple, as {@link #effectKey}, is what a
 * project's generated {@link AmbienceAsset} rows are deduplicated on. Pure: no Android or Room
 * calls.</p>
 */
public final class SoundGenKeys {

    private SoundGenKeys() {
        // no instances
    }

    /**
     * Everything that decides what a stored sound sounds like: model + weights revision, step count,
     * and the recipe version {@code pN}. Bump {@code pN} whenever a stored sound would come out
     * different: {@link SoundGenPrompts} changes a phrase or a template, or the generated length or
     * the post-processing chain changes. {@link #isCurrent} then marks every earlier sound stale, so
     * it is regenerated.
     *
     * <p>{@code p4}: phrases name no voice for a sound that is not one ("roaring", "howling",
     * "wailing", "mournful" are gone) and the forge bed is its fire, not the smithy. {@code p3}: a
     * bed (65.38 s) loops its steady part ({@link SoundGenAudio#steadyRegion}) only
     * when that is 20 s or longer, and its whole clip otherwise; no bed is refused or generated again
     * for lack of one. {@code p2} looped any steady part of 12 s or more, generated a bed with less a
     * second time with the next seed and then dropped it, which cost books their beds and left 13 s
     * cuts repeating. {@code p1} looped the whole 38.6 s clip.</p>
     */
    public static final String GENERATOR_ID = "sa3-sm-sfx-w8a8@30cb264/steps8/p4";

    /** The cue roles as used in keys and prompts: the cue's {@code role}, lower-cased. */
    public static final String ROLE_BED = "bed";
    public static final String ROLE_ONESHOT = "oneshot";

    /**
     * Intensity tier of a cue: 1 (low) for intensity 1–3, 2 (mid) for 4–6, 3 (high) for 7–10.
     * Values outside 1–10 are clamped.
     */
    public static int tier(int cueIntensity) {
        if (cueIntensity <= 3) {
            return 1;
        }
        if (cueIntensity <= 6) {
            return 2;
        }
        return 3;
    }

    /**
     * The dedup key stored in {@code AmbienceAsset.effect_key}, e.g. {@code "gen:bed:desert:3"}.
     *
     * @param role {@link #ROLE_BED} or {@link #ROLE_ONESHOT} (already lower-cased; not normalized
     *             here)
     */
    public static String effectKey(String role, String semanticKey, int tier) {
        return "gen:" + role + ":" + semanticKey + ":" + tier;
    }

    /**
     * The value stored in {@code AmbienceAsset.provenance}. The genre is recorded for reference
     * only: it is not part of the dedup key and does not make a sound stale.
     */
    public static String provenance(@Nullable String genre) {
        return GENERATOR_ID + "|genre=" + (genre == null ? "" : genre);
    }

    /** @return {@code true} if {@code a} was made by the current {@link #GENERATOR_ID}. */
    public static boolean isCurrent(@Nullable AmbienceAsset a) {
        if (a == null) {
            return false;
        }
        String provenance = a.getProvenance();
        return provenance != null && provenance.startsWith(GENERATOR_ID + "|");
    }

    /**
     * A stable, non-negative generation seed: FNV-1a 64 over the UTF-8 bytes of
     * {@code projectId + "|" + effectKey}, masked to 63 bits. The same cue in the same book always
     * gets the same sound; another book gets a different take.
     */
    public static long seed(int projectId, String effectKey) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : (projectId + "|" + effectKey).getBytes(StandardCharsets.UTF_8)) {
            hash ^= (b & 0xff);
            hash *= 0x100000001b3L;
        }
        return hash & Long.MAX_VALUE;
    }
}
