package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RunGenerationTest
{
    @Test
    public void tokenStaysCurrentUntilNewRunStarts()
    {
        int a = RunGeneration.next();
        assertTrue(RunGeneration.isCurrent(a));
        assertTrue(RunGeneration.isCurrent(RunGeneration.current()));
        int b = RunGeneration.next();
        assertFalse(RunGeneration.isCurrent(a));
        assertTrue(RunGeneration.isCurrent(b));
    }
}
