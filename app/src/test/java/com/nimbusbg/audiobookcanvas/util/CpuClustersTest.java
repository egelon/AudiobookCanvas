package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CpuClustersTest
{
    @Test
    public void snapdragon8EliteGen5KeepsTheSixNonPrimeCores()
    {
        long[] cap = {741, 741, 741, 741, 741, 741, 1024, 1024};
        long[] freq = {3628800, 3628800, 3628800, 3628800, 3628800, 3628800, 4742400, 4742400};
        long mask = CpuClusters.slowestMask(cap, freq);
        assertEquals(0b00111111L, mask);
        assertEquals("0-5", CpuClusters.describe(mask));
    }

    @Test
    public void classicBigLittlePicksTheLittleCores()
    {
        long[] cap = {325, 325, 325, 325, 829, 829, 829, 1024};
        assertEquals(0b1111L, CpuClusters.slowestMask(cap, null));
    }

    @Test
    public void unknownCapacityFallsBackToMaxFrequency()
    {
        long[] cap = {-1, -1, -1, -1};
        long[] freq = {1800000, 1800000, 2400000, 2400000};
        assertEquals(0b0011L, CpuClusters.slowestMask(cap, freq));
    }

    @Test
    public void identicalCoresMeanNoPinning()
    {
        long[] same = {1024, 1024, 1024, 1024};
        assertEquals(0L, CpuClusters.slowestMask(same, same));
        assertEquals(0L, CpuClusters.slowestMask(null, null));
    }

    @Test
    public void describeListsRuns()
    {
        assertEquals("0-1,4-5", CpuClusters.describe(0b110011L));
        assertEquals("7", CpuClusters.describe(1L << 7));
    }
}
