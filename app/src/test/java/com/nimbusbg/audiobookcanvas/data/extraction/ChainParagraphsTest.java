package com.nimbusbg.audiobookcanvas.data.extraction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The chain on a chunk whose paragraphs are known: the cast and the speakers pass read it paragraph by
 * paragraph, every other request and the output stay on the chunk's own segments.
 */
public class ChainParagraphsTest
{
    private static final String CHUNK = "The road was empty. Mira stopped.\n“We rest here,”\nshe said.\n“No.”\n"
            + "Tobin walked on. It rained.\n“Why?”";
    private static final int[] STARTS = {0, 20, 34, 60, 83, 94};

    private static List<ChainSegment> read()
    {
        return ChainSegment.inParagraphs(ChainSegment.of(CHUNK, "en_US"), STARTS);
    }

    @Test
    public void narrationIsCutWhereAParagraphStarts_andAnEmptyLineShowsIt()
    {
        assertEquals("the fixture's offsets", "“No.”", CHUNK.substring(60, 65));
        assertEquals("L0 (narration): The road was empty.\n\nL1 (narration): Mira stopped.\n\nL2 (speech): “We rest here,”\n"
                + "L3 (narration): she said.\n\nL4 (speech): “No.”\nL5 (narration): Tobin walked on.\n\n"
                + "L6 (narration): It rained.\n\nL7 (speech): “Why?”", ChainText.renderLines(read(), null));
    }

    @Test
    public void aSpeechOverTwoParagraphsStaysWhole_andItsTagStaysWithItsEnd()
    {
        String chunk = "“One. Two.”\nshe said.\n“Three.”";
        List<ChainSegment> segs = ChainSegment.inParagraphs(ChainSegment.of(chunk, "en_US"), new int[]{0, 6, 22});
        assertEquals("L0 (speech): “One. Two.”\nL1 (narration): she said.\n\nL2 (speech): “Three.”",
                ChainText.renderLines(segs, null));
    }

    @Test
    public void speakersComeBackOntoTheChunksOwnSegments()
    {
        List<ChainSegment> segs = ChainSegment.of(CHUNK, "en_US");
        List<String> onRead = new ArrayList<>();
        for (ChainSegment s : read()) { onRead.add(s.speech ? s.text : "Narrator"); }
        List<String> back = ChainSegment.speakersOnto(segs, read(), onRead);
        assertEquals(segs.size(), back.size());
        for (int k = 0; k < segs.size(); k++)
        {
            assertEquals(segs.get(k).speech ? segs.get(k).text : "Narrator", back.get(k));
        }
    }

    /** Runs the chain with a model that names people by the LINE it is shown; returns the output. */
    private static JsonObject run(int[] starts, List<String[]> sent) throws Exception
    {
        LlmClient model = (name, system, user, schema, seed, maxTokens) ->
        {
            sent.add(new String[]{name, system, user});
            switch (name)
            {
                case "cast":
                    return JsonParser.parseString("{\"cast\":[{\"canonical_name\":\"Mira\"},{\"canonical_name\":\"Tobin\"}]}")
                            .getAsJsonObject();
                case "speakers":
                    JsonObject o = new JsonObject();
                    for (String line : user.split("\n"))
                    {
                        if (line.contains("(speech): “No")) { o.addProperty(line.split(" ")[0], "Tobin"); }
                        else if (line.contains("(speech)")) { o.addProperty(line.split(" ")[0], "Mira"); }
                    }
                    return o;
                default:
                    return new JsonObject();
            }
        };
        return new ExtractionChain(model, SemanticVocabulary.KEYS).run(CHUNK, starts, "en_US", new ArrayList<>(), null, null);
    }

    private static String request(List<String[]> sent, String name)
    {
        for (String[] s : sent) { if (s[0].equals(name)) { return s[1] + "\n" + s[2]; } }
        throw new AssertionError("no " + name + " request");
    }

    @Test
    public void onlyCastAndSpeakersReadTheParagraphs_andTheOutputIsTheSame() throws Exception
    {
        List<String[]> plain = new ArrayList<>(), known = new ArrayList<>();
        JsonObject a = run(null, plain), b = run(STARTS, known);
        assertEquals("same answers, same output", a, b);
        JsonArray ner = b.getAsJsonArray("ner_block");
        assertEquals("Mira", ner.get(1).getAsJsonObject().get("canonical_name").getAsString());
        assertEquals("Tobin", ner.get(3).getAsJsonObject().get("canonical_name").getAsString());
        assertEquals("Mira", ner.get(5).getAsJsonObject().get("canonical_name").getAsString());
        for (String pass : new String[]{"profile", "scenes", "delivery"})
        {
            assertEquals(pass, request(plain, pass), request(known, pass));
        }
        String read = ChainText.renderLines(read(), null);
        for (String pass : new String[]{"cast", "speakers"})
        {
            assertTrue(pass, request(known, pass).contains("[Current chunk]\n" + read + "\n[Output]"));
            assertFalse(pass, request(plain, pass).contains("\n\nL"));
        }
        assertTrue(request(known, "speakers").contains("An empty line marks a new paragraph"));
        assertFalse(request(plain, "speakers").contains("An empty line"));
    }
}
