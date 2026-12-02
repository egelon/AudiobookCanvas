package com.nimbusbg.audiobookcanvas.util;

/**
 * How tall the player's cover may be so the whole player fits the screen without scrolling:
 * whatever height the controls leave, capped at the full cover and never below the smallest
 * one (a screen too short even for that scrolls). Pure — JVM-tested.
 */
public final class PlayerCoverFit
{
    private PlayerCoverFit()
    {
    }

    /**
     * @param viewport     the player screen's visible height
     * @param restOfColumn everything in the player column except the cover (controls, margins, padding)
     * @param min          the smallest cover
     * @param max          the full cover
     */
    public static int coverHeight(int viewport, int restOfColumn, int min, int max)
    {
        return Math.max(min, Math.min(max, viewport - restOfColumn));
    }
}
