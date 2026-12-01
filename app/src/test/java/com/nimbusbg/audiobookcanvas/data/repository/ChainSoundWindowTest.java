package com.nimbusbg.audiobookcanvas.data.repository;

import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_CLOSE;
import static com.nimbusbg.audiobookcanvas.data.repository.ChunkTestSupport.CURLY_OPEN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonObject;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;
import com.nimbusbg.audiobookcanvas.data.extraction.ChainBudget;
import com.nimbusbg.audiobookcanvas.data.extraction.ExtractionChain;
import com.nimbusbg.audiobookcanvas.data.extraction.FakeChainModel;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/**
 * Finding F9 from the chunker on, at the default chunk size: an English story typed with guillemets holds
 * none of the marks its language implies and no straight quotes, so the chunker reads it as narration, and
 * a story smaller than a chunk is ONE line. The chain's own splitter still finds the speeches, so the
 * scenes pass can start several scenes inside that line, and the sound pass then sent the whole chunk
 * once per scene: more than the on-device model's window.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChainSoundWindowTest
{
    private static final int DEFAULT_CHUNK_TOKENS = 2500;
    private static final int PHONE_WINDOW = 16384;

    @Test
    public void shortStoryInOneLine_everySoundRequestFitsThePhonesWindow() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        ChunkTestSupport.setBudget(app, DEFAULT_CHUNK_TOKENS);
        String book = ChunkTestSupport.story(36, "«", "»", "\n\n");
        List<String> chunks = ChunkTestSupport.chunk(app, book, CURLY_OPEN, CURLY_CLOSE);
        assertEquals("a story smaller than a chunk is one chunk", 1, chunks.size());
        String chunk = chunks.get(0);
        assertEquals("...of one line", 1, chunk.split("\n", -1).length);
        System.out.println("F9 at HEAD: chunk of " + ChunkTestSupport.countTokens(chunk) + " tokens in 1 line");

        FakeChainModel model = new FakeChainModel(PHONE_WINDOW, 8);
        JsonObject out = new ExtractionChain(model, SemanticVocabulary.KEYS)
                .run(chunk, "en_US", new ArrayList<>(), null, null);

        int segments = model.sent("scenes").get(0).schema.getAsJsonObject("properties").getAsJsonObject("scenes")
                .getAsJsonObject("items").getAsJsonObject("properties").getAsJsonObject("start_line")
                .getAsJsonArray("enum").size();
        assertTrue("the chain's own splitter finds the speeches inside the line: " + segments + " segments", segments >= 72);
        List<FakeChainModel.Sent> sound = model.sent("sound");
        assertTrue("the sound pass ran", !sound.isEmpty());
        for (FakeChainModel.Sent s : sound)
        {
            System.out.println("F9 at HEAD: sound request of " + s.scenesAsked() + " scene(s): prompt "
                    + (ChainBudget.estimateTokens(s.system) + ChainBudget.estimateTokens(s.user)) + " tokens (cl100k), planned "
                    + s.soundRequestTokens() + " of " + PHONE_WINDOW);
            assertTrue("a sound request of " + s.soundRequestTokens() + " tokens does not fit " + PHONE_WINDOW,
                    ChainBudget.fits(s.soundRequestTokens(), PHONE_WINDOW));
        }
        assertEquals(1, out.getAsJsonArray("scene_breakdown").size());
        assertEquals(FakeChainModel.bedOf(0), out.getAsJsonArray("scene_breakdown").get(0).getAsJsonObject()
                .getAsJsonArray("sound_cues").get(0).getAsJsonObject().get("key").getAsString());
    }
}
