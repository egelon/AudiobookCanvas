package com.nimbusbg.audiobookcanvas.data.local.entities;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The per-line clip naming scheme is the KEY of the persistent synthesis cache: the
 * static encoder ({@link TextBlock#lineAudioFileName}) is what cache invalidation uses
 * to delete clips from persisted {@code CharacterLine} rows, so it must stay in perfect
 * round-trip agreement with the decoder ({@link TextBlock#parseLineAudioIndex}) and the
 * instance encoder used at synthesis time.
 */
public class TextBlockLineAudioNameTest
{
    @Test
    public void encoderAndParserRoundTrip()
    {
        int[] blockIds = {0, 3, 13, 31, 4287};
        int[] indices = {0, 1, 9, 10, 573};
        for (int blockId : blockIds)
        {
            for (int index : indices)
            {
                String name = TextBlock.lineAudioFileName(blockId, index);
                assertEquals("round-trip for " + name, index, TextBlock.parseLineAudioIndex(blockId, name));
            }
        }
    }

    @Test
    public void parserRejectsOtherBlocksNames()
    {
        // Block 3 must not claim block 13's or 31's clips (the old digit-containment bug).
        assertEquals(-1, TextBlock.parseLineAudioIndex(3, TextBlock.lineAudioFileName(13, 2)));
        assertEquals(-1, TextBlock.parseLineAudioIndex(3, TextBlock.lineAudioFileName(31, 0)));
    }

    @Test
    public void anyBlockPredicateAcceptsCanonicalNamesOnly()
    {
        assertTrue(TextBlock.isLineAudioFileName(TextBlock.lineAudioFileName(13, 2)));
        // Error filename, page files, marker and foreign files must never be swept as clips.
        assertFalse(TextBlock.isLineAudioFileName("textBlock_5_Line_-1.mp3"));
        assertFalse(TextBlock.isLineAudioFileName("3_textBlock_5.mp3"));
        assertFalse(TextBlock.isLineAudioFileName("3_textBlock_5_bgAudio.mp3"));
        assertFalse(TextBlock.isLineAudioFileName(".voice_mode"));
        assertFalse(TextBlock.isLineAudioFileName(null));
    }

    @Test
    public void instanceEncoderMatchesStaticEncoder()
    {
        TextBlock block = new TextBlock(1, "1_textBlock_0.mp3", "line one\nline two");
        block.setId(42);
        assertEquals(TextBlock.lineAudioFileName(42, 1), block.getLineAudioPath(1));
    }
}
