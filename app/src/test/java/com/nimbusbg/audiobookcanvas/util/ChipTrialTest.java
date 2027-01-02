package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The rule that lets the phone's AI chip do the processor's work. */
public class ChipTrialTest
{
    /** Next word {@code i} at place i, except the first {@code other}; the real next token gets {@code p} everywhere. */
    private static float[] reading(int other, float p)
    {
        float[] r = new float[2 * ChipTrial.PLACES];
        for (int i = 0; i < ChipTrial.PLACES; i++)
        {
            r[2 * i] = i < other ? 9999 : i;
            r[2 * i + 1] = p;
        }
        return r;
    }

    private static ChipTrial.Result compare(float[][] processor, float[]... chip)
    {
        return ChipTrial.compare(processor, chip);
    }

    private static final float[][] MODEL = {reading(0, 0.50f)};
    private static final float[][] WITH_ADD_ON = {reading(0, 0.50f), reading(0, 0.70f)};

    @Test
    public void aFewOtherWords_areRounding()
    {
        ChipTrial.Result r = compare(MODEL, reading(3, 0.51f));   // 61 of 64, as measured on the first phone
        assertEquals(ChipTrial.Verdict.SAME, r.verdict);
        assertEquals(61, r.same);
    }

    @Test
    public void manyOtherWords_refuseTheChip()
    {
        ChipTrial.Result r = compare(MODEL, reading(10, 0.50f));   // 54 of 64 = 84%
        assertEquals(ChipTrial.Verdict.MODEL_DIFFERS, r.verdict);
        assertEquals(54, r.same);
        assertEquals(0, r.reading);
    }

    @Test
    public void brokenReadings_refuseTheChip()
    {
        assertEquals(ChipTrial.Verdict.MODEL_DIFFERS, compare(MODEL, reading(0, Float.NaN)).verdict);
        assertEquals(ChipTrial.Verdict.MODEL_DIFFERS, compare(MODEL, new float[0]).verdict);
        assertEquals(ChipTrial.Verdict.MODEL_DIFFERS, compare(MODEL, (float[]) null).verdict);
    }

    @Test
    public void anAddOnMustHaveItsEffect()
    {
        assertEquals(ChipTrial.Verdict.SAME, compare(WITH_ADD_ON, reading(1, 0.51f), reading(2, 0.69f)).verdict);
        ChipTrial.Result ignored = compare(WITH_ADD_ON, reading(0, 0.50f), reading(0, 0.50f));
        assertEquals("the chip left the add-on out", ChipTrial.Verdict.ADD_ON_DIFFERS, ignored.verdict);
        assertEquals(1, ignored.reading);
        assertEquals(ChipTrial.Verdict.ADD_ON_DIFFERS, compare(WITH_ADD_ON, reading(0, 0.50f), reading(20, 0.70f)).verdict);
    }

    @Test
    public void aQuietAddOn_isJudgedByItsWordsOnly()
    {
        float[][] quiet = {reading(0, 0.50f), reading(0, 0.505f)};
        assertEquals(ChipTrial.Verdict.SAME, compare(quiet, reading(0, 0.50f), reading(0, 0.50f)).verdict);
    }

    @Test
    public void theTextIsLongEnoughAndPlain()
    {
        assertTrue(ChipTrial.TEXT.length() > 8 * ChipTrial.PLACES);
        assertTrue(ChipTrial.TEXT.chars().allMatch(c -> c < 128));
    }
}
