package com.nimbusbg.audiobookcanvas.data.analysis;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The richer (BYO-key) scene analysis source.
 *
 * <p>A dedicated scene-detection call (see {@code GptApiRepository.detectScenes} +
 * {@code SceneDetectionResponseSchema}) returns a top-level {@code scenes} array.
 * This class turns that array into {@link SceneDraft}s and carries an "open scene"
 * across chunk boundaries so a scene spanning two chunks becomes ONE {@code Scene}.
 *
 * <p><b>All decision logic here is PURE and unit-testable</b> (no Android, no Room,
 * no IO): the line&rarr;byte mapping ({@link #byteOffsetOfLine},
 * {@link #sceneByteSpan}), the JSON parse ({@link #parseChunkScenes}), and the
 * carry-forward merge ({@link #carryForward}). The ViewModel wiring that feeds chunk
 * results in and persists drafts via {@code SceneRepository} is thin glue.
 *
 * <h3>Conventions (load-bearing)</h3>
 * <ul>
 *   <li>Line indices are 0-based WITHIN the chunk (one per {@code [Input]} line).</li>
 *   <li>{@code end_line} is <b>INCLUSIVE</b>: a scene {@code [start_line, end_line]}
 *       covers from the first byte of {@code start_line} up to and including the
 *       {@code '\n'} terminating {@code end_line}; its byte end equals the start byte
 *       of {@code end_line+1} (the chunk's exclusive end for the last line). This keeps
 *       scene byte spans contiguous and consistent with the half-open
 *       {@code [start, end)} convention used by {@code readSpan}/{@code ChunkOffsets}.</li>
 *   <li>Offsets are ABSOLUTE UTF-8 byte offsets into the immutable per-project source:
 *       {@code chunk.start_offset + within-chunk byte offset}.</li>
 *   <li>The LLM supplies valence/arousal only; atmosphere families + intensity are
 *       derived at persist time by {@code SceneRepository} (Task 08).</li>
 * </ul>
 */
public final class LlmSceneAnalyzer {

    private LlmSceneAnalyzer() {
    }

    // ------------------------------------------------------------------
    // Line -> absolute byte-offset mapping (pure)
    // ------------------------------------------------------------------

    /**
     * Absolute UTF-8 byte offset of the START of line {@code lineIndex} within a chunk
     * that begins at {@code chunkStartOffset}. Lines are separated by a single
     * {@code '\n'}; the final line has no trailing separator. {@code lineIndex == size}
     * returns the chunk's exclusive end (no phantom trailing newline).
     */
    public static long byteOffsetOfLine(long chunkStartOffset, List<String> lines, int lineIndex) {
        long offset = chunkStartOffset;
        int last = lines.size() - 1;
        for (int j = 0; j < lineIndex && j < lines.size(); j++) {
            offset += utf8Length(lines.get(j));
            if (j < last) {
                offset += 1; // the '\n' separating this line from the next
            }
        }
        return offset;
    }

    /**
     * Absolute, half-open {@code [start, end)} byte span for a scene covering lines
     * {@code [startLineInclusive, endLineInclusive]} (end_line INCLUSIVE).
     */
    public static long[] sceneByteSpan(long chunkStartOffset, List<String> lines,
                                       int startLineInclusive, int endLineInclusive) {
        long start = byteOffsetOfLine(chunkStartOffset, lines, startLineInclusive);
        long end = byteOffsetOfLine(chunkStartOffset, lines, endLineInclusive + 1);
        return new long[]{start, end};
    }

    private static int utf8Length(String s) {
        if (s == null) {
            return 0;
        }
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    // ------------------------------------------------------------------
    // Parse (pure)
    // ------------------------------------------------------------------

    /**
     * Parse the {@code scenes} array out of the assistant's JSON content and map each
     * scene's 0-based {@code start_line}/{@code end_line} (inclusive end) to absolute
     * byte offsets via {@link #sceneByteSpan}. Returns one {@link ParsedScene} per
     * scene (a {@link SceneDraft} plus the carry-forward flags). Missing/empty
     * {@code scenes} (or unparseable JSON) yields an empty list — scene analysis is
     * additive and best-effort, never fatal to NER.
     */
    public static List<ParsedScene> parseChunkScenes(String json, long chunkStartOffset,
                                                     List<String> lines) {
        List<ParsedScene> result = new ArrayList<>();
        if (json == null || json.trim().isEmpty() || lines == null) {
            return result;
        }

        SceneEnvelope envelope;
        try {
            envelope = new Gson().fromJson(json, SceneEnvelope.class);
        } catch (Exception ex) {
            return result;
        }
        if (envelope == null || envelope.scenes == null) {
            return result;
        }

        int maxLine = lines.size() - 1;
        for (SceneJson s : envelope.scenes) {
            if (s == null) {
                continue;
            }
            // Clamp line indices into range and keep start <= end (defensive: the model
            // could emit a stray index; we never want an out-of-bounds byte span).
            int startLine = clamp(s.startLine, 0, Math.max(0, maxLine));
            int endLine = clamp(s.endLine, startLine, Math.max(0, maxLine));

            long[] span = sceneByteSpan(chunkStartOffset, lines, startLine, endLine);
            SceneDraft draft = new SceneDraft(
                    span[0], span[1], s.valence, s.arousal, s.description, s.participants, null);
            // Carry the raw genre-neutral cues verbatim (resolved to assets later); timed cues'
            // chunk-relative byte spans become absolute in the book.
            draft.setSoundCuesJson(s.soundCues == null ? null
                    : cuesInBook(s.soundCues, chunkStartOffset).toString());
            // The wire format uses "" for third-person scenes (strict schema, no
            // nullables); normalize so downstream only ever sees null-or-name.
            draft.setPovCharacter(normalizePovCharacter(s.povCharacter));
            result.add(new ParsedScene(draft, s.continuesOpen, s.openAtEnd));
        }
        return result;
    }

    /**
     * A scene's {@code sound_cues} with each cue's timing ({@link CueTiming}: {@code at}, {@code from},
     * {@code until}, UTF-8 byte spans in the chunk text, from the chain's timing pass) moved to absolute
     * book offsets. Other fields and untimed cues are unchanged; a non-array is returned as it is.
     */
    static com.google.gson.JsonElement cuesInBook(com.google.gson.JsonElement cues, long chunkStartOffset) {
        if (cues == null || !cues.isJsonArray()) {
            return cues;
        }
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        for (com.google.gson.JsonElement e : cues.getAsJsonArray()) {
            if (!e.isJsonObject()) {
                out.add(e);
                continue;
            }
            com.google.gson.JsonObject c = e.getAsJsonObject().deepCopy();
            CueTiming t = CueTiming.fromCue(c);
            c.remove("at");
            c.remove("from");
            c.remove("until");
            if (t != null) {
                com.google.gson.JsonObject abs = t.shifted(chunkStartOffset).toJsonObject();
                for (String k : abs.keySet()) {
                    c.add(k, abs.get(k));
                }
            }
            out.add(c);
        }
        return out;
    }

    /**
     * Trim the per-scene {@code pov_character} and normalize the empty string (the
     * schema's third-person convention) — and a missing field on an old-style
     * response — to null.
     */
    private static String normalizePovCharacter(String povCharacter) {
        if (povCharacter == null) {
            return null;
        }
        String trimmed = povCharacter.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int clamp(int v, int lo, int hi) {
        if (v < lo) {
            return lo;
        }
        if (v > hi) {
            return hi;
        }
        return v;
    }

    // ------------------------------------------------------------------
    // Open-scene carry-forward (pure)
    // ------------------------------------------------------------------

    /**
     * Resolve a chunk's parsed scenes against the open scene (if any) carried over from
     * the previous chunk, and compute (a) the scenes to persist for THIS chunk and
     * (b) the new open scene to carry forward.
     *
     * <p><b>Merge rule.</b> If this chunk has scenes AND its first scene flags
     * {@code continues_open=true} AND an {@code incoming} open scene exists, the first
     * scene is EXTENDED backward to {@code incoming.startOffset} (one merged scene
     * {@code [incoming.start, firstScene.end]}, V-A averaged, descriptions merged)
     * instead of emitting two scenes. The previous chunk already persisted the open
     * scene as a partial row; because {@code SceneRepository.persistScenes} is
     * idempotent (delete-overlapping-then-insert over the drafts' window), persisting
     * the merged scene replaces that partial row.
     *
     * <p>If the last scene flags {@code open_at_end=true}, it becomes the new open
     * scene; otherwise nothing is carried. An empty/absent chunk keeps carrying the
     * incoming open scene unchanged (so it survives a chunk that produced no scenes).
     *
     * <p>Carry-forward state lives in the ViewModel and is advanced only when a chunk
     * SUCCEEDS, so a chunk retry re-uses the same {@code incoming} open scene.
     */
    public static CarryResult carryForward(OpenScene incoming, List<ParsedScene> chunkScenes) {
        List<SceneDraft> toPersist = new ArrayList<>();

        if (chunkScenes == null || chunkScenes.isEmpty()) {
            // Nothing produced this chunk — keep carrying whatever was open.
            return new CarryResult(toPersist, incoming);
        }

        for (ParsedScene ps : chunkScenes) {
            toPersist.add(ps.draft);
        }

        boolean firstContinues = chunkScenes.get(0).continuesOpen;
        if (incoming != null && firstContinues) {
            SceneDraft first = toPersist.get(0);
            double mergedValence = (incoming.valence + first.getValence()) / 2.0;
            double mergedArousal = (incoming.arousal + first.getArousal()) / 2.0;
            String mergedDescription = mergeDescriptions(incoming.description, first.getDescription());
            SceneDraft merged = new SceneDraft(
                    incoming.startOffset, first.getEndOffset(),
                    mergedValence, mergedArousal, mergedDescription,
                    first.getParticipantNames(), first.getParticipantIds());
            // Scene content/cues come from the current chunk's first scene; preserve them. The
            // stored earlier part's TIMED cues are merged in on persist (SceneRepository).
            merged.setSoundCuesJson(first.getSoundCuesJson());
            merged.setContinuationFrom(first.getStartOffset());
            merged.setPovCharacter(first.getPovCharacter());
            toPersist.set(0, merged);
        }
        // If incoming != null but the first scene does NOT continue it, the open scene
        // is closed: it was already persisted in its own chunk, so we simply drop it.

        OpenScene newOpen = null;
        ParsedScene last = chunkScenes.get(chunkScenes.size() - 1);
        if (last.openAtEnd) {
            SceneDraft lastDraft = toPersist.get(toPersist.size() - 1);
            newOpen = new OpenScene();
            newOpen.startOffset = lastDraft.getStartOffset();
            newOpen.endOffset = lastDraft.getEndOffset();
            newOpen.description = lastDraft.getDescription();
            newOpen.valence = lastDraft.getValence();
            newOpen.arousal = lastDraft.getArousal();
        }

        return new CarryResult(toPersist, newOpen);
    }

    private static String mergeDescriptions(String a, String b) {
        boolean aEmpty = a == null || a.trim().isEmpty();
        boolean bEmpty = b == null || b.trim().isEmpty();
        if (aEmpty) {
            return bEmpty ? null : b;
        }
        if (bEmpty) {
            return a;
        }
        if (a.equals(b)) {
            return a;
        }
        return a + " " + b;
    }

    // ------------------------------------------------------------------
    // Value holders
    // ------------------------------------------------------------------

    /** A parsed scene: the byte-mapped {@link SceneDraft} plus its carry-forward flags. */
    public static final class ParsedScene {
        public final SceneDraft draft;
        public final boolean continuesOpen;
        public final boolean openAtEnd;

        public ParsedScene(SceneDraft draft, boolean continuesOpen, boolean openAtEnd) {
            this.draft = draft;
            this.continuesOpen = continuesOpen;
            this.openAtEnd = openAtEnd;
        }
    }

    /** Mutable holder for the scene carried across a chunk boundary. */
    public static final class OpenScene {
        public int sceneId = -1;
        public long startOffset;
        public long endOffset;
        public String description;
        public double valence;
        public double arousal;
    }

    /** Result of {@link #carryForward}: scenes to persist now + the new open scene. */
    public static final class CarryResult {
        public final List<SceneDraft> toPersist;
        public final OpenScene openScene;

        public CarryResult(List<SceneDraft> toPersist, OpenScene openScene) {
            this.toPersist = toPersist;
            this.openScene = openScene;
        }
    }

    // ------------------------------------------------------------------
    // Gson DTOs for the scenes array (snake_case JSON via @SerializedName)
    // ------------------------------------------------------------------

    private static final class SceneEnvelope {
        List<SceneJson> scenes;
    }

    private static final class SceneJson {
        @SerializedName("start_line")
        int startLine;
        @SerializedName("end_line")
        int endLine;
        double valence;
        double arousal;
        String primary;     // parsed but unused — atmosphere is derived from V-A at persist
        String secondary;   // parsed but unused
        String description;
        List<String> participants;
        // Captured RAW (not into a DTO) so we can re-serialize the genre-neutral
        // semantic cues verbatim onto SceneDraft; resolved to assets in a later phase.
        @SerializedName("sound_cues")
        com.google.gson.JsonElement soundCues;
        @SerializedName("pov_character")
        String povCharacter;
        @SerializedName("continues_open")
        boolean continuesOpen;
        @SerializedName("open_at_end")
        boolean openAtEnd;
    }
}
