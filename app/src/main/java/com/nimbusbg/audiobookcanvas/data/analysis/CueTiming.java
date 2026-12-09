package com.nimbusbg.audiobookcanvas.data.analysis;

import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * WHERE in the text a sound cue is heard, from the chain's sound-timing pass: optional fields of a
 * {@code sound_cues} item, all UTF-8 BYTE spans {@code [start, end]} of the sentence that describes the
 * moment (both ends kept: the render picks the point).
 * <ul>
 *   <li>{@code at} (a one-shot): the sentences it is heard at, one fire each. An EMPTY {@code at} means the
 *       timing pass looked and found no moment for it: it is played sparsely, at random
 *       ({@code SoundscapeSelector.UNTIMED_ONESHOT_MAX_PER_MIN}).</li>
 *   <li>{@code from} / {@code until} (a layered bed): the sentence it starts at / stops at; absent = it
 *       plays from the scene's start / to its end.</li>
 * </ul>
 * The chain writes them relative to the chunk text; {@code LlmSceneAnalyzer} stores them absolute in the
 * book (the scene's {@code sound_cues_json}), and the selection carries them onto the {@code sceneLayer}
 * row ({@code timing_json}). A cue without any of them (a failed timing pass, a pass that did not fit, a book
 * made before this) is untimed: a bed plays the whole scene, a one-shot is placed at random at its cue's own
 * density, as before the timing pass existed. Immutable.
 */
public final class CueTiming {

    private final List<long[]> at;
    private final boolean atGiven;
    @Nullable private final long[] from;
    @Nullable private final long[] until;

    private CueTiming(List<long[]> at, boolean atGiven, @Nullable long[] from, @Nullable long[] until) {
        this.at = Collections.unmodifiableList(at);
        this.atGiven = atGiven;
        this.from = from;
        this.until = until;
    }

    /** The one-shot's moments (never null; empty when none was found or none was asked). */
    public List<long[]> getAt() { return at; }

    /** True when the cue carried an {@code at} list, possibly empty: the timing pass looked at this one-shot. */
    public boolean isAtGiven() { return atGiven; }

    @Nullable public long[] getFrom() { return from; }

    @Nullable public long[] getUntil() { return until; }

    /**
     * The timing of a cue JSON object ({@code at}, {@code from}, {@code until}); null when it has none. An
     * {@code at} ARRAY counts even when empty (or when all its spans are malformed). A span is two
     * non-negative integers, start &lt;= end; a malformed one is ignored.
     */
    @Nullable
    public static CueTiming fromCue(@Nullable JsonObject cue) {
        if (cue == null) {
            return null;
        }
        List<long[]> at = new ArrayList<>();
        JsonElement a = cue.get("at");
        boolean atGiven = a != null && a.isJsonArray();
        if (atGiven) {
            for (JsonElement e : a.getAsJsonArray()) {
                long[] s = span(e);
                if (s != null) {
                    at.add(s);
                }
            }
        }
        long[] from = span(cue.get("from"));
        long[] until = span(cue.get("until"));
        if (!atGiven && from == null && until == null) {
            return null;
        }
        return new CueTiming(at, atGiven, from, until);
    }

    /** Parses {@link #toJson()}'s output; null for null, blank or malformed text. */
    @Nullable
    public static CueTiming fromJson(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement e = JsonParser.parseString(json);
            return e.isJsonObject() ? fromCue(e.getAsJsonObject()) : null;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    /** {@code {"at": [[a, b], ...], "from": [a, b], "until": [a, b]}}, absent fields left out. */
    public String toJson() {
        return toJsonObject().toString();
    }

    public JsonObject toJsonObject() {
        JsonObject o = new JsonObject();
        if (atGiven) {
            JsonArray arr = new JsonArray();
            for (long[] s : at) {
                arr.add(pair(s));
            }
            o.add("at", arr);
        }
        if (from != null) {
            o.add("from", pair(from));
        }
        if (until != null) {
            o.add("until", pair(until));
        }
        return o;
    }

    /** Every span moved by {@code delta} bytes (the chain's chunk-relative spans + the chunk's start). */
    public CueTiming shifted(long delta) {
        List<long[]> moved = new ArrayList<>();
        for (long[] s : at) {
            moved.add(new long[]{s[0] + delta, s[1] + delta});
        }
        return new CueTiming(moved, atGiven,
                from == null ? null : new long[]{from[0] + delta, from[1] + delta},
                until == null ? null : new long[]{until[0] + delta, until[1] + delta});
    }

    private static JsonArray pair(long[] s) {
        JsonArray a = new JsonArray();
        a.add(s[0]);
        a.add(s[1]);
        return a;
    }

    @Nullable
    private static long[] span(@Nullable JsonElement e) {
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() != 2) {
            return null;
        }
        JsonArray a = e.getAsJsonArray();
        try {
            if (!a.get(0).isJsonPrimitive() || !a.get(1).isJsonPrimitive()
                    || !a.get(0).getAsJsonPrimitive().isNumber() || !a.get(1).getAsJsonPrimitive().isNumber()) {
                return null;
            }
            long s = a.get(0).getAsLong(), t = a.get(1).getAsLong();
            return s >= 0 && s <= t ? new long[]{s, t} : null;
        } catch (RuntimeException notANumber) {
            return null;
        }
    }
}
