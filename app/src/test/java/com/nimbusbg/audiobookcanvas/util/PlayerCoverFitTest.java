package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlayerCoverFitTest
{
    private static final int MIN = 180;
    private static final int MAX = 300;

    @Test
    public void aTallScreen_getsTheFullCover()
    {
        assertEquals(MAX, PlayerCoverFit.coverHeight(1000, 360, MIN, MAX));
    }

    @Test
    public void aScreenSlightlyTooShort_shrinksTheCoverSoNothingScrolls()
    {
        // 640 high, the controls take 360: the cover gets exactly the 280 left.
        assertEquals(280, PlayerCoverFit.coverHeight(640, 360, MIN, MAX));
    }

    @Test
    public void aVeryShortScreen_keepsTheSmallestCover_andScrolls()
    {
        assertEquals(MIN, PlayerCoverFit.coverHeight(400, 360, MIN, MAX));
    }

    @Test
    public void controlsTallerThanTheScreen_stillKeepTheSmallestCover()
    {
        assertEquals(MIN, PlayerCoverFit.coverHeight(300, 360, MIN, MAX));
    }
}
