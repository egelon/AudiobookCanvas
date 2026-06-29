package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit test for {@link LlmSceneAnalyzer#parseChunkScenes(String, long, List)}.
 *
 * <p>Given the assistant's JSON content (the same string the NER completion is parsed
 * from, now extended with a top-level {@code scenes} array) plus the chunk's lines and
 * its absolute {@code start_offset}, parsing must yield {@link SceneDraft}s whose byte
 * offsets are the absolute, INCLUSIVE-{@code end_line} spans, and which carry the LLM's
 * raw valence/arousal verbatim (atmosphere families + intensity are derived later at
 * persist time, so analyzers emit V-A only). The per-scene carry-forward flags
 * ({@code continues_open}/{@code open_at_end}) are preserved on the parsed wrapper.
 */
public class SceneParseTest {

    private static final List<String> LINES = Arrays.asList(
            "Hello there.",   // 12 bytes
            "Иван каза.",     // 18 bytes (Cyrillic)
            "Bye.");          // 4 bytes

    private static final long CHUNK_START = 100L;

    private static final String JSON =
            "{\n" +
            "  \"characterLines\": [ {\"line\":\"Hello there.\",\"character\":\"Narrator\"} ],\n" +
            "  \"characters\": [],\n" +
            "  \"scenes\": [\n" +
            "    {\"start_line\":0,\"end_line\":1,\"valence\":0.5,\"arousal\":0.8,\n" +
            "     \"primary\":\"action\",\"secondary\":\"tension\",\"description\":\"a clash\",\n" +
            "     \"participants\":[\"Иван\"],\"continues_open\":false,\"open_at_end\":true},\n" +
            "    {\"start_line\":2,\"end_line\":2,\"valence\":-0.3,\"arousal\":0.2,\n" +
            "     \"primary\":\"grief\",\"secondary\":\"calm\",\"description\":\"quiet\",\n" +
            "     \"participants\":[],\"continues_open\":false,\"open_at_end\":false}\n" +
            "  ]\n" +
            "}";

    @Test
    public void parsesScenesIntoDraftsWithAbsoluteOffsetsAndVA() {
        List<LlmSceneAnalyzer.ParsedScene> parsed =
                LlmSceneAnalyzer.parseChunkScenes(JSON, CHUNK_START, LINES);

        assertEquals(2, parsed.size());

        // Scene 0: lines [0,1] inclusive -> [offset(0), offset(2))
        LlmSceneAnalyzer.ParsedScene p0 = parsed.get(0);
        SceneDraft d0 = p0.draft;
        assertEquals(LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 0), d0.getStartOffset());
        assertEquals(LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 2), d0.getEndOffset());
        assertEquals(0.5, d0.getValence(), 1e-9);
        assertEquals(0.8, d0.getArousal(), 1e-9);
        assertEquals("a clash", d0.getDescription());
        assertEquals(Arrays.asList("Иван"), d0.getParticipantNames());
        assertFalse(p0.continuesOpen);
        assertTrue(p0.openAtEnd);

        // Scene 1: line [2,2] inclusive -> [offset(2), offset(3)) == chunk end
        LlmSceneAnalyzer.ParsedScene p1 = parsed.get(1);
        SceneDraft d1 = p1.draft;
        assertEquals(LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 2), d1.getStartOffset());
        assertEquals(LlmSceneAnalyzer.byteOffsetOfLine(CHUNK_START, LINES, 3), d1.getEndOffset());
        assertEquals(-0.3, d1.getValence(), 1e-9);
        assertEquals(0.2, d1.getArousal(), 1e-9);
        assertFalse(p1.continuesOpen);
        assertFalse(p1.openAtEnd);
    }

    @Test
    public void missingOrEmptyScenesYieldsEmptyList() {
        assertTrue(LlmSceneAnalyzer.parseChunkScenes(
                "{\"characterLines\":[]}", CHUNK_START, LINES).isEmpty());
        assertTrue(LlmSceneAnalyzer.parseChunkScenes(
                "{\"scenes\":[]}", CHUNK_START, LINES).isEmpty());
    }
}
