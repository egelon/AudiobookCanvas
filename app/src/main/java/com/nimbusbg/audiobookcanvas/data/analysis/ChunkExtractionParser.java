package com.nimbusbg.audiobookcanvas.data.analysis;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import com.nimbusbg.audiobookcanvas.data.network.CastMember;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;

import java.util.ArrayList;
import java.util.List;

/**
 * PURE splitter for the UNIFIED per-chunk extraction response
 * (see {@code GptApiRepository.extractChunk} + {@code ChunkExtractionResponseSchema}).
 *
 * <p>A single {@code gpt-6.2-sol} call returns four top-level sections at once —
 * {@code book_profile}, {@code cast}, {@code scene_breakdown} and {@code ner_block}.
 * This class cuts that one JSON object into those four pieces, delegating each piece
 * to the sub-parser that already owns its shape rather than re-modelling it here:
 *
 * <ul>
 *   <li>{@code book_profile} &rarr; a small {@link BookProfile} POJO (Gson).</li>
 *   <li>{@code cast} &rarr; a {@link CastUpdate} whose {@code characters} is the parsed
 *       {@code cast} array of {@link CastMember}s.</li>
 *   <li>{@code scene_breakdown} &rarr; re-wrapped into the {@code {"scenes":[...]}}
 *       envelope that {@link LlmSceneAnalyzer#parseChunkScenes} already consumes (the
 *       {@code scene_breakdown} items share that exact shape, incl. {@code sound_cues}),
 *       so byte-offset mapping / clamping is reused verbatim.</li>
 *   <li>{@code ner_block} &rarr; re-wrapped into the {@code {"characterLines":[...]}}
 *       string that {@code AudiobookRepository.persistNerResult} already consumes (it
 *       does {@code new Gson().fromJson(content, GptCompletion.class)}; the
 *       {@code ner_block} items share {@code GptCharacterLine}'s shape).</li>
 * </ul>
 *
 * <h3>Per-section isolation (parse-partial)</h3>
 * Each of the four sections is parsed in its OWN try/catch: one malformed section
 * never loses the other three. A section that is legitimately ABSENT (key missing or
 * JSON null — e.g. {@code ner_block} on the first call, or {@code book_profile} once
 * the genre is settled) is NOT a failure and leaves its field null/empty. A section
 * that is PRESENT but throws on parse is recorded in {@link Parsed#getFailedSections()}.
 *
 * <p>No Android, no Room, no IO — fully unit-testable on the JVM.
 */
public final class ChunkExtractionParser {

    private static final String ROOT = "<root>";
    private static final String BOOK_PROFILE = "book_profile";
    private static final String CAST = "cast";
    private static final String SCENE_BREAKDOWN = "scene_breakdown";
    private static final String NER_BLOCK = "ner_block";

    private ChunkExtractionParser() {
    }

    /**
     * Split {@code content} (the assistant's JSON object for one chunk) into its four
     * sections with per-section isolation. If the OUTER object itself is unparseable,
     * returns an empty {@link Parsed} with {@code failedSections == ["<root>"]}.
     *
     * @param content          the raw assistant JSON content string
     * @param chunkStartOffset absolute UTF-8 byte offset at which this chunk begins
     *                         (passed straight to {@link LlmSceneAnalyzer#parseChunkScenes})
     * @param lines            the current chunk's lines, 0-based, one per input line
     */
    public static Parsed parse(String content, long chunkStartOffset, List<String> lines) {
        Parsed out = new Parsed();
        Gson gson = new Gson();

        JsonObject root;
        try {
            root = JsonParser.parseString(content).getAsJsonObject();
        } catch (Exception ex) {
            // Outer object is not valid JSON / not an object: nothing is recoverable.
            out.failedSections.add(ROOT);
            return out;
        }

        // --- book_profile (absent is fine; present-but-bad is a failure) ------------
        if (isPresent(root, BOOK_PROFILE)) {
            try {
                out.bookProfile = gson.fromJson(root.get(BOOK_PROFILE), BookProfile.class);
            } catch (Exception ex) {
                out.failedSections.add(BOOK_PROFILE);
            }
        }

        // --- cast -> CastUpdate.characters ------------------------------------------
        if (isPresent(root, CAST)) {
            try {
                List<CastMember> members = gson.fromJson(
                        root.get(CAST), new TypeToken<List<CastMember>>() {
                        }.getType());
                CastUpdate cast = new CastUpdate();
                cast.setCharacters(members);
                out.cast = cast;
            } catch (Exception ex) {
                out.failedSections.add(CAST);
            }
        }

        // --- scene_breakdown -> {"scenes":[...]} envelope -> LlmSceneAnalyzer -------
        if (isPresent(root, SCENE_BREAKDOWN)) {
            try {
                // getAsJsonArray throws if scene_breakdown is present but not an array
                // (e.g. the number 42) -> recorded as a failed section, scenes stay empty.
                JsonArray sceneArray = root.getAsJsonArray(SCENE_BREAKDOWN);
                JsonObject envelope = new JsonObject();
                envelope.add("scenes", sceneArray);
                List<LlmSceneAnalyzer.ParsedScene> scenes =
                        LlmSceneAnalyzer.parseChunkScenes(envelope.toString(), chunkStartOffset, lines);
                out.scenes = scenes;
            } catch (Exception ex) {
                out.failedSections.add(SCENE_BREAKDOWN);
            }
        }

        // --- ner_block -> {"characterLines":[...]} string (persistNerResult shape) --
        if (isPresent(root, NER_BLOCK)) {
            try {
                JsonArray nerArray = root.getAsJsonArray(NER_BLOCK);
                JsonObject wrapper = new JsonObject();
                wrapper.add("characterLines", nerArray);
                out.nerContent = wrapper.toString();
            } catch (Exception ex) {
                out.failedSections.add(NER_BLOCK);
            }
        }

        return out;
    }

