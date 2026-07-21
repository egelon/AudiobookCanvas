package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure-JVM unit test for {@link SceneTranslationParser#parse(String, Set)}.
 *
 * <p>The per-scene translation call returns {@code translations} ({@code {id,text}}
 * per input line) plus {@code glossary_additions}. The parser enforces the
 * ALL-OR-NOTHING contract: {@code complete} only when every expected id carries a
 * non-blank translation and no unexpected ids appear; anything else is flagged in
 * {@code problems} so the caller rejects the whole scene (retry / ERROR) instead of
 * partially persisting. Malformed JSON must never throw.
 */
public class SceneTranslationParserTest {

    private static final Set<Integer> EXPECTED = new HashSet<>(Arrays.asList(10, 11, 12));

    /** A fully-valid response covering every expected id, with glossary additions. */
    private static final String FULL_JSON =
            "{\n" +
            "  \"translations\": [\n" +
            "    {\"id\": 10, \"text\": \"Здравей.\"},\n" +
            "    {\"id\": 11, \"text\": \"  — Кой е там? — попита Иван.  \"},\n" +
            "    {\"id\": 12, \"text\": \"Вратата се отвори бавно.\"}\n" +
            "  ],\n" +
            "  \"glossary_additions\": [\n" +
            "    {\"source\": \"Ivan Petrov\", \"rendering\": \"Иван Петров\"},\n" +
            "    {\"source\": \"the Ashen Keep\", \"rendering\": \"Пепелявата крепост\"}\n" +
            "  ]\n" +
            "}";

    @Test
    public void fullValidResponseIsCompleteWithTrimmedTexts() {
        SceneTranslationParser.Result result =
                SceneTranslationParser.parse(FULL_JSON, EXPECTED);

        assertTrue("every expected id translated -> complete", result.complete);
        assertTrue("valid response must have no problems", result.problems.isEmpty());

        assertEquals(3, result.translationsById.size());
        assertEquals("Здравей.", result.translationsById.get(10));
        assertEquals("texts must be trimmed",
                "— Кой е там? — попита Иван.", result.translationsById.get(11));
        assertEquals("Вратата се отвори бавно.", result.translationsById.get(12));
    }

    @Test
    public void missingExpectedIdIsIncomplete() {
        String json =
                "{\n" +
                "  \"translations\": [\n" +
                "    {\"id\": 10, \"text\": \"Здравей.\"},\n" +
                "    {\"id\": 11, \"text\": \"Втори ред.\"}\n" +
                "  ],\n" +
                "  \"glossary_additions\": []\n" +
                "}";

        SceneTranslationParser.Result result =
                SceneTranslationParser.parse(json, EXPECTED);

        assertFalse("id 12 missing -> incomplete", result.complete);
        // What DID come back is still parsed (the caller decides to reject the whole scene).
        assertEquals(2, result.translationsById.size());
        assertEquals("Здравей.", result.translationsById.get(10));
    }

    @Test
    public void blankTranslationTextIsIncomplete() {
        String json =
                "{\n" +
                "  \"translations\": [\n" +
                "    {\"id\": 10, \"text\": \"Здравей.\"},\n" +
                "    {\"id\": 11, \"text\": \"   \"},\n" +
                "    {\"id\": 12, \"text\": \"Вратата се отвори бавно.\"}\n" +
                "  ],\n" +
                "  \"glossary_additions\": []\n" +
                "}";

        SceneTranslationParser.Result result =
                SceneTranslationParser.parse(json, EXPECTED);

        assertFalse("blank text for id 11 -> incomplete", result.complete);
        assertFalse("blank translation never lands in the map",
                result.translationsById.containsKey(11));
        assertEquals(1, result.problems.size());
        assertTrue(result.problems.get(0).contains("11"));
    }

    @Test
    public void unexpectedIdIsDroppedWithProblemAndIncomplete() {
        String json =
                "{\n" +
                "  \"translations\": [\n" +
                "    {\"id\": 10, \"text\": \"Здравей.\"},\n" +
                "    {\"id\": 11, \"text\": \"Втори ред.\"},\n" +
                "    {\"id\": 12, \"text\": \"Трети ред.\"},\n" +
                "    {\"id\": 99, \"text\": \"Измислен ред.\"}\n" +
                "  ],\n" +
                "  \"glossary_additions\": []\n" +
                "}";

        SceneTranslationParser.Result result =
                SceneTranslationParser.parse(json, EXPECTED);

        assertFalse("an unexpected id appeared -> incomplete", result.complete);
        assertFalse("unexpected id must be dropped from the map",
                result.translationsById.containsKey(99));
        assertEquals("expected ids are still all parsed", 3, result.translationsById.size());
        assertEquals(1, result.problems.size());
        assertTrue("problem note names the dropped id", result.problems.get(0).contains("99"));
    }

    @Test
    public void glossaryAdditionsAreParsed() {
        SceneTranslationParser.Result result =
                SceneTranslationParser.parse(FULL_JSON, EXPECTED);

        assertEquals(2, result.glossaryAdditions.size());
        assertEquals("Иван Петров", result.glossaryAdditions.get("Ivan Petrov"));
        assertEquals("Пепелявата крепост", result.glossaryAdditions.get("the Ashen Keep"));
    }

    @Test
    public void emptyGlossaryAdditionsIsFine() {
        String json =
                "{\n" +
                "  \"translations\": [\n" +
                "    {\"id\": 10, \"text\": \"Здравей.\"},\n" +
                "    {\"id\": 11, \"text\": \"Втори ред.\"},\n" +
                "    {\"id\": 12, \"text\": \"Трети ред.\"}\n" +
                "  ],\n" +
                "  \"glossary_additions\": []\n" +
                "}";

        SceneTranslationParser.Result result =
                SceneTranslationParser.parse(json, EXPECTED);

        assertTrue("empty glossary_additions never blocks completeness", result.complete);
        assertTrue(result.glossaryAdditions.isEmpty());
        assertTrue(result.problems.isEmpty());
    }

    @Test
    public void malformedJsonIsIncompleteWithProblemAndNeverThrows() {
        SceneTranslationParser.Result result =
                SceneTranslationParser.parse("not json at all", EXPECTED);

        assertFalse(result.complete);
        assertEquals(1, result.problems.size());
        assertTrue(result.translationsById.isEmpty());
        assertTrue(result.glossaryAdditions.isEmpty());

        // Null / blank content and a null expected-id set are equally survivable.
        assertFalse(SceneTranslationParser.parse(null, EXPECTED).complete);
        assertFalse(SceneTranslationParser.parse("   ", EXPECTED).complete);
        SceneTranslationParser.Result nullExpected =
                SceneTranslationParser.parse(FULL_JSON, null);
        assertFalse("all response ids are unexpected against a null id set -> incomplete",
                nullExpected.complete);
        assertTrue(nullExpected.translationsById.isEmpty());
    }
}
