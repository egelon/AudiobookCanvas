package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.network.CastMember;
import com.nimbusbg.audiobookcanvas.data.network.GptCompletion;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit test for {@link ChunkExtractionParser#parse(String, long, List)}.
 *
 * <p>The unified per-chunk extraction call returns four top-level sections at once
 * ({@code book_profile}, {@code cast}, {@code scene_breakdown}, {@code ner_block}).
 * The parser must (a) split all four when valid, (b) survive a malformed section in
 * isolation — the parse-partial contract — and (c) treat a legitimately absent
 * section (e.g. {@code ner_block} on the first call) as a non-failure. The
 * {@code nerContent} string it emits must deserialize into a {@code GptCompletion}
 * (exactly what {@code AudiobookRepository.persistNerResult} consumes).
 */
public class ChunkExtractionParserTest {

    private static final List<String> LINES = Arrays.asList(
            "Hello there.",   // 12 bytes
            "Иван каза.",     // 18 bytes (Cyrillic)
            "Bye.");          // 4 bytes

    private static final long CHUNK_START = 100L;

    /** A fully-valid response with all four sections populated. */
    private static final String FULL_JSON =
            "{\n" +
            "  \"book_profile\": {\n" +
            "    \"language\":\"en_US\",\"title\":\"The Duel\",\"author\":\"A. Writer\",\n" +
            "    \"genre\":\"fantasy\",\"genre_confidence\":0.72,\"genre_reasoning\":\"swords and magic\"\n" +
            "  },\n" +
            "  \"cast\": [\n" +
            "    {\"canonical_name\":\"Ivan Petrov\",\"aliases\":[\"Иван\",\"Ivan\"],\"gender\":\"male\",\n" +
            "     \"age\":\"adult\",\"role\":\"protagonist\",\"prominence\":\"major\"},\n" +
            "    {\"canonical_name\":\"Maria\",\"aliases\":[\"Maria\"],\"gender\":\"female\",\n" +
            "     \"age\":\"young\",\"role\":\"ally\",\"prominence\":\"secondary\"}\n" +
            "  ],\n" +
            "  \"scene_breakdown\": [\n" +
            "    {\"start_line\":0,\"end_line\":1,\"valence\":0.5,\"arousal\":0.8,\n" +
            "     \"description\":\"a clash\",\"participants\":[\"Ivan Petrov\"],\n" +
            "     \"continues_open\":false,\"open_at_end\":true,\n" +
            "     \"sound_cues\":[{\"key\":\"sword_clash\",\"role\":\"oneshot\",\"intensity\":3,\n" +
            "        \"prominence\":2,\"density_per_min\":4,\"distance\":\"near\"}]},\n" +
            "    {\"start_line\":2,\"end_line\":2,\"valence\":-0.3,\"arousal\":0.2,\n" +
            "     \"description\":\"quiet\",\"participants\":[],\n" +
            "     \"continues_open\":false,\"open_at_end\":false,\"sound_cues\":[]}\n" +
            "  ],\n" +
            "  \"ner_block\": [\n" +
            "    {\"line\":\"Hello there.\",\"character\":\"Narrator\",\"surface_form\":\"Narrator\",\n" +
            "     \"canonical_name\":\"Narrator\",\"is_new_entity\":false,\"confidence\":0.9},\n" +
            "    {\"line\":\"Иван каза.\",\"character\":\"Ivan Petrov\",\"surface_form\":\"Иван\",\n" +
            "     \"canonical_name\":\"Ivan Petrov\",\"is_new_entity\":false,\"confidence\":0.95}\n" +
            "  ]\n" +
            "}";

    @Test
    public void parsesAllFourSectionsFromAValidResponse() {
        ChunkExtractionParser.Parsed parsed =
                ChunkExtractionParser.parse(FULL_JSON, CHUNK_START, LINES);

        assertTrue("valid response must have no failed sections",
                parsed.getFailedSections().isEmpty());

        // book_profile
        ChunkExtractionParser.BookProfile bp = parsed.getBookProfile();
        assertNotNull(bp);
        assertEquals("en_US", bp.getLanguage());
        assertEquals("The Duel", bp.getTitle());
        assertEquals("A. Writer", bp.getAuthor());
        assertEquals("fantasy", bp.getGenre());
        assertEquals(0.72, bp.getGenreConfidence(), 1e-9);
        assertEquals("swords and magic", bp.getGenreReasoning());

        // cast -> CastUpdate.characters
        assertNotNull(parsed.getCast());
        List<CastMember> members = parsed.getCast().getCharacters();
        assertNotNull(members);
        assertEquals(2, members.size());
        assertEquals("Ivan Petrov", members.get(0).getCanonical_name());
        assertEquals(Arrays.asList("Иван", "Ivan"), members.get(0).getAliases());
        assertEquals("male", members.get(0).getGender());
        assertEquals("protagonist", members.get(0).getRole());
        assertEquals("major", members.get(0).getProminence());
        assertEquals("Maria", members.get(1).getCanonical_name());

        // scene_breakdown -> reused LlmSceneAnalyzer byte-offset mapping
        List<LlmSceneAnalyzer.ParsedScene> scenes = parsed.getScenes();
        assertEquals(2, scenes.size());
        SceneDraft d0 = scenes.get(0).draft;
        assertEquals(LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 0), d0.getStartOffset());
        assertEquals(LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 2), d0.getEndOffset());
        assertEquals(0.5, d0.getValence(), 1e-9);
        assertEquals(0.8, d0.getArousal(), 1e-9);
        assertFalse(scenes.get(0).continuesOpen);
        assertTrue(scenes.get(0).openAtEnd);
        // sound_cues carried through verbatim onto the draft.
        assertNotNull(d0.getSoundCuesJson());
        assertTrue(d0.getSoundCuesJson().contains("sword_clash"));

        // ner_block -> persistNerResult-shaped {"characterLines":[...]} string
        assertNotNull(parsed.getNerContent());
        GptCompletion completion = new Gson().fromJson(parsed.getNerContent(), GptCompletion.class);
        assertNotNull(completion);
        assertNotNull(completion.getCharacterLines());
        assertEquals(2, completion.getCharacterLines().size());
        assertEquals("Hello there.", completion.getCharacterLines().get(0).getLine());
        assertEquals("Ivan Petrov", completion.getCharacterLines().get(1).getCanonical_name());
        assertEquals("Иван", completion.getCharacterLines().get(1).getSurface_form());
    }

    /**
     * Parse-partial: a VALID cast and ner_block but a MALFORMED scene_breakdown
     * (the number 42 instead of an array) must still yield the cast + ner and record
     * only {@code "scene_breakdown"} as failed.
     */
    @Test
    public void malformedSceneBreakdownIsIsolatedFromCastAndNer() {
        String json =
                "{\n" +
                "  \"cast\": [\n" +
                "    {\"canonical_name\":\"Ivan Petrov\",\"aliases\":[\"Иван\"],\"gender\":\"male\",\n" +
                "     \"age\":\"adult\",\"role\":\"protagonist\",\"prominence\":\"major\"}\n" +
                "  ],\n" +
                "  \"scene_breakdown\": 42,\n" +
                "  \"ner_block\": [\n" +
                "    {\"line\":\"Hello there.\",\"character\":\"Narrator\",\"surface_form\":\"Narrator\",\n" +
                "     \"canonical_name\":\"Narrator\",\"is_new_entity\":false,\"confidence\":0.9}\n" +
                "  ]\n" +
                "}";

        ChunkExtractionParser.Parsed parsed =
                ChunkExtractionParser.parse(json, CHUNK_START, LINES);

        // Only scene_breakdown failed.
        assertEquals(Arrays.asList("scene_breakdown"), parsed.getFailedSections());

        // Cast survived.
        assertNotNull(parsed.getCast());
        assertNotNull(parsed.getCast().getCharacters());
        assertEquals(1, parsed.getCast().getCharacters().size());
        assertEquals("Ivan Petrov", parsed.getCast().getCharacters().get(0).getCanonical_name());

        // NER survived and is still persistNerResult-shaped.
        assertNotNull(parsed.getNerContent());
        GptCompletion completion = new Gson().fromJson(parsed.getNerContent(), GptCompletion.class);
        assertEquals(1, completion.getCharacterLines().size());

        // Scenes are empty (not partially populated) because the section failed.
        assertTrue(parsed.getScenes().isEmpty());
    }

    /**
     * First-call case: an ABSENT {@code ner_block} yields null nerContent WITHOUT being
     * flagged as failed (absence is a legitimate omission, not a parse error).
     */
    @Test
    public void absentNerBlockYieldsNullNerAndIsNotFlaggedFailed() {
        String json =
                "{\n" +
                "  \"book_profile\": {\n" +
                "    \"language\":\"en_US\",\"title\":\"The Duel\",\"author\":\"A. Writer\",\n" +
                "    \"genre\":\"fantasy\",\"genre_confidence\":0.4,\"genre_reasoning\":\"early guess\"\n" +
                "  },\n" +
                "  \"cast\": [],\n" +
                "  \"scene_breakdown\": []\n" +
                "}";

        ChunkExtractionParser.Parsed parsed =
                ChunkExtractionParser.parse(json, CHUNK_START, LINES);

        assertNull("absent ner_block must leave nerContent null", parsed.getNerContent());
        assertFalse("absent ner_block must NOT be a failed section",
                parsed.getFailedSections().contains("ner_block"));
        assertTrue("no section was malformed", parsed.getFailedSections().isEmpty());

        // The sections that WERE present still parsed.
        assertNotNull(parsed.getBookProfile());
        assertNotNull(parsed.getCast());
        assertTrue(parsed.getCast().getCharacters().isEmpty());
        assertTrue(parsed.getScenes().isEmpty());
    }

    /**
     * A JSON-null section (explicit {@code null}) is also treated as absent, not failed.
     */
    @Test
    public void jsonNullSectionIsTreatedAsAbsent() {
        String json = "{\"book_profile\": null, \"cast\": null, " +
                "\"scene_breakdown\": null, \"ner_block\": null}";

        ChunkExtractionParser.Parsed parsed =
                ChunkExtractionParser.parse(json, CHUNK_START, LINES);

        assertTrue(parsed.getFailedSections().isEmpty());
        assertNull(parsed.getBookProfile());
        assertNull(parsed.getCast());
        assertNull(parsed.getNerContent());
        assertTrue(parsed.getScenes().isEmpty());
    }

    /**
     * If the OUTER object itself is unparseable, everything is null/empty and the single
     * sentinel {@code "<root>"} is the only failed section.
     */
    @Test
    public void unparseableRootYieldsRootSentinelOnly() {
        ChunkExtractionParser.Parsed parsed =
                ChunkExtractionParser.parse("not json at all", CHUNK_START, LINES);

        assertEquals(Arrays.asList("<root>"), parsed.getFailedSections());
        assertNull(parsed.getBookProfile());
        assertNull(parsed.getCast());
        assertNull(parsed.getNerContent());
        assertTrue(parsed.getScenes().isEmpty());
    }
}
