package com.nimbusbg.audiobookcanvas.data.extraction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.ChunkExtractionParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The cloud chain's pure parts on synthetic text. Byte parity with the PC lab is checked separately against
 * a lab golden file (tools/llm_extraction/export_chain_golden.py), which quotes a real book and is never
 * committed.
 */
public class ExtractionChainTest
{
    private static JsonObject person(String name, String... aliases)
    {
        JsonObject o = new JsonObject();
        o.addProperty("canonical_name", name);
        o.add("aliases", ChainText.array(Arrays.asList(aliases)));
        o.addProperty("gender", "male");
        o.addProperty("age", "adult");
        return o;
    }

    private static List<ChainSegment> segs(Object... kindText)
    {
        List<ChainSegment> out = new ArrayList<>();
        for (int i = 0; i < kindText.length; i += 2)
        {
            out.add(new ChainSegment((Boolean) kindText[i], (String) kindText[i + 1], i / 2));
        }
        return out;
    }

    @Test
    public void dumpsWritesJsonLikePython()
    {
        JsonObject o = JsonParser.parseString("{\"a\":null,\"b\":[1,2.5,\"x\\\"y\"],\"c\":true}").getAsJsonObject();
        assertEquals("{\"a\": null, \"b\": [1, 2.5, \"x\\\"y\"], \"c\": true}", ChainText.dumps(o));
    }

    @Test
    public void labelsUseTheNameTheTextUsesAndNeverPronouns()
    {
        List<JsonObject> cast = Arrays.asList(person("Prince Arthas Menethil", "Arthas", "he"),
                person("Lady Jaina Proudmoore", "Jaina", "she"));
        Map<String, String> labels = ChainLabels.make(cast, "\"Wait,\" Jaina said. Arthas turned. Arthas ran.");
        assertEquals("Arthas", labels.get("Prince Arthas Menethil"));
        assertEquals("Jaina", labels.get("Lady Jaina Proudmoore"));
    }

    @Test
    public void choiceListTakesEveryFormTheChunkUsesAndDecodesItBack()
    {
        List<JsonObject> cast = Arrays.asList(person("Mrs. Walker"), person("Mrs. Miller"),
                person("George Wickham", "Mr. Wickham", "Wickham", "Captain Wickham"));
        List<ChainSegment> s = segs(true, "“Come in,”", false, "said Mrs. Walker to Mrs. Miller, while Wickham bowed.",
                true, "“Gladly.”");
        JsonArray choices = ChainPasses.speakers(s, cast, false).schema.getAsJsonObject("properties").getAsJsonObject("L0")
                .getAsJsonArray("enum");
        List<String> names = new ArrayList<>();
        for (JsonElement e : choices) { names.add(e.getAsString()); }
        assertTrue(names.contains("Mrs. Walker"));          // the canonical name, however the label is cut
        assertTrue(names.contains("Wickham"));              // an alias the chunk uses
        assertFalse(names.contains("Captain Wickham"));     // an alias it does not use stays out
        JsonObject reply = new JsonObject();
        reply.addProperty("L0", "Mrs. Walker");
        reply.addProperty("L2", "Wickham");
        List<String> out = ChainPasses.speakersDecode(s, reply, cast);
        assertEquals("Mrs. Walker", out.get(0));
        assertEquals("George Wickham", out.get(2));
    }

    @Test
    public void labelCountsWholeWordsNotLettersInsideAWord()
    {
        // 'Son' must not win on 'person' / 'Watson' / 'reason'
        List<JsonObject> cast = Arrays.asList(person("John Beaver", "Son", "Beaver"));
        String text = "No person had a reason to doubt Watson. Beaver came in. Beaver sat down.";
        assertEquals("Beaver", ChainLabels.make(cast, text).get("John Beaver"));
    }

    @Test
    public void nameTagAfterSpeechResolvesTheSpeaker()
    {
        List<JsonObject> cast = Arrays.asList(person("Anduin Lothar", "Lothar"), person("Uther"));
        List<ChainSegment> s = segs(true, "“Hold the line,”", false, "Lothar replied.");
        assertEquals("Anduin Lothar", ChainTags.resolve(s, cast).get(0));
    }

    @Test
    public void nameTagTakesTitlesAndTheAndTellsMrFromMrs()
    {
        List<JsonObject> cast = Arrays.asList(person("Mr. Bennet"), person("Mrs. Bennet"), person("The Mouse"));
        List<ChainSegment> s = segs(true, "“Nonsense!”", false, "cried Mrs. Bennet.",
                true, "“Is it?”", false, "Mr. Bennet replied.",
                true, "“I shall do nothing of the sort,”", false, "said the Mouse, getting up.");
        Map<Integer, String> fixed = ChainTags.resolve(s, cast);
        assertEquals("Mrs. Bennet", fixed.get(0));
        assertEquals("Mr. Bennet", fixed.get(2));
        assertEquals("The Mouse", fixed.get(4));
    }

