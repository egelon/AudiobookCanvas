package com.nimbusbg.audiobookcanvas.data.extraction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.ChunkExtractionParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;
import com.nimbusbg.audiobookcanvas.data.network.ChunkExtractionResponseSchema;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The sound pass against a model's context window (finding F9: on the phone its request was 15,027
 * tokens in a 16,384 window, 874 s, reply cut at {@code context_full}). The pass gives every scene the
 * whole input lines it touches, so scenes that start inside ONE line each bring that line along. A model
 * with a window gets only requests that fit; a model without one, and any request that fits, gets the
 * lab's request unchanged.
 */
public class SoundBudgetTest
{
    /** The on-device model's window ({@code LocalGemmaFactory.CONTEXT_TOKENS}). */
    private static final int PHONE_WINDOW = 16384;

    /** One line of {@code units} narration + speech pairs, about 18 tokens each: the chunk of the F9 run. */
    private static String oneLineStory(int units)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= units; i++)
        {
            if (i > 1) { sb.append(' '); }
            sb.append("Rain hammered the pines near milestone ").append(i)
                    .append(". \"We should rest here tonight,\" said Mira.");
        }
        return sb.toString();
    }

    /** {@code lines} narration lines of about 75 tokens each: every line is one segment. */
    private static String manyLines(int lines)
    {
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= lines; i++)
        {
            StringBuilder sb = new StringBuilder();
            for (int j = 1; j <= 5; j++)
            {
                sb.append("Milestone ").append(i).append(" stood crooked beside the lantern road, part ").append(j)
                        .append(". ");
            }
            out.add(sb.toString().trim());
        }
        return String.join("\n", out);
    }

    private static JsonObject prod()
    {
        JsonObject wrapped = JsonParser.parseString(new ChunkExtractionResponseSchema().getSchema()).getAsJsonObject();
        return wrapped.has("schema") ? wrapped.getAsJsonObject("schema") : wrapped;
    }

    private static final class Notes implements ExtractionChain.Progress
    {
        final List<String> notes = new ArrayList<>();

        @Override public void onPass(String pass, int done, int total) { }

        @Override public void onNote(String note) { notes.add(note); }
    }

    private static JsonObject run(FakeChainModel model, String chunk, ExtractionChain.Progress progress) throws IOException
    {
        return new ExtractionChain(model, SemanticVocabulary.KEYS).run(chunk, "en_US", new ArrayList<>(), null, progress);
    }

    private static String bedOfScene(JsonObject out, int scene)
    {
        JsonArray cues = out.getAsJsonArray("scene_breakdown").get(scene).getAsJsonObject().getAsJsonArray("sound_cues");
        return cues.size() == 0 ? null : cues.get(0).getAsJsonObject().get("key").getAsString();
    }

    private static int count(String text, String part)
    {
        int n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) { n++; }
        return n;
    }

    /** The lab's request for the scenes the fake model answers: what a model without a window must get. */
    private static ChainPasses.Req labRequest(String chunk, int sceneCount)
    {
        List<ChainSegment> segs = ChainSegment.of(chunk, "en_US");
        List<JsonObject> scenes = ChainPasses.scenesDecode(segs, FakeChainModel.scenesReply(segs.size(), sceneCount));
        return ChainPasses.sound(Arrays.asList(chunk.split("\n", -1)), scenes, "fantasy", SemanticVocabulary.KEYS, prod());
    }

    private static void assertSame(ChainPasses.Req want, FakeChainModel.Sent got)
    {
        assertEquals(want.system, got.system);
        assertEquals(want.user, got.user);
        assertEquals(ChainText.dumps(want.schema), ChainText.dumps(got.schema));
    }

    // ---- F9: scenes that start inside one input line ---------------------------------------

    @Test
    public void scenesInsideOneLine_onAModelWithAWindow_askOnlyTheSceneThatSurvives() throws IOException
    {
        String chunk = oneLineStory(84);
        assertEquals("one input line", 1, chunk.split("\n", -1).length);
        ChainPasses.Req lab = labRequest(chunk, 8);
        int labTokens = ChainBudget.soundRequestTokens(lab.system, lab.user, 8);
        System.out.println("F9 shape: chunk " + ChainBudget.estimateTokens(chunk) + " tokens, 8 scenes in one line; the "
                + "lab's sound request: prompt " + (ChainBudget.estimateTokens(lab.system) + ChainBudget.estimateTokens(lab.user))
                + " tokens (cl100k), planned with reply " + labTokens + " of " + PHONE_WINDOW);
        assertFalse("the fixture overflows the phone's window", ChainBudget.fits(labTokens, PHONE_WINDOW));

        FakeChainModel model = new FakeChainModel(PHONE_WINDOW, 8);
        Notes notes = new Notes();
        JsonObject out = run(model, chunk, notes);

        List<FakeChainModel.Sent> sound = model.sent("sound");
        for (FakeChainModel.Sent s : sound)
        {
            System.out.println("F9 shape: sent a sound request of " + s.scenesAsked() + " scene(s), planned "
                    + s.soundRequestTokens() + " of " + PHONE_WINDOW);
            assertTrue("a sound request of " + s.soundRequestTokens() + " tokens does not fit " + PHONE_WINDOW,
                    ChainBudget.fits(s.soundRequestTokens(), PHONE_WINDOW));
        }
        // The app maps scenes by input line: only the first of the eight survives, and only it is asked.
        assertEquals(1, sound.size());
        assertEquals(1, sound.get(0).scenesAsked());
        assertEquals("the line is sent once", 1, count(sound.get(0).user, "near milestone 45."));
        assertEquals(1, out.getAsJsonArray("scene_breakdown").size());
        assertEquals(FakeChainModel.bedOf(0), bedOfScene(out, 0));
        assertEquals("the over-window request is reported once", 1, notes.notes.size());
        ChunkExtractionParser.Parsed parsed = ChunkExtractionParser.parse(out.toString(), 0, Arrays.asList(chunk.split("\n", -1)));
        assertTrue(parsed.getFailedSections().toString(), parsed.getFailedSections().isEmpty());
        assertEquals(1, parsed.getScenes().size());
    }

    // ---- scenes on their own lines that do not fit together --------------------------------

    @Test
    public void scenesOnTheirOwnLines_overTheWindow_areAskedInBatchesThatFit() throws IOException
    {
        String chunk = manyLines(12);
        int window = 2800;
        ChainPasses.Req lab = labRequest(chunk, 6);
        assertFalse("the fixture overflows the window",
                ChainBudget.fits(ChainBudget.soundRequestTokens(lab.system, lab.user, 6), window));

        FakeChainModel model = new FakeChainModel(window, 6);
        JsonObject out = run(model, chunk, null);

        List<FakeChainModel.Sent> sound = model.sent("sound");
        assertTrue("more than one request", sound.size() > 1);
        int asked = 0;
        for (FakeChainModel.Sent s : sound)
        {
            assertTrue("a sound request of " + s.soundRequestTokens() + " tokens does not fit " + window,
                    ChainBudget.fits(s.soundRequestTokens(), window));
            assertTrue("each batch numbers its scenes from 1", s.user.contains("[scene_1] "));
            assertEquals("the lab's system prompt", lab.system, s.system);
            asked += s.scenesAsked();
        }
        assertEquals("every scene is asked exactly once", 6, asked);
        assertTrue("batches hold as many scenes as fit", sound.size() < 6);
        assertEquals(6, out.getAsJsonArray("scene_breakdown").size());
        for (int k = 0; k < 6; k++) { assertEquals("scene " + k, FakeChainModel.bedOf(k), bedOfScene(out, k)); }
    }

    @Test
    public void aSceneThatCannotFitAlone_isNotSent_andTheChunkStillFinishes() throws IOException
    {
        String chunk = oneLineStory(84);
        FakeChainModel model = new FakeChainModel(1500, 8);
        Notes notes = new Notes();
        JsonObject out = run(model, chunk, notes);

        assertEquals("no request that cannot fit is sent", 0, model.sent("sound").size());
        assertEquals(1, out.getAsJsonArray("scene_breakdown").size());
        assertEquals("the scene has no sounds", null, bedOfScene(out, 0));
        assertFalse("it is reported", notes.notes.isEmpty());
        assertEquals("the passes after it still run", 1, model.sent("delivery").size());
    }

    // ---- parity: what fits is the lab's request, byte for byte -----------------------------

    @Test
    public void aModelWithoutAWindow_getsTheLabsOneRequest_whateverItsSize() throws IOException
    {
        String chunk = oneLineStory(84);
        FakeChainModel model = new FakeChainModel(0, 8);
        Notes notes = new Notes();
        run(model, chunk, notes);

        assertEquals(1, model.sent("sound").size());
        assertSame(labRequest(chunk, 8), model.sent("sound").get(0));
        assertEquals(8, model.sent("sound").get(0).scenesAsked());
        assertTrue(notes.notes.isEmpty());
    }

    @Test
    public void aRequestThatFitsTheWindow_isTheLabsRequest_alsoWithScenesInOneLine() throws IOException
    {
        String chunk = oneLineStory(84);
        ChainPasses.Req lab = labRequest(chunk, 3);
        assertTrue("the fixture fits", ChainBudget.fits(ChainBudget.soundRequestTokens(lab.system, lab.user, 3), PHONE_WINDOW));
        FakeChainModel model = new FakeChainModel(PHONE_WINDOW, 3);
        Notes notes = new Notes();
        run(model, chunk, notes);

        assertEquals(1, model.sent("sound").size());
        assertSame(lab, model.sent("sound").get(0));
        assertTrue(notes.notes.isEmpty());
    }

    // ---- the budget's arithmetic ------------------------------------------------------------

    @Test
    public void budget_countsThePromptWithAMarginAndTheReplyPerScene()
    {
        String system = "You are a book-processing extractor.", user = oneLineStory(10);
        int counted = ChainBudget.estimateTokens(system) + ChainBudget.estimateTokens(user);
        assertTrue("about 18 tokens a unit", counted > 150 && counted < 260);
        int prompt = ChainBudget.promptTokens(system, user);
        assertEquals((int) Math.ceil(counted * 1.10) + 64, prompt);
        assertEquals(prompt + 3 * ChainBudget.SOUND_REPLY_TOKENS_PER_SCENE, ChainBudget.soundRequestTokens(system, user, 3));
        assertEquals(0, ChainBudget.estimateTokens(""));
        assertEquals(0, ChainBudget.estimateTokens(null));
    }

    @Test
    public void budget_fitsUpToTheWindow_andAlwaysWithoutOne()
    {
        assertTrue(ChainBudget.fits(16384, 16384));
        assertFalse(ChainBudget.fits(16385, 16384));
        assertTrue("no window", ChainBudget.fits(1000000, 0));
        // F9 as measured on the phone: 15,027 prompt tokens and eight scenes' replies.
        assertFalse(ChainBudget.fits(15027 + 8 * ChainBudget.SOUND_REPLY_TOKENS_PER_SCENE, PHONE_WINDOW));
    }

    @Test
    public void keptScenes_areTheScenesAssembleKeeps()
    {
        String chunk = manyLines(3) + "\n" + oneLineStory(20);   // lines 0..2, then one line with many segments
        List<ChainSegment> segs = ChainSegment.of(chunk, "en_US");
        int first = 0;
        while (segs.get(first).inputLine < 3) { first++; }
        // Scenes: line 0, line 2, and three inside line 3.
        JsonObject data = JsonParser.parseString("{\"scenes\":[{\"start_line\":0},{\"start_line\":2},{\"start_line\":"
                + (first + 2) + "},{\"start_line\":" + (first + 8) + "},{\"start_line\":" + (first + 14) + "}]}").getAsJsonObject();
        List<JsonObject> scenes = ChainPasses.scenesDecode(segs, data);
        assertEquals(5, scenes.size());
        List<Integer> kept = ChainPasses.keptScenes(scenes);
        // Scene 1 ends in line 3 (where scene 2 starts), so the three scenes inside line 3 are all dropped.
        assertEquals(Arrays.asList(0, 1), kept);
        for (int k = 0; k < scenes.size(); k++) { scenes.get(k).add("sound_cues", new JsonArray()); }
        List<String> speakers = new ArrayList<>();
        for (int k = 0; k < segs.size(); k++) { speakers.add(ChainText.NARRATOR); }
        JsonObject out = ChainPasses.assemble(segs, 4, new JsonObject(), new ArrayList<>(), speakers, scenes,
                new java.util.HashMap<>());
        assertEquals(kept.size(), out.getAsJsonArray("scene_breakdown").size());
    }
}
