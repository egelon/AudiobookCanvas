package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.data.network.GptChatRequest;

import org.junit.Test;

/** The book-analysis model: one constant, and the extraction request still asks for low effort and 32000 tokens. */
public class GptModelTest
{
    @Test
    public void extractRequest_usesSolWithLowEffort()
    {
        GptChatRequest r = GptApiRepository.buildExtractChunkRequest("", "Hello.", "[]", "{}");

        assertEquals("gpt-6.2-sol", r.getModel());
        assertEquals("low", r.getReasoning_effort());
        assertEquals(Integer.valueOf(32000), r.getMax_completion_tokens());
        assertEquals(GptApiRepository.TEXT_MODEL, r.getModel());
    }
}
