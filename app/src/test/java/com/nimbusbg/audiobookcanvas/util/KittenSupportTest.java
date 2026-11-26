package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.kittentts.KittenSupport;

import org.junit.Test;

/** The Kitten CPU gate: the native library is built for ARMv8.6 dotprod + i8mm. */
public class KittenSupportTest
{
    @Test
    public void needsBothDotprodAndI8mm()
    {
        assertTrue(KittenSupport.cpuSupports("processor\t: 0\nFeatures\t: fp asimd asimddp i8mm sve2\n"));
        assertFalse(KittenSupport.cpuSupports("Features\t: fp asimd asimddp sve2\n"));
        assertFalse(KittenSupport.cpuSupports("Features\t: fp asimd i8mm\n"));
        assertFalse(KittenSupport.cpuSupports(""));
    }

    @Test
    public void tokenMatchNotSubstring()
    {
        assertFalse(KittenSupport.cpuSupports("Features\t: asimddpx i8mmx\n"));
    }
}
