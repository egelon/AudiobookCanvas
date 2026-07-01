package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeInput;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit tests for {@link SoundscapeInputBuilder} — the assembly of
 * "scenes + resolved layers + timeline &rarr; per-scene {@code SceneWindow}s"
 * (plus the duration helpers).
 *
 * <p>No Robolectric / Android. The builder is a pure function of its inputs; it
 * leans on the already-pure {@code TimelineMapper} (task 15) and
 * {@code OneShotScheduler} (task 14).</p>
 */
public class SoundscapeInputBuilderTest {

    private static long utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    public void buildWindows_respectsAbsoluteBlockStartOffset() {
        long blockStart = 1000L;
        String[] lines = {"one", "two"};
        long[] durations = {4_000_000L, 6_000_000L};

        long line1Start = blockStart + utf8("one\n");
        long line1End = line1Start + utf8("two");

        List<SoundscapeInputBuilder.LayerSpec> layers = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 10, null, 0L));
        List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                blockStart, lines, durations, Arrays.asList(
                        new SoundscapeInputBuilder.SceneSpec(line1Start, line1End, layers)));

        assertEquals(1, windows.size());
        assertEquals(4_000_000L, windows.get(0).getStartUs());
        assertEquals(10_000_000L, windows.get(0).getEndUs());
    }

    @Test
    public void buildWindows_nullOrEmptyScenes_yieldNoWindows() {
        String[] lines = {"a", "b"};
        long[] durations = {1_000_000L, 1_000_000L};
        assertTrue(SoundscapeInputBuilder.buildWindows(0L, lines, durations, null).isEmpty());
        assertTrue(SoundscapeInputBuilder.buildWindows(0L, lines, durations, new ArrayList<>()).isEmpty());
    }

    @Test
    public void linesWithNewlines_appendsNewlineExceptLast() {
        String[] out = SoundscapeInputBuilder.linesWithNewlines(new String[]{"a", "b", "c"});
        assertArrayEquals(new String[]{"a\n", "b\n", "c"}, out);
        assertArrayEquals(new String[0], SoundscapeInputBuilder.linesWithNewlines(null));
    }

    @Test
    public void proportionalDurationsUs_splitsByByteLengthAndSumsToTotal() {
        // bytes: "ab"=2, "cde"=3 -> total 5; 1000us -> ~400 / 600, sum exact.
        long[] d = SoundscapeInputBuilder.proportionalDurationsUs(new String[]{"ab", "cde"}, 1000L);
        assertEquals(2, d.length);
        assertEquals(1000L, d[0] + d[1]);
        assertEquals(400L, d[0]);
        assertEquals(600L, d[1]);
    }

    @Test
    public void proportionalDurationsUs_zeroTotalOrEmpty_yieldsZeros() {
        long[] d = SoundscapeInputBuilder.proportionalDurationsUs(new String[]{"ab", "cd"}, 0L);
        assertArrayEquals(new long[]{0L, 0L}, d);
        assertArrayEquals(new long[0], SoundscapeInputBuilder.proportionalDurationsUs(null, 1000L));
    }

    @Test
    public void proportionalDurationsUs_tinyTrailingLine_neverGoesNegative() {
        // Byte weights {1,1,0} with an odd total: both real lines round UP (+0.5µs each),
        // which would push the empty trailing line (split("\n",-1) keeps it) to -1µs and
        // invert its time span — it must floor at 0 instead.
        long[] d = SoundscapeInputBuilder.proportionalDurationsUs(
                new String[]{"a", "b", ""}, 1_000_001L);
        assertEquals(3, d.length);
        assertTrue("trailing line must never be negative, was " + d[2], d[2] >= 0);
        assertEquals(500_001L, d[0]);
        assertEquals(500_001L, d[1]);
        assertEquals(0L, d[2]);
    }

    // ======================================================================
    // durationsFromClips (Phase 5: real measured per-clip durations)
    // ======================================================================

    @Test
    public void durationsFromClips_assignsWholeClipDurationToItsStartLine() {
        // Clip 0 starts at line 0 (covers lines 0-1), clip 1 starts at line 2 (covers 2-3):
        // each clip's duration lands on its START line; covered follow-on lines get 0.
        long[] d = SoundscapeInputBuilder.durationsFromClips(
                new int[]{0, 2}, new long[]{5_000_000L, 3_000_000L}, 4);
        assertArrayEquals(new long[]{5_000_000L, 0L, 3_000_000L, 0L}, d);
    }

    @Test
    public void durationsFromClips_duplicateStartIndexAccumulates() {
        long[] d = SoundscapeInputBuilder.durationsFromClips(
                new int[]{1, 1}, new long[]{2_000_000L, 3_000_000L}, 3);
        assertArrayEquals(new long[]{0L, 5_000_000L, 0L}, d);
    }

    @Test
    public void durationsFromClips_outOfRangeOrNegativeEntry_returnsNullForFallback() {
        // All-or-nothing: a clip that was stitched into the page but can't be placed on
        // the timeline must invalidate the WHOLE capture (silently dropping it would
        // shorten the timeline and misalign every scene window after it).
        assertNull(SoundscapeInputBuilder.durationsFromClips(
                new int[]{-1, 0}, new long[]{9_000_000L, 2_000_000L}, 2)); // negative index
        assertNull(SoundscapeInputBuilder.durationsFromClips(
                new int[]{0, 5}, new long[]{2_000_000L, 9_000_000L}, 2)); // index >= lineCount
        assertNull(SoundscapeInputBuilder.durationsFromClips(
                new int[]{0, 1}, new long[]{2_000_000L, -4L}, 2));        // negative duration
    }

    @Test
    public void durationsFromClips_unusableInputs_returnNullForFallback() {
        assertNull(SoundscapeInputBuilder.durationsFromClips(null, new long[]{1L}, 1));
        assertNull(SoundscapeInputBuilder.durationsFromClips(new int[]{0}, null, 1));
        assertNull(SoundscapeInputBuilder.durationsFromClips(new int[]{0, 1}, new long[]{1L}, 2));
        assertNull(SoundscapeInputBuilder.durationsFromClips(new int[]{0}, new long[]{1L}, -1));
    }

    @Test
    public void durationsFromClips_emptyClipArrays_yieldAllZeros() {
        long[] d = SoundscapeInputBuilder.durationsFromClips(new int[0], new long[0], 3);
        assertArrayEquals(new long[]{0L, 0L, 0L}, d);
    }

    /** Integration: clip-derived durations drive buildWindows' timeline as designed. */
    @Test
    public void durationsFromClips_feedsBuildWindows_sceneOverSecondClipStartsAtFirstClipsDuration() {
        // 4 raw lines; clip 0 starts at line 0 (covers lines 0-1), clip 1 at line 2 (covers 2-3).
        String[] lines = {"aa", "bb", "cc", "dd"};
        long[] durations = SoundscapeInputBuilder.durationsFromClips(
                new int[]{0, 2}, new long[]{4_000_000L, 2_000_000L}, lines.length);
        assertArrayEquals(new long[]{4_000_000L, 0L, 2_000_000L, 0L}, durations);

        // Newline-inclusive spans: "aa\n"=[0,3) "bb\n"=[3,6) "cc\n"=[6,9) "dd"=[9,11).
        long sceneStart = utf8("aa\n") + utf8("bb\n");        // start of line 2
        long sceneEnd = sceneStart + utf8("cc\n") + utf8("dd"); // block end

        List<SoundscapeInputBuilder.LayerSpec> layers = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 10, null, 0L));
        List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                0L, lines, durations,
                Arrays.asList(new SoundscapeInputBuilder.SceneSpec(sceneStart, sceneEnd, layers)));

        assertEquals(1, windows.size());
        // The scene covering only the second clip's lines starts exactly where the
        // first clip's audio ends.
        assertEquals(4_000_000L, windows.get(0).getStartUs());
        assertEquals(6_000_000L, windows.get(0).getEndUs());
    }

    // ======================================================================
    // buildWindows (Phase 5: per-scene windows, beds vs. scheduled one-shots)
    // ======================================================================

    @Test
    public void buildWindows_twoScenesSplittingBlock_produceAbuttingWindows() {
        String[] lines = {"one", "two", "three"};
        long[] durations = {1_000_000L, 2_000_000L, 3_000_000L};

        // Newline-inclusive: "one\n"=[0,4) "two\n"=[4,8) "three"=[8,13).
        long line2Start = utf8("one\n") + utf8("two\n");
        long blockEnd = line2Start + utf8("three");

        List<SoundscapeInputBuilder.LayerSpec> bed = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 10, null, 0L));
        List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                0L, lines, durations, Arrays.asList(
                        new SoundscapeInputBuilder.SceneSpec(0L, line2Start, bed),
                        new SoundscapeInputBuilder.SceneSpec(line2Start, blockEnd, bed)));

        assertEquals(2, windows.size());
        assertEquals(0L, windows.get(0).getStartUs());
        assertEquals(3_000_000L, windows.get(0).getEndUs());   // d0 + d1
        assertEquals(3_000_000L, windows.get(1).getStartUs()); // abuts the first window
        assertEquals(6_000_000L, windows.get(1).getEndUs());   // total page duration
        // Both scenes lie entirely within the block: closed on both sides.
        assertFalse(windows.get(0).isOpenAtStart());
        assertFalse(windows.get(0).isOpenAtEnd());
        assertFalse(windows.get(1).isOpenAtStart());
        assertFalse(windows.get(1).isOpenAtEnd());
    }

    @Test
    public void buildWindows_sceneExtendingBeyondBlock_setsOpenFlags() {
        long blockStart = 1000L;
        String[] lines = {"one", "two"};
        long[] durations = {4_000_000L, 6_000_000L};
        long blockEnd = blockStart + utf8("one\n") + utf8("two");

        List<SoundscapeInputBuilder.LayerSpec> bed = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 10, null, 0L));

        // Scene starts on a previous page and ends inside this block.
        List<SoundscapeInputBuilder.SceneWindow> carriesIn = SoundscapeInputBuilder.buildWindows(
                blockStart, lines, durations, Arrays.asList(
                        new SoundscapeInputBuilder.SceneSpec(blockStart - 50, blockStart + 4, bed)));
        assertEquals(1, carriesIn.size());
        assertTrue(carriesIn.get(0).isOpenAtStart());
        assertFalse(carriesIn.get(0).isOpenAtEnd());

        // Scene starts inside this block and continues onto the next page.
        List<SoundscapeInputBuilder.SceneWindow> carriesOut = SoundscapeInputBuilder.buildWindows(
                blockStart, lines, durations, Arrays.asList(
                        new SoundscapeInputBuilder.SceneSpec(blockStart + 4, blockEnd + 50, bed)));
        assertEquals(1, carriesOut.size());
        assertFalse(carriesOut.get(0).isOpenAtStart());
        assertTrue(carriesOut.get(0).isOpenAtEnd());
    }

    @Test
    public void buildWindows_partitionsOneshotsScheduledAndBedsUnscheduled() {
        String[] lines = {"Иван каза.", "— Да, разбира се!", "Край."};
        long[] durations = {3_000_000L, 5_000_000L, 2_000_000L};
        long line1Start = utf8("Иван каза.\n");
        long line2Start = line1Start + utf8("— Да, разбира се!\n");

        SoundscapeInputBuilder.LayerSpec bed =
                new SoundscapeInputBuilder.LayerSpec("/beds/calm.ogg", "BED", 15, null, 0L);
        SoundscapeInputBuilder.LayerSpec oneshot =
                new SoundscapeInputBuilder.LayerSpec("/oneshots/thunder.ogg", "ONESHOT", 25, 6, 42L);

        List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                0L, lines, durations, Arrays.asList(new SoundscapeInputBuilder.SceneSpec(
                        line1Start, line2Start, Arrays.asList(bed, oneshot))));

        assertEquals(1, windows.size());
        SoundscapeInputBuilder.SceneWindow w = windows.get(0);
        assertEquals(3_000_000L, w.getStartUs());
        assertEquals(8_000_000L, w.getEndUs());

        // The BED layer lands in bedLayers as-is — NOT scheduled into a SoundscapeInput.
        assertEquals(1, w.getBedLayers().size());
        assertSame(bed, w.getBedLayers().get(0));

        // The ONESHOT is scheduled exactly like build(): deterministic, in-window, non-looping.
        assertEquals(1, w.getOneshots().size());
        SoundscapeInput one = w.getOneshots().get(0);
        assertEquals("ONESHOT", one.getRole());
        assertEquals(25, one.getVolume());
        assertEquals(3_000_000L, one.getStartUs());
        assertEquals(8_000_000L, one.getEndUs());
        assertFalse(one.isLooping());
        long[] expected = OneShotScheduler.schedule(3_000_000L, 8_000_000L, 6, 42L);
        assertArrayEquals(expected, one.getOneShotTimesUs());
        for (long t : one.getOneShotTimesUs()) {
            assertTrue(t >= 3_000_000L && t < 8_000_000L);
        }

        // The exposed lists are unmodifiable.
        try {
            w.getBedLayers().clear();
            fail("getBedLayers() should be unmodifiable");
        } catch (UnsupportedOperationException expectedException) {
            // expected
        }
    }

    @Test
    public void buildWindows_skipsScenesThatDoNotOverlapTheBlock() {
        String[] lines = {"alpha", "beta"};
        long[] durations = {1_000_000L, 1_000_000L};
        long blockBytes = utf8("alpha\n") + utf8("beta");

        List<SoundscapeInputBuilder.LayerSpec> bed = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 15, null, 0L));
        List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                0L, lines, durations, Arrays.asList(new SoundscapeInputBuilder.SceneSpec(
                        blockBytes + 100, blockBytes + 200, bed)));

        assertTrue(windows.isEmpty());
    }

    /**
     * Newline convention (the consistency gotcha): a scene span ending EXACTLY on a line's
     * trailing newline byte covers just that line — the newline byte does not bleed the
     * window into the next line. Cyrillic text pins the UTF-8 (multi-byte) counting.
     */
    @Test
    public void buildWindows_newlineConvention_spanEndingOnNewlineByteCoversOnlyThatLine() {
        String[] lines = {"Иван каза.", "— Да, разбира се!", "Край."};
        long[] durations = {3_000_000L, 5_000_000L, 2_000_000L};
        // Scene ends EXACTLY on line 1's trailing newline byte (the newline-INCLUSIVE end).
        long line1Start = utf8("Иван каза.\n");
        long line1EndInclNewline = line1Start + utf8("— Да, разбира се!\n");

        List<SoundscapeInputBuilder.LayerSpec> bed = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 10, null, 0L));
        List<SoundscapeInputBuilder.SceneWindow> windows = SoundscapeInputBuilder.buildWindows(
                0L, lines, durations, Arrays.asList(
                        new SoundscapeInputBuilder.SceneSpec(line1Start, line1EndInclNewline, bed)));

        assertEquals(1, windows.size());
        // Covers exactly line 1: [timeStart(line1), timeEnd(line1)) = [d0, d0+d1).
        assertEquals(3_000_000L, windows.get(0).getStartUs());
        assertEquals(8_000_000L, windows.get(0).getEndUs());
    }
}
