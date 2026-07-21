package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JVM tests for {@link TranslationRepository}'s pure glossary JSON-merge helpers (Phase 6,
 * amendment D): the stored layout is one object keyed by language —
 * {@code {"bg_BG": {"Elena": "Елена"}, "fr_FR": {...}}} — merged first-rendering-wins.
 * No Room involved.
 */
public class TranslationRepositoryGlossaryTest {

    private static final String BG = "bg_BG";
    private static final String FR = "fr_FR";

    private static Map<String, String> additions(String... kv) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(kv[i], kv[i + 1]);
        }
        return map;
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    public void emptyState_createsTheLanguageMap() {
        String merged = TranslationRepository.mergeGlossaryJson(null, BG,
                additions("Elena", "Елена"));

        JsonObject root = parse(merged);
        assertTrue(root.has(BG));
        assertEquals("Елена", root.getAsJsonObject(BG).get("Elena").getAsString());
        // And the per-language read sees exactly that sub-object.
        assertEquals("Елена",
                parse(TranslationRepository.extractLangGlossary(merged, BG))
                        .get("Elena").getAsString());
    }

    @Test
    public void additions_mergeIntoTheExistingLanguageMap() {
        String stored = TranslationRepository.mergeGlossaryJson(null, BG,
                additions("Elena", "Елена"));

        String merged = TranslationRepository.mergeGlossaryJson(stored, BG,
                additions("Marcus", "Маркус"));

        JsonObject bg = parse(merged).getAsJsonObject(BG);
        assertEquals("Елена", bg.get("Elena").getAsString());
        assertEquals("Маркус", bg.get("Marcus").getAsString());
        assertEquals(2, bg.size());
    }

    @Test
    public void existingRendering_winsOnConflict() {
        String stored = TranslationRepository.mergeGlossaryJson(null, BG,
                additions("Elena", "Елена"));

        // A later scene proposes a different spelling — the first rendering must stick.
        String merged = TranslationRepository.mergeGlossaryJson(stored, BG,
                additions("Elena", "Элена", "Marcus", "Маркус"));

        JsonObject bg = parse(merged).getAsJsonObject(BG);
        assertEquals("Елена", bg.get("Elena").getAsString());
        assertEquals("Маркус", bg.get("Marcus").getAsString());
    }

    @Test
    public void otherLanguages_areUntouched() {
        String stored = TranslationRepository.mergeGlossaryJson(null, FR,
                additions("Elena", "Éléna"));

        String merged = TranslationRepository.mergeGlossaryJson(stored, BG,
                additions("Elena", "Елена"));

        JsonObject root = parse(merged);
        assertEquals("Éléna", root.getAsJsonObject(FR).get("Elena").getAsString());
        assertEquals("Елена", root.getAsJsonObject(BG).get("Elena").getAsString());
        // extract sees each language independently.
        assertEquals("{}", TranslationRepository.extractLangGlossary(merged, "de_DE"));
    }

    @Test
    public void malformedStoredJson_isTreatedAsEmpty_neverThrows() {
        String[] broken = {"not json at all", "{\"bg_BG\": ", "[1,2,3]", "42", "   "};
        for (String bad : broken) {
            assertEquals("{}", TranslationRepository.extractLangGlossary(bad, BG));

            String merged = TranslationRepository.mergeGlossaryJson(bad, BG,
                    additions("Elena", "Елена"));
            assertEquals("Елена",
                    parse(merged).getAsJsonObject(BG).get("Elena").getAsString());
        }
    }

    @Test
    public void langEntryOfWrongType_isReplacedByAProperMap() {
        // A corrupt per-language entry (string instead of object) must not throw or persist.
        String merged = TranslationRepository.mergeGlossaryJson("{\"bg_BG\": \"oops\"}", BG,
                additions("Elena", "Елена"));
        assertEquals("Елена", parse(merged).getAsJsonObject(BG).get("Elena").getAsString());
    }

    @Test
    public void nullOrEmptyAdditions_stillYieldALangMap() {
        String merged = TranslationRepository.mergeGlossaryJson(null, BG, null);
        assertTrue(parse(merged).getAsJsonObject(BG).entrySet().isEmpty());
        assertEquals("{}", TranslationRepository.extractLangGlossary(merged, BG));

        // Null keys/values inside additions are skipped, not persisted.
        Map<String, String> withNulls = new LinkedHashMap<>();
        withNulls.put("Elena", null);
        withNulls.put("", "x");
        String merged2 = TranslationRepository.mergeGlossaryJson(null, BG, withNulls);
        assertFalse(parse(merged2).getAsJsonObject(BG).has("Elena"));
        assertTrue(parse(merged2).getAsJsonObject(BG).entrySet().isEmpty());
    }
}