    @Test
    public void nameBeforeAVerbIsNotAlwaysATag()
    {
        List<JsonObject> cast = Arrays.asList(person("Mrs. Elton"), person("Macdougal"));
        // narrative, not a tag; and a tag that introduces the NEXT quote
        List<ChainSegment> s = segs(true, "“Then she is no rule.”", false, "Mrs. Elton began to think she had been wrong.",
                true, "“Two more, please.”", false, "Macdougal said,", true, "“Coming up.”");
        assertTrue(ChainTags.resolve(s, cast).isEmpty());
    }

    @Test
    public void aBareNameSharedByTwoPeopleIsNotResolved()
    {
        List<JsonObject> cast = Arrays.asList(person("John Beaver", "John"), person("John Andrew"));
        List<ChainSegment> s = segs(true, "“I’m all right,”", false, "said John,");
        assertTrue(ChainTags.resolve(s, cast).isEmpty());
    }

    @Test
    public void pureTagContinuesTheSameSpeaker()
    {
        List<ChainSegment> s = segs(true, "“We ride,”", false, "he said,", true, "“at dawn.”");
        List<int[]> c = ChainTags.continuations(s);
        assertEquals(1, c.size());
        assertEquals(2, c.get(0)[0]);
        assertEquals(0, c.get(0)[1]);
        // either word order
        assertEquals(1, ChainTags.continuations(segs(true, "“Well,”", false, "said he,", true, "“That is all.”")).size());
    }

    @Test
    public void aTagThatEndsItsSentenceIsLeftToTheModel()
    {
        // the next quote may open a new paragraph with another speaker: the text cannot tell
        assertTrue(ChainTags.continuations(segs(true, "“Good night,”", false, "he breathed.", true, "“Good night.”")).isEmpty());
        // a finished quote, then a tag for the quote that follows
        assertTrue(ChainTags.continuations(segs(true, "“Stop.”", false, "Bill said,", true, "“Come on.”")).isEmpty());
    }

    @Test
    public void quotedWordInsideNarrationIsNarration()
    {
        List<ChainSegment> s = segs(false, "They called him the", true, "“Light’s Hope”", false, "after that.");
        assertEquals(Collections.singletonList(1), ChainTags.scareQuotes(s));
    }

    @Test
    public void aliasesNamingSomeoneElseOrPronounsAreDropped()
    {
        JsonObject m = person("Arthas", "Varian Wrynn", "she", "Prince Arthas", "the prince");
        JsonObject cleaned = ChainRoster.cleanAliases(m, Collections.singletonList("Varian Wrynn"));
        assertEquals(Arrays.asList("Prince Arthas", "the prince"), ChainText.strings(cleaned, "aliases"));
    }

    @Test
    public void castEntryIsSnappedToItsRosterName()
    {
        List<JsonObject> snapped = ChainRoster.snapToRoster(
                Collections.singletonList(person("Arthas Menethil")), Arrays.asList("Prince Arthas Menethil", "Uther"));
        assertEquals("Prince Arthas Menethil", ChainText.string(snapped.get(0), "canonical_name", ""));
        assertTrue(ChainText.strings(snapped.get(0), "aliases").contains("Arthas Menethil"));
    }

    @Test
    public void mergeKeepsAnUnrelatedFullNameAsItsOwnPerson()
    {
        Map<String, JsonObject> roster = ChainRoster.newRoster();
        roster.put("Jaina Proudmoore", person("Jaina Proudmoore", "Jaina"));
        // linked to Jaina only through the alias 'Jaina', but a full proper name with no shared name word
        ChainRoster.merge(roster, Collections.singletonList(person("Taretha Foxton", "Jaina")));
        assertTrue(roster.containsKey("Taretha Foxton"));
        assertEquals(2, roster.size());
    }

    @Test
    public void scenesDecodeMergesADoubleMarkedTransition()
    {
        List<ChainSegment> s = segs(false, "a", false, "b", false, "c", false, "d", false, "e");
        JsonObject data = JsonParser.parseString("{\"scenes\":[{\"start_line\":0},{\"start_line\":2},{\"start_line\":3}]}")
                .getAsJsonObject();
        List<JsonObject> out = ChainPasses.scenesDecode(s, data);
        assertEquals(2, out.size());
        assertEquals(0, out.get(0).get("start_line").getAsInt());
        assertEquals(3, out.get(1).get("start_line").getAsInt());
        assertEquals(2, out.get(0).get("end_line").getAsInt());
        assertEquals(4, out.get(1).get("end_line").getAsInt());
    }

