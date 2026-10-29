package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.annotation.ColorInt;
import androidx.core.content.ContextCompat;

import com.nimbusbg.audiobookcanvas.R;

import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * Every character is cast a colour, and that colour follows their lines
 * through review and playback. The colour is derived from the character's
 * name (no schema change), from a ten-hue harmonised palette that resolves per
 * light/dark theme.
 *
 * <p>Distinctness: a screen that knows the book's roster calls
 * {@link #registerRoster} first. The roster is ordered alphabetically (so every
 * screen derives the same order from the same cast) and its first ten names get
 * ten different slots; only an eleventh+ character, or a name never registered,
 * falls back to the name hash.</p>
 */
public final class CastColor
{
    private static final int[] SOLID = {
            R.color.cast_0, R.color.cast_1, R.color.cast_2, R.color.cast_3, R.color.cast_4,
            R.color.cast_5, R.color.cast_6, R.color.cast_7, R.color.cast_8, R.color.cast_9
    };
    private static final int[] CONTAINER = {
            R.color.cast_0_container, R.color.cast_1_container, R.color.cast_2_container,
            R.color.cast_3_container, R.color.cast_4_container, R.color.cast_5_container,
            R.color.cast_6_container, R.color.cast_7_container, R.color.cast_8_container,
            R.color.cast_9_container
    };
    private static final int[] ON_CONTAINER = {
            R.color.cast_0_on_container, R.color.cast_1_on_container, R.color.cast_2_on_container,
            R.color.cast_3_on_container, R.color.cast_4_on_container, R.color.cast_5_on_container,
            R.color.cast_6_on_container, R.color.cast_7_on_container, R.color.cast_8_on_container,
            R.color.cast_9_on_container
    };

    private static final String NARRATOR = "narrator";

    /** Slots assigned from the most recently registered roster (main thread only). */
    private static final Map<String, Integer> rosterSlots = new HashMap<String, Integer>();

    private CastColor() {}

    /**
     * Assigns distinct slots to the first ten names of the roster in alphabetical
     * order. Call with the book's full cast before binding character colours.
     */
    public static void registerRoster(Collection<String> characterNames)
    {
        rosterSlots.clear();
        if (characterNames == null)
        {
            return;
        }
        TreeSet<String> ordered = new TreeSet<String>();
        for (String name : characterNames)
        {
            String key = key(name);
            // The Narrator is drawn neutral, so it never takes a slot: screens that do
            // and don't list it must still agree on everyone else's colour.
            if (!key.isEmpty() && !NARRATOR.equals(key))
            {
                ordered.add(key);
            }
        }
        int slot = 0;
        for (String key : ordered)
        {
            rosterSlots.put(key, slot < SOLID.length ? slot : Math.floorMod(key.hashCode(), SOLID.length));
            slot++;
        }
    }

    /** Palette slot for a character name; case- and whitespace-insensitive. */
    public static int index(String characterName)
    {
        String key = key(characterName);
        Integer slot = rosterSlots.get(key);
        if (slot != null)
        {
            return slot;
        }
        return Math.floorMod(key.hashCode(), SOLID.length);
    }

    private static String key(String characterName)
    {
        return characterName == null ? "" : characterName.trim().toLowerCase(Locale.ROOT);
    }

    @ColorInt
    public static int solid(Context context, String characterName)
    {
        return ContextCompat.getColor(context, SOLID[index(characterName)]);
    }

    @ColorInt
    public static int onSolid(Context context)
    {
        return ContextCompat.getColor(context, R.color.on_cast);
    }

    @ColorInt
    public static int container(Context context, String characterName)
    {
        return ContextCompat.getColor(context, CONTAINER[index(characterName)]);
    }

    @ColorInt
    public static int onContainer(Context context, String characterName)
    {
        return ContextCompat.getColor(context, ON_CONTAINER[index(characterName)]);
    }

    /** Up to two initials for an avatar ("Elizabeth Bennet" → "EB"). */
    public static String initials(String characterName)
    {
        if (characterName == null || characterName.trim().isEmpty())
        {
            return "?";
        }
        String[] parts = characterName.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts)
        {
            if (part.isEmpty())
            {
                continue;
            }
            sb.appendCodePoint(Character.toUpperCase(part.codePointAt(0)));
            if (sb.length() >= 2 || parts.length == 1)
            {
                break;
            }
        }
        return sb.toString();
    }
}
