package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure-JVM unit tests for {@link SoundGenPolicy}.
 * No Robolectric / Android — runs in {@code test/} without a device.
 */
public class SoundGenPolicyTest
{
    @Test
    public void settleChunks_isThree()
    {
        assertEquals(3, SoundGenPolicy.SETTLE_CHUNKS);
    }

    @Test
    public void genreSettled_isFalseBeforeTheThirdChunkIsProcessed()
    {
        assertFalse(SoundGenPolicy.genreSettled(-1, false)); // nothing processed yet
        assertFalse(SoundGenPolicy.genreSettled(0, false));
        assertFalse(SoundGenPolicy.genreSettled(1, false));
    }

    @Test
    public void genreSettled_isTrueOnceTheThirdChunkIsProcessed()
    {
        assertTrue(SoundGenPolicy.genreSettled(2, false));
        assertTrue(SoundGenPolicy.genreSettled(40, false));
    }

    @Test
    public void genreSettled_isTrueWhenExtractionFinished_howeverShortTheBook()
    {
        assertTrue(SoundGenPolicy.genreSettled(0, true));
        assertTrue(SoundGenPolicy.genreSettled(-1, true));
    }

    @Test
    public void defersAutomaticSounds_onlyInGenerationModeBeforeTheGenreSettles()
    {
        assertTrue(SoundGenPolicy.defersAutomaticSounds(true, -1, false));
        assertTrue(SoundGenPolicy.defersAutomaticSounds(true, 1, false));
        assertFalse(SoundGenPolicy.defersAutomaticSounds(true, 2, false));
        assertFalse(SoundGenPolicy.defersAutomaticSounds(true, 0, true));
    }

    @Test
    public void defersAutomaticSounds_neverForThePacks()
    {
        assertFalse(SoundGenPolicy.defersAutomaticSounds(false, -1, false));
        assertFalse(SoundGenPolicy.defersAutomaticSounds(false, 1, false));
        assertFalse(SoundGenPolicy.defersAutomaticSounds(false, 0, true));
    }
}