    @Test
    public void soundDecodeBuildsProductionCues()
    {
        JsonObject data = JsonParser.parseString("{\"scene_1\":{\"place_bed\":{\"key\":\"forest\",\"intensity\":3,"
                + "\"prominence\":6,\"distance\":\"near\"},\"extra_bed\":[],\"mood\":\"dread\",\"oneshots\":["
                + "{\"key\":\"dread\",\"intensity\":2,\"prominence\":2,\"density_per_min\":1,\"distance\":\"far\"},"
                + "{\"key\":\"owl\",\"intensity\":2,\"prominence\":2,\"density_per_min\":2,\"distance\":\"far\"}]}}")
                .getAsJsonObject();
        JsonArray cues = ChainPasses.soundDecode(data, 1).get(0);
        assertEquals(3, cues.size());   // forest bed, dread mood bed, owl (a mood is never a oneshot)
        assertEquals("bed", cues.get(1).getAsJsonObject().get("role").getAsString());
        assertEquals(3, cues.get(1).getAsJsonObject().get("prominence").getAsInt());   // below the place bed
        assertEquals("owl", cues.get(2).getAsJsonObject().get("key").getAsString());
    }

    /** End to end on a fake model: the output parses with the app's real parser and covers every line. */
    @Test
    public void chainOutputParsesWithTheAppParser() throws IOException
    {
        String text = "The hall was cold.\n“Who goes there?”\nthe guard asked.\n“A friend,”\nArthas said.";
        LlmClient fake = (name, system, user, schema, seed, maxTokens) ->
        {
            switch (name)
            {
                case "profile":
                    return JsonParser.parseString("{\"book_profile\":{\"language\":\"en_US\",\"title\":\"T\",\"author\":\"A\","
                            + "\"genre\":\"fantasy\",\"genre_confidence\":0.5,\"genre_reasoning\":\"r\","
                            + "\"narration_pov\":\"third_person\"}}").getAsJsonObject();
                case "cast":
                    return JsonParser.parseString("{\"cast\":[{\"canonical_name\":\"Arthas\",\"aliases\":[],\"gender\":\"male\","
                            + "\"age\":\"young\",\"role\":\"protagonist\",\"prominence\":\"major\"},{\"canonical_name\":\"Guard\","
                            + "\"aliases\":[\"the guard\"],\"gender\":\"male\",\"age\":\"adult\",\"role\":\"other\","
                            + "\"prominence\":\"minor\"}]}").getAsJsonObject();
                case "speakers":
                    return JsonParser.parseString("{\"L1\":\"Guard\",\"L3\":\"Unknown\"}").getAsJsonObject();
                case "scenes":
                    return JsonParser.parseString("{\"scenes\":[{\"start_line\":0,\"description\":\"cold hall\",\"valence\":-0.2,"
                            + "\"arousal\":0.4,\"participants\":[\"Arthas\"],\"open_at_end\":false}]}").getAsJsonObject();
                case "sound":
                    return JsonParser.parseString("{\"scene_1\":{\"place_bed\":{\"key\":\"wind\",\"intensity\":3,"
                            + "\"prominence\":4,\"distance\":\"far\"},\"extra_bed\":[],\"mood\":\"none\",\"oneshots\":[]}}")
                            .getAsJsonObject();
                default:
                    JsonObject d = new JsonObject();
                    JsonObject props = schema.getAsJsonObject("properties");
                    for (String k : props.keySet())
                    {
                        d.add(k, JsonParser.parseString("{\"emotion\":\"wary\",\"mood\":\"stern\"}"));
                    }
                    return d;
            }
        };
        JsonObject out = new ExtractionChain(fake, SemanticVocabulary.KEYS)
                .run(text, "en_US", new ArrayList<>(), null, null);
        List<String> lines = Arrays.asList(text.split("\n", -1));
        ChunkExtractionParser.Parsed parsed = ChunkExtractionParser.parse(out.toString(), 0, lines);
        assertTrue(parsed.getFailedSections().toString(), parsed.getFailedSections().isEmpty());
        assertNotNull(parsed.getNerContent());
        assertEquals(1, parsed.getScenes().size());
        JsonArray ner = out.getAsJsonArray("ner_block");
        assertEquals(5, ner.size());
        assertEquals("Guard", ner.get(1).getAsJsonObject().get("canonical_name").getAsString());
        // 'Arthas said.' after the line: the name tag overrides the model's 'Unknown'
        assertEquals("Arthas", ner.get(3).getAsJsonObject().get("canonical_name").getAsString());
        assertEquals("stern", ner.get(3).getAsJsonObject().get("mood").getAsString());
        assertEquals("", ner.get(0).getAsJsonObject().get("mood").getAsString());
    }