    /**
     * A key counts as "present" only when it exists AND is not JSON null. Absence is a
     * legitimate omission for several sections, not a parse failure.
     */
    private static boolean isPresent(JsonObject root, String key) {
        JsonElement el = root.get(key);
        return el != null && !el.isJsonNull();
    }

    // ------------------------------------------------------------------
    // Result
    // ------------------------------------------------------------------

    /**
     * The four split sections. Every field is independently populated; a null section
     * means it was absent or (if also listed in {@link #failedSections}) unparseable.
     * {@link #scenes} and {@link #failedSections} are never null.
     */
    public static final class Parsed {
        private BookProfile bookProfile;                          // nullable
        private CastUpdate cast;                                   // nullable
        private List<LlmSceneAnalyzer.ParsedScene> scenes = new ArrayList<>(); // never null
        private String nerContent;                                // nullable (persistNerResult-shaped JSON)
        private final List<String> failedSections = new ArrayList<>(); // never null

        /** {@code book_profile} section, or null if absent/unparseable. */
        public BookProfile getBookProfile() {
            return bookProfile;
        }

        /** {@code cast} section as a {@link CastUpdate}, or null if absent/unparseable. */
        public CastUpdate getCast() {
            return cast;
        }

        /** Parsed scenes from {@code scene_breakdown}; empty on absence/failure, never null. */
        public List<LlmSceneAnalyzer.ParsedScene> getScenes() {
            return scenes;
        }

        /**
         * {@code ner_block} re-wrapped as the exact JSON string
         * {@code AudiobookRepository.persistNerResult} consumes
         * ({@code {"characterLines":[ <ner_block items> ]}}, deserialized to
         * {@code GptCompletion}), or null if the section was absent/unparseable.
         */
        public String getNerContent() {
            return nerContent;
        }

        /**
         * Names of sections that were PRESENT but could not be parsed (or threw).
         * Contains the single sentinel {@code "<root>"} when the outer object itself
         * failed to parse. Never null.
         */
        public List<String> getFailedSections() {
            return failedSections;
        }
    }

    /**
     * The {@code book_profile} section: the book's language, title, author, a genre
     * guess with a confidence score and short reasoning, and the book-level narration
     * POV. snake_case JSON fields that do not match a Java identifier are mapped via
     * {@link SerializedName}.
     */
    public static final class BookProfile {
        private String language;
        private String title;
        private String author;
        private String genre;
        @SerializedName("genre_confidence")
        private double genreConfidence;
        @SerializedName("genre_reasoning")
        private String genreReasoning;
        @SerializedName("narration_pov")
        private String narrationPov;

        public String getLanguage() {
            return language;
        }

        public String getTitle() {
            return title;
        }

        public String getAuthor() {
            return author;
        }

        public String getGenre() {
            return genre;
        }

        public double getGenreConfidence() {
            return genreConfidence;
        }

        public String getGenreReasoning() {
            return genreReasoning;
        }

        /**
         * The book-level narration POV — one of {@code "first_person"},
         * {@code "third_person"} or {@code "mixed"} (the book alternates POV) — or
         * null when the field is absent or carries any other value (tolerant: an
         * old-style response without it, or a stray model value, is not a failure).
         */
        public String getNarrationPov() {
            if (narrationPov == null) {
                return null;
            }
            String pov = narrationPov.trim();
            if ("first_person".equals(pov) || "third_person".equals(pov) || "mixed".equals(pov)) {
                return pov;
            }
            return null;
        }
    }
}
