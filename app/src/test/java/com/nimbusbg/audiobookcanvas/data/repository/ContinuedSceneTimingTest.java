package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.ChunkExtractionParser;
import com.nimbusbg.audiobookcanvas.data.analysis.LlmSceneAnalyzer;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;
import com.nimbusbg.audiobookcanvas.util.SceneTiler;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Timed sound anchors across the byte seam, on Bulgarian text: the chain's chunk-relative byte spans become
 * absolute book offsets on parse ({@code ChunkExtractionParser} → {@code LlmSceneAnalyzer.cuesInBook}), and a
 * scene continued into the next chunk keeps the earlier part's anchors ({@code carryForward} marks it,
 * {@link SceneRepository#mergeContinuedCues} merges it) even after a tiling pass moved the stored scene's start.
 * Every stored span must read back, from the book's bytes, as the sentence it was given for.
 */
public class ContinuedSceneTimingTest
{
    private static final String PREFIX = "Глава първа\n\n";
    private static final List<String> CHUNK1 = Arrays.asList(
            "Вратата на кулата се отвори със скърцане и студът нахлу вътре.",
            "Някой почука три пъти по тежкото дърво.",
            "Джейкъб остави фенера на масата и се заслуша.");
    private static final List<String> CHUNK2 = Arrays.asList(
            "Отново се чу почукване, този път по-силно и нетърпеливо.",
            "Навън заваля дъжд и забарабани по покрива на кулата.");

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static String book() { return PREFIX + String.join("\n", CHUNK1) + "\n" + String.join("\n", CHUNK2); }

    /** The chunk-relative byte span of line {@code i} of a chunk, as the chain writes it. */
    private static JsonArray span(List<String> lines, int i)
    {
        int start = 0;
        for (int k = 0; k < i; k++) { start += utf8(lines.get(k)).length + 1; }
        JsonArray a = new JsonArray();
        a.add(start);
        a.add(start + utf8(lines.get(i)).length);
        return a;
    }

    private static String chainJson(int endLine, boolean continuesOpen, boolean openAtEnd, JsonArray cues)
    {
        JsonObject scene = new JsonObject();
        scene.addProperty("start_line", 0);
        scene.addProperty("end_line", endLine);
        scene.addProperty("valence", 0.1);
        scene.addProperty("arousal", 0.4);
        scene.addProperty("description", "кулата");
        scene.add("participants", new JsonArray());
        scene.addProperty("pov_character", "");
        scene.addProperty("continues_open", continuesOpen);
        scene.addProperty("open_at_end", openAtEnd);
        scene.add("sound_cues", cues);
        JsonArray scenes = new JsonArray();
        scenes.add(scene);
        JsonObject root = new JsonObject();
        root.add("scene_breakdown", scenes);
        return root.toString();
    }

    private static JsonObject cue(String key, String role)
    {
        JsonObject c = new JsonObject();
        c.addProperty("key", key);
        c.addProperty("role", role);
        c.addProperty("intensity", 4);
        c.addProperty("prominence", 5);
        return c;
    }

    private static String bookText(JsonArray absoluteSpan)
    {
        byte[] b = utf8(book());
        int s = absoluteSpan.get(0).getAsInt(), e = absoluteSpan.get(1).getAsInt();
        return new String(b, s, e - s, StandardCharsets.UTF_8);
    }

    @Test
    public void anchorsSurviveTheChunkSeamAndAContinuationOnCyrillicText()
    {
        long off1 = utf8(PREFIX).length;
        long off2 = off1 + utf8(String.join("\n", CHUNK1)).length + 1;

        // chunk 1: the tower, a knock at line 1, the scene still open at the end
        JsonArray cues1 = new JsonArray();
        cues1.add(cue("interior_room", "bed"));
        JsonObject knock1 = cue("knock", "oneshot");
        JsonArray at1 = new JsonArray();
        at1.add(span(CHUNK1, 1));
        knock1.add("at", at1);
        cues1.add(knock1);
        List<LlmSceneAnalyzer.ParsedScene> p1 =
                ChunkExtractionParser.parse(chainJson(2, false, true, cues1), off1, CHUNK1).getScenes();
        LlmSceneAnalyzer.CarryResult c1 = LlmSceneAnalyzer.carryForward(null, p1);
        SceneDraft first = c1.toPersist.get(0);
        JsonArray firstAt = JsonParser.parseString(first.getSoundCuesJson()).getAsJsonArray()
                .get(1).getAsJsonObject().getAsJsonArray("at");
        assertEquals("absolute in the book", CHUNK1.get(1), bookText(firstAt.get(0).getAsJsonArray()));

        // stored, then tiled: the leading gap (the chapter title) moves the scene's start back to 0
        Scene stored = new Scene(1, 1, first.getStartOffset(), first.getEndOffset());
        stored.setSoundCuesJson(first.getSoundCuesJson());
        List<Scene> rows = new ArrayList<>(SceneTiler.repair(new ArrayList<>(Arrays.asList(stored)),
                utf8(book()).length));
        assertEquals(0, rows.get(0).getStartOffset());
        assertTrue(first.getStartOffset() > 0);

        // chunk 2 continues it: another knock at line 0, rain starts at line 1
        JsonArray cues2 = new JsonArray();
        cues2.add(cue("interior_room", "bed"));
        JsonObject rain = cue("rain", "bed");
        rain.add("from", span(CHUNK2, 1));
        cues2.add(rain);
        JsonObject knock2 = cue("knock", "oneshot");
        JsonArray at2 = new JsonArray();
        at2.add(span(CHUNK2, 0));
        knock2.add("at", at2);
        cues2.add(knock2);
        List<LlmSceneAnalyzer.ParsedScene> p2 =
                ChunkExtractionParser.parse(chainJson(1, true, false, cues2), off2, CHUNK2).getScenes();
        LlmSceneAnalyzer.CarryResult c2 = LlmSceneAnalyzer.carryForward(c1.openScene, p2);
        SceneDraft merged = c2.toPersist.get(0);
        assertEquals(off2, merged.getContinuationFrom());

        SceneRepository.mergeContinuedCues(c2.toPersist, rows);
        JsonArray cues = JsonParser.parseString(merged.getSoundCuesJson()).getAsJsonArray();
        assertEquals(3, cues.size());   // one place bed, the rain, one knock
        JsonObject rainOut = cues.get(1).getAsJsonObject();
        assertEquals("rain", rainOut.get("key").getAsString());
        assertEquals(CHUNK2.get(1), bookText(rainOut.getAsJsonArray("from")));
        JsonArray knockAt = cues.get(2).getAsJsonObject().getAsJsonArray("at");
        assertEquals("the earlier part's knock is kept", 2, knockAt.size());
        assertEquals(CHUNK1.get(1), bookText(knockAt.get(0).getAsJsonArray()));
        assertEquals(CHUNK2.get(0), bookText(knockAt.get(1).getAsJsonArray()));
    }
}