    private static boolean hasEmptyEnum(JsonElement e)
    {
        if (e.isJsonArray())
        {
            for (JsonElement x : e.getAsJsonArray()) { if (hasEmptyEnum(x)) { return true; } }
            return false;
        }
        if (!e.isJsonObject()) { return false; }
        for (Map.Entry<String, JsonElement> x : e.getAsJsonObject().entrySet())
        {
            if (x.getKey().equals("enum") && x.getValue().getAsJsonArray().size() == 0) { return true; }
            if (hasEmptyEnum(x.getValue())) { return true; }
        }
        return false;
    }

    private static JsonObject participants(FakeChainModel.Sent scenes)
    {
        return scenes.schema.getAsJsonObject("properties").getAsJsonObject("scenes").getAsJsonObject("items")
                .getAsJsonObject("properties").getAsJsonObject("participants");
    }

    @Test
    public void aBookThatOpensWithNobodyInItAsksForScenesWithoutNames() throws IOException
    {
        // a foreword: no speech and no cast, so no name can be offered; an empty enum is refused by llama.cpp
        FakeChainModel model = new FakeChainModel(0, 1);
        JsonObject out = new ExtractionChain(model, SemanticVocabulary.KEYS).run(
                "NOTE\nThis book was written during the war.\nIts delay calls for a word of explanation.",
                "en_US", new ArrayList<>(), null, null);
        assertFalse(model.sent.isEmpty());
        for (FakeChainModel.Sent s : model.sent) { assertFalse(s.name, hasEmptyEnum(s.schema)); }
        JsonObject nobody = participants(model.sent("scenes").get(0));
        assertEquals(0, nobody.get("maxItems").getAsInt());
        assertEquals(1, out.getAsJsonArray("scene_breakdown").size());
        // a provider that does not enforce the limit: the name it made up is dropped
        JsonElement made = GeminiClient.snap(JsonParser.parseString("[\"The Author\"]"), nobody);
        assertEquals(0, made.getAsJsonArray().size());
    }

    @Test
    public void withACastTheScenesPassStillOffersItsNames() throws IOException
    {
        FakeChainModel model = new FakeChainModel(0, 1);
        new ExtractionChain(model, SemanticVocabulary.KEYS).run("The road was empty.", "en_US",
                Collections.singletonList(new ExtractionChain.Person("Arthas", new ArrayList<>(), "male", "adult")),
                null, null);
        JsonObject some = participants(model.sent("scenes").get(0));
        assertFalse(some.has("maxItems"));
        assertEquals("Arthas", some.getAsJsonObject("items").getAsJsonArray("enum").get(0).getAsString());
    }

    @Test
    public void salvageKeepsTheCompleteMembersOfACutReply()
    {
        JsonObject o = JsonSalvage.parseObject("{\"L0\": \"Arthas\", \"L2\": \"Jai");
        assertNotNull(o);
        assertEquals("Arthas", o.get("L0").getAsString());
        assertFalse(o.has("L2"));
        assertNull(JsonSalvage.parseObject("not json"));
    }

    @Test
    public void geminiRelaxDropsLongEnumsAndBoundsThenSnapBringsValuesBack()
    {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 50; i++) { many.add("key_" + i); }
        JsonObject schema = new JsonObject();
        JsonObject props = new JsonObject();
        props.add("k", ChainText.enumOf(many));
        JsonObject n = ChainText.type("integer");
        n.addProperty("minimum", 1);
        n.addProperty("maximum", 10);
        props.add("n", n);
        schema = ChainText.obj(props);
        JsonObject relaxed = GeminiClient.relax(schema, 40);
        assertFalse(relaxed.getAsJsonObject("properties").getAsJsonObject("k").has("enum"));
        assertFalse(relaxed.getAsJsonObject("properties").getAsJsonObject("n").has("maximum"));
        JsonElement snapped = GeminiClient.snap(JsonParser.parseString("{\"k\":\"key_7x\",\"n\":42}"), schema);
        assertEquals("key_7", snapped.getAsJsonObject().get("k").getAsString());
        assertEquals(10, snapped.getAsJsonObject().get("n").getAsInt());
    }
}
