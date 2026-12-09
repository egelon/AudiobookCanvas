package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.extraction.ChainUnits;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

/** {@link PauseFinder}, {@link AnchorClock#withSnaps} and {@link ChainUnits#sentenceCutBytes}: pause-snapped sounds. */
public class PauseFinderTest {

    private static final int SR = 16000;

    /** Mono 16-bit PCM: alternating {silence s, tone s, ...} runs, starting with silence. */
    private static short[] clip(double... runs) {
        int total = 0;
        for (double r : runs) {
            total += (int) Math.round(r * SR);
        }
        short[] out = new short[total];
        int pos = 0;
        for (int i = 0; i < runs.length; i++) {
            int n = (int) Math.round(runs[i] * SR);
            for (int k = 0; k < n; k++, pos++) {
                out[pos] = i % 2 == 1 ? (short) (8000 * Math.sin(2 * Math.PI * 220 * pos / SR)) : 0;
            }
        }
        return out;
    }

    @Test
    public void innerPauses_findsLongGapsOnly_notLeadOrTail() {
        // lead 0.2 s | speech 1 s | pause 0.4 s | speech 1 s | gap 0.1 s | speech 1 s | tail 0.3 s
        long[][] p = PauseFinder.innerPauses(clip(0.2, 1, 0.4, 1, 0.1, 1, 0.3), 1, SR);
        assertEquals("one pause: the 0.1 s gap is too short, lead and tail are not pauses", 1, p.length);
        assertEquals(1_200_000, p[0][0]);
        assertEquals(1_600_000, p[0][1]);
    }

    @Test
    public void innerPauses_timesFromSamples_at22050Hz() {
        // 220 samples a frame (9.977 ms): 60 s of speech, then a 0.5 s pause, then speech
        int sr = 22050;
        int speech = 60 * sr, pause = sr / 2;
        short[] pcm = new short[speech + pause + sr];
        for (int k = 0; k < pcm.length; k++) {
            boolean quiet = k >= speech && k < speech + pause;
            pcm[k] = quiet ? 0 : (short) (8000 * Math.sin(2 * Math.PI * 220 * k / sr));
        }
        long[][] p = PauseFinder.innerPauses(pcm, 1, sr);
        assertEquals(1, p.length);
        assertTrue("starts within a frame of 60 s, not 140 ms late: " + p[0][0],
                Math.abs(p[0][0] - 60_000_000) <= 10_000);
    }

    @Test
    public void innerPauses_stereoAndDegenerateInput() {
        short[] mono = clip(0, 1, 0.5, 1);
        short[] stereo = new short[mono.length * 2];
        for (int i = 0; i < mono.length; i++) {
            stereo[2 * i] = mono[i];
            stereo[2 * i + 1] = mono[i];
        }
        long[][] p = PauseFinder.innerPauses(stereo, 2, SR);
        assertEquals(1, p.length);
        assertEquals(1_000_000, p[0][0]);
        assertEquals(0, PauseFinder.innerPauses(new short[10], 1, SR).length);
        assertEquals(0, PauseFinder.innerPauses(null, 1, SR).length);
        assertEquals("silent throughout", 0, PauseFinder.innerPauses(new short[SR * 3], 1, SR).length);
    }

    @Test
    public void align_ordered_eachPauseUsedOnce() {
        long[][] pauses = {{2_000_000, 2_400_000}, {5_000_000, 5_600_000}};
        // two guesses both nearest the first pause: in order, the second takes the second pause
        long[] t = PauseFinder.align(new long[]{1_800_000, 2_900_000}, pauses);
        assertEquals(2_030_000, t[0]);
        assertEquals(5_030_000, t[1]);
    }

    @Test
    public void align_outsideTheWindow_keepsItsGuess_andMorePausesThanEnds() {
        long[][] pauses = {{1_000_000, 1_300_000}, {9_000_000, 9_400_000}, {20_000_000, 20_300_000}};
        long[] t = PauseFinder.align(new long[]{9_500_000, 15_000_000}, pauses);
        assertEquals("matched to the pause just before it", 9_030_000, t[0]);
        assertEquals("no pause within 3 s: its guess", 15_000_000, t[1]);
        assertArrayEquals(new long[]{4}, PauseFinder.align(new long[]{4}, new long[0][]));
    }

    @Test
    public void align_prefersALongerPause_whenBothAreNear() {
        // a 0.3 s comma pause 0.2 s away, a 1 s sentence pause 0.8 s away
        long[][] pauses = {{3_200_000, 3_500_000}, {3_800_000, 4_800_000}};
        long[] t = PauseFinder.align(new long[]{3_000_000}, pauses);
        assertEquals(3_830_000, t[0]);
    }

    @Test
    public void lineSnaps_absoluteBytesAndPageTime_onlyMatchedCuts() {
        // line bytes [1000, 1100), clip at page 10 s for 10 s; cuts at +30 (guess 3 s) and +70 (guess 7 s)
        long[][] pauses = {{3_500_000, 4_000_000}};
        long[][] s = PauseFinder.lineSnaps(1000, 1100, 10_000_000, 10_000_000, new long[]{30, 70}, pauses);
        assertArrayEquals(new long[]{1030}, s[0]);
        assertArrayEquals(new long[]{13_530_000}, s[1]);
        assertEquals(0, PauseFinder.lineSnaps(0, 0, 0, 1, new long[]{1}, pauses)[0].length);
    }

    @Test
    public void anchorClock_snapWithinTolerance_elseInterpolated() {
        AnchorClock c = AnchorClock.fromLines(new long[]{1000}, new long[]{1100}, new long[]{10_000_000})
                .withSnaps(new long[]{1030}, new long[]{3_530_000});
        assertEquals("the cut itself", 3_530_000, c.timeOf(1030));
        assertEquals("a trimmed sentence end just before the cut", 3_530_000, c.timeOf(1028));
        assertEquals("beyond the tolerance: interpolated", 5_000_000, c.timeOf(1050));
        assertEquals(1, c.lineCount());
        AnchorClock same = AnchorClock.proportional(0, 10, 10);
        assertTrue("unusable snaps give the clock back", same == same.withSnaps(new long[]{1}, new long[0]));
    }

    @Test
    public void sentenceCutBytes_utf8Offsets_anyScript() {
        String en = "The rain had not let up since noon at all. The harbour office was dark and cold inside.";
        long[] cuts = ChainUnits.sentenceCutBytes(en);
        assertEquals(1, cuts.length);
        assertEquals("the cut is the next sentence's first byte", 'T', en.charAt((int) cuts[0]));
        assertEquals(en.indexOf("The harbour"), cuts[0]);

        String bg = "Дъждът не беше спрял от обед и вратата скърцаше. Пристанището беше тъмно и студено вътре.";
        long[] c2 = ChainUnits.sentenceCutBytes(bg);
        assertEquals(1, c2.length);
        int ch = bg.indexOf("Пристанището");
        assertEquals(bg.substring(0, ch).getBytes(StandardCharsets.UTF_8).length, c2[0]);

        assertEquals("one sentence", 0, ChainUnits.sentenceCutBytes("Just one sentence here.").length);
        assertEquals("a short piece joins its neighbour", 0,
                ChainUnits.sentenceCutBytes("Yes. The rest of the paragraph goes on for quite a while.").length);
        assertEquals(0, ChainUnits.sentenceCutBytes("").length);
    }
}
