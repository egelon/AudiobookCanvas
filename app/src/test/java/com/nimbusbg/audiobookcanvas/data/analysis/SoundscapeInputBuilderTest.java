package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.repository.SoundscapeInput;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM unit tests for {@link SoundscapeInputBuilder} — the assembly of
 * "scenes + layers + timeline + scheduler &rarr; List&lt;SoundscapeInput&gt;".
 *
 * <p>No Robolectric / Android. The builder is a pure function of its inputs; it
 * leans on the already-pure {@code TimelineMapper} (task 15) and
 * {@code OneShotScheduler} (task 14).</p>
 */
public class SoundscapeInputBuilderTest {

    private static long utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    /** Cyrillic + multiline: newline-inclusive line spans must align with persisted scene spans. */
    @Test
    public void build_mapsCyrillicSceneSpanToCorrectWindow_withBedAndOneshot() {
        String[] lines = {"Иван каза.", "— Да, разбира се!", "Край."};
        long[] durations = {3_000_000L, 5_000_000L, 2_000_000L};

        // Newline-INCLUSIVE byte offsets (the convention this builder standardizes on,
        // matching Task 10's LlmSceneAnalyzer.byteOffsetOfLine which appends '\n' after
        // every line except the last). blockStartOffset = 0 here.
        long line1Start = utf8("Иван каза.\n");
        long line2Start = line1Start + utf8("— Да, разбира се!\n");

        List<SoundscapeInputBuilder.LayerSpec> layers = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/calm.ogg", "BED", 15, null, 0L),
                new SoundscapeInputBuilder.LayerSpec("/oneshots/thunder.ogg", "ONESHOT", 25, 6, 42L));

        // Scene covering exactly line index 1.
        SoundscapeInputBuilder.SceneSpec scene =
                new SoundscapeInputBuilder.SceneSpec(line1Start, line2Start, layers);

        List<SoundscapeInput> inputs = SoundscapeInputBuilder.build(
                0L, lines, durations, Arrays.asList(scene));

        assertEquals(2, inputs.size());

        SoundscapeInput bed = inputs.get(0);
        assertEquals("BED", bed.getRole());
        assertEquals("/beds/calm.ogg", bed.getFile().getPath().replace('\\', '/'));
        assertEquals(15, bed.getVolume());
        assertEquals(3_000_000L, bed.getStartUs());   // timeStart(line1)
        assertEquals(8_000_000L, bed.getEndUs());      // timeEnd(line1) = d0 + d1
        assertTrue(bed.isLooping());
        assertEquals(0, bed.getOneShotTimesUs().length);

        SoundscapeInput one = inputs.get(1);
        assertEquals("ONESHOT", one.getRole());
        assertEquals(25, one.getVolume());
        assertEquals(3_000_000L, one.getStartUs());
        assertEquals(8_000_000L, one.getEndUs());
        assertFalse(one.isLooping());
        // One-shot times come from OneShotScheduler over the scene window — deterministic.
        long[] expected = OneShotScheduler.schedule(3_000_000L, 8_000_000L, 6, 42L);
        assertArrayEquals(expected, one.getOneShotTimesUs());
        for (long t : one.getOneShotTimesUs()) {
            assertTrue(t >= 3_000_000L && t < 8_000_000L);
        }
    }

    @Test
    public void build_skipsScenesThatDoNotOverlapTheBlock() {
        String[] lines = {"alpha", "beta"};
        long[] durations = {1_000_000L, 1_000_000L};
        long blockBytes = utf8("alpha\n") + utf8("beta");

        List<SoundscapeInputBuilder.LayerSpec> layers = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 15, null, 0L));
        SoundscapeInputBuilder.SceneSpec offBlock =
                new SoundscapeInputBuilder.SceneSpec(blockBytes + 100, blockBytes + 200, layers);

        List<SoundscapeInput> inputs = SoundscapeInputBuilder.build(
                0L, lines, durations, Arrays.asList(offBlock));

        assertTrue(inputs.isEmpty());
    }

    @Test
    public void build_respectsAbsoluteBlockStartOffset() {
        long blockStart = 1000L;
        String[] lines = {"one", "two"};
        long[] durations = {4_000_000L, 6_000_000L};

        long line1Start = blockStart + utf8("one\n");
        long line1End = line1Start + utf8("two");

        List<SoundscapeInputBuilder.LayerSpec> layers = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/beds/x.ogg", "BED", 10, null, 0L));
        SoundscapeInputBuilder.SceneSpec scene =
                new SoundscapeInputBuilder.SceneSpec(line1Start, line1End, layers);

        List<SoundscapeInput> inputs = SoundscapeInputBuilder.build(
                blockStart, lines, durations, Arrays.asList(scene));

        assertEquals(1, inputs.size());
        assertEquals(4_000_000L, inputs.get(0).getStartUs());
        assertEquals(10_000_000L, inputs.get(0).getEndUs());
    }

    @Test
    public void build_isDeterministic() {
        String[] lines = {"Иван каза.", "— Да, разбира се!", "Край."};
        long[] durations = {3_000_000L, 5_000_000L, 2_000_000L};
        long line1Start = utf8("Иван каза.\n");
        long line2Start = line1Start + utf8("— Да, разбира се!\n");
        List<SoundscapeInputBuilder.LayerSpec> layers = Arrays.asList(
                new SoundscapeInputBuilder.LayerSpec("/oneshots/thunder.ogg", "ONESHOT", 25, 6, 42L));
        SoundscapeInputBuilder.SceneSpec scene =
                new SoundscapeInputBuilder.SceneSpec(line1Start, line2Start, layers);

        List<SoundscapeInput> a = SoundscapeInputBuilder.build(0L, lines, durations, Arrays.asList(scene));
        List<SoundscapeInput> b = SoundscapeInputBuilder.build(0L, lines, durations, Arrays.asList(scene));

        assertEquals(a.size(), b.size());
        assertArrayEquals(a.get(0).getOneShotTimesUs(), b.get(0).getOneShotTimesUs());
    }

    @Test
    public void build_nullOrEmptyScenes_yieldNoInputs() {
        String[] lines = {"a", "b"};
        long[] durations = {1_000_000L, 1_000_000L};
        assertTrue(SoundscapeInputBuilder.build(0L, lines, durations, null).isEmpty());
        assertTrue(SoundscapeInputBuilder.build(0L, lines, durations, new ArrayList<>()).isEmpty());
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
}
