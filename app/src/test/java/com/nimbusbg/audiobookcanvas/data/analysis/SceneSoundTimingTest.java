package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SceneLayerSpec;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SoundCue;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Timed scene sounds on the app side: the cue timing ({@link CueTiming}), its move into the book
 * ({@link LlmSceneAnalyzer#cuesInBook}), the merge of a continued scene ({@link ContinuedSceneCues}), the
 * selection rules ({@link SoundscapeSelector#resolveLayers}) and the page clock and render windows
 * ({@link AnchorClock}, {@link SoundscapeInputBuilder}).
 */
public class SceneSoundTimingTest {

    // ---- CueTiming ------------------------------------------------------------------------------

    @Test
    public void timingReadsWellFormedSpansOnly() {
        CueTiming t = CueTiming.fromCue(JsonParser.parseString(
                "{\"key\":\"door\",\"at\":[[10,20],[5],[\"x\",3],[30,25],[40,50]],\"from\":[1,2],\"until\":7}")
                .getAsJsonObject());
        assertEquals(2, t.getAt().size());
        assertArrayEquals(new long[]{10, 20}, t.getAt().get(0));
        assertArrayEquals(new long[]{40, 50}, t.getAt().get(1));
        assertArrayEquals(new long[]{1, 2}, t.getFrom());
        assertNull(t.getUntil());
        assertNull(CueTiming.fromCue(JsonParser.parseString("{\"key\":\"rain\"}").getAsJsonObject()));
        CueTiming looked = CueTiming.fromCue(JsonParser.parseString("{\"key\":\"door\",\"at\":[]}").getAsJsonObject());
        assertTrue("an empty 'at' is the pass having looked", looked.isAtGiven());
        assertTrue(looked.getAt().isEmpty());
        assertEquals("{\"at\":[]}", looked.shifted(5).toJson());
        assertNull(CueTiming.fromJson("not json"));
        assertEquals("{\"at\":[[110,120],[140,150]],\"from\":[101,102]}", t.shifted(100).toJson());
        assertEquals(t.toJson(), CueTiming.fromJson(t.toJson()).toJson());
    }

    @Test
    public void chunkSpansMoveIntoTheBook() {
        JsonArray cues = JsonParser.parseString("[{\"key\":\"rain\",\"role\":\"bed\",\"from\":[3,9]},"
                + "{\"key\":\"door\",\"role\":\"oneshot\",\"at\":[[0,4],[12,20]]},{\"key\":\"forest\",\"role\":\"bed\"}]")
                .getAsJsonArray();
        assertEquals("[{\"key\":\"rain\",\"role\":\"bed\",\"from\":[1003,1009]},"
                        + "{\"key\":\"door\",\"role\":\"oneshot\",\"at\":[[1000,1004],[1012,1020]]},"
                        + "{\"key\":\"forest\",\"role\":\"bed\"}]",
                LlmSceneAnalyzer.cuesInBook(cues, 1000).toString());
    }

    // ---- a continued scene ----------------------------------------------------------------------

    @Test
    public void untimedContinuationKeepsTheOldReplacement() {
        String old = "[{\"key\":\"forest\",\"role\":\"bed\"}]";
        String fresh = "[{\"key\":\"cave\",\"role\":\"bed\"}]";
        assertEquals(fresh, ContinuedSceneCues.merge(old, fresh, 500));
    }

    @Test
    public void timedContinuationKeepsTheEarlierPartsSounds() {
        String old = "[{\"key\":\"forest\",\"role\":\"bed\"},{\"key\":\"rain\",\"role\":\"bed\",\"from\":[100,140],"
                + "\"until\":[300,340]},{\"key\":\"door\",\"role\":\"oneshot\",\"at\":[[200,240]]}]";
        String fresh = "[{\"key\":\"meadow\",\"role\":\"bed\"},{\"key\":\"rain\",\"role\":\"bed\"},"
                + "{\"key\":\"fire\",\"role\":\"bed\"},{\"key\":\"door\",\"role\":\"oneshot\",\"at\":[[600,640]]},"
                + "{\"key\":\"knock\",\"role\":\"oneshot\",\"at\":[[700,720]]}]";
        String merged = ContinuedSceneCues.merge(old, fresh, 500);
        assertEquals("[{\"key\":\"forest\",\"role\":\"bed\"},"
                        + "{\"key\":\"rain\",\"role\":\"bed\",\"from\":[100,140]},"
                        + "{\"key\":\"fire\",\"role\":\"bed\",\"from\":[500,500]},"
                        + "{\"key\":\"door\",\"role\":\"oneshot\",\"at\":[[200,240],[600,640]]},"
                        + "{\"key\":\"knock\",\"role\":\"oneshot\",\"at\":[[700,720]]}]",
                merged);
        assertEquals("a retried chunk merges to the same", merged, ContinuedSceneCues.merge(merged, fresh, 500));
    }

    // ---- selection --------------------------------------------------------------------------------

    private static AmbienceAsset asset(int id, String key, String category) {
        AmbienceAsset a = new AmbienceAsset(null, key, category, 2, "assets/ambience/core/" + key + ".ogg",
                0.0, 0.0, "BUNDLED", "CC0-1.0", null);
        a.setId(id);
        a.setBundleId("core");
        a.setSemanticKey(key);
        return a;
    }

    private static SoundCue cue(String key, String role, int prominence, CueTiming timing) {
        return new SoundCue(key, role, 4, prominence, "oneshot".equals(role) ? 4 : null, "mid", timing);
    }

    private static CueTiming at(long a, long b) {
        return CueTiming.fromCue(JsonParser.parseString("{\"at\":[[" + a + "," + b + "]]}").getAsJsonObject());
    }

    private static CueTiming from(long a, long b) {
        return CueTiming.fromCue(JsonParser.parseString("{\"from\":[" + a + "," + b + "]}").getAsJsonObject());
    }

    @Test
    public void thePlaceBedSurvivesTheBedCapAndTimingRidesOnTheLayer() {
        List<AmbienceAsset> owned = new ArrayList<>();
        String[] beds = {"forest", "rain", "wind", "fire", "dread"};
        for (int i = 0; i < beds.length; i++) {
            owned.add(asset(i + 1, beds[i], "BED"));
        }
        List<SoundCue> cues = Arrays.asList(cue("forest", "bed", 1, null), cue("rain", "bed", 6, from(10, 20)),
                cue("wind", "bed", 5, null), cue("fire", "bed", 7, null), cue("dread", "bed", 3, null));
        List<SceneLayerSpec> layers = SoundscapeSelector.resolveLayers(cues, "core", owned).getLayers();
        assertEquals(SoundscapeSelector.MAX_BEDS, layers.size());
        assertEquals("the place plays first, though the quietest", 1, layers.get(0).getAssetId());
        for (SceneLayerSpec l : layers) {
            assertFalse("the lowest of the rest is dropped", l.getAssetId() == 5);
            if (l.getAssetId() == 2) {
                assertArrayEquals(new long[]{10, 20}, l.getTiming().getFrom());
            }
        }
    }

    @Test
    public void bodySoundsAreNeverEffectsAndUnplacedOneShotsAreSparse() {
        List<AmbienceAsset> owned = Arrays.asList(asset(1, "door", "ONESHOT"), asset(2, "sigh", "ONESHOT"),
                asset(3, "knock", "ONESHOT"));
        List<SceneLayerSpec> timed = SoundscapeSelector.resolveLayers(Arrays.asList(
                cue("door", "oneshot", 6, at(5, 9)), cue("sigh", "oneshot", 9, at(1, 2)),
                cue("knock", "oneshot", 4, CueTiming.fromJson("{\"at\":[]}"))), "core", owned).getLayers();
        assertEquals(2, timed.size());
        for (SceneLayerSpec l : timed) {
            assertFalse(l.getAssetId() == 2);
            if (l.getAssetId() == 3) {
                assertEquals(Integer.valueOf(SoundscapeSelector.UNTIMED_ONESHOT_MAX_PER_MIN),
                        l.getOneshotFrequencyPerMin());
            }
        }
        List<SceneLayerSpec> untimed = SoundscapeSelector.resolveLayers(Collections.singletonList(
                cue("knock", "oneshot", 4, null)), "core", owned).getLayers();
        assertEquals("a one-shot never asked keeps the cue's density", Integer.valueOf(4),
                untimed.get(0).getOneshotFrequencyPerMin());
    }

    @Test
    public void parsedCuesKeepTheirTiming() {
        List<SoundCue> cues = SoundscapeSelector.parseCues("[{\"key\":\"door\",\"role\":\"oneshot\",\"intensity\":4,"
                + "\"prominence\":5,\"density_per_min\":1,\"distance\":\"near\",\"at\":[[7,9]]},"
                + "{\"key\":\"forest\",\"role\":\"bed\",\"intensity\":3,\"prominence\":4}]");
        assertArrayEquals(new long[]{7, 9}, cues.get(0).getTiming().getAt().get(0));
        assertNull(cues.get(1).getTiming());
    }

    // ---- the page clock and the render windows -----------------------------------------------

    @Test
    public void clockFollowsEachLinesClip() {
        // lines [100,200) 4 s, gap, [210,260) 1 s, [260,300) 2 s
        AnchorClock c = AnchorClock.fromLines(new long[]{100, 210, 260}, new long[]{200, 260, 300},
                new long[]{4_000_000, 1_000_000, 2_000_000});
        assertEquals(0, c.timeOf(50));
        assertEquals(2_000_000, c.timeOf(150));
        assertEquals("a gap is heard when the next line starts", 4_000_000, c.timeOf(205));
        assertEquals(4_500_000, c.timeOf(235));
        assertEquals(7_000_000, c.timeOf(400));
        assertNull("lines out of order", AnchorClock.fromLines(new long[]{100, 50}, new long[]{200, 90},
                new long[]{1, 1}));
        assertEquals(500_000, AnchorClock.proportional(1000, 2000, 1_000_000).timeOf(1500));
    }

    @Test
    public void timedOneShotsFireAtTheEndOfTheirSentence() {
        AnchorClock c = AnchorClock.proportional(0, 1000, 100_000_000);   // 100 ms a byte
        SoundscapeInputBuilder.LayerSpec shot = new SoundscapeInputBuilder.LayerSpec("door.ogg", "ONESHOT", 20, 1,
                7L, CueTiming.fromCue(JsonParser.parseString("{\"at\":[[100,200],[200,205],[600,700]]}")
                .getAsJsonObject()));
        List<SoundscapeInputBuilder.SceneWindow> w = SoundscapeInputBuilder.buildWindows(0, new String[]{
                new String(new char[1000]).replace('\0', 'a')}, new long[]{100_000_000},
                Collections.singletonList(new SoundscapeInputBuilder.SceneSpec(0, 1000,
                        Collections.singletonList(shot))), c);
        // 205 is within 1.5 s of 200 and is dropped; 700 -> 70 s
        assertArrayEquals(new long[]{20_000_000, 70_000_000}, w.get(0).getOneshots().get(0).getOneShotTimesUs());
    }

    @Test
    public void aLayeredBedStartsAndStopsAtItsSentences() {
        AnchorClock c = AnchorClock.proportional(0, 1000, 100_000_000);
        SoundscapeInputBuilder.SceneWindow window = new SoundscapeInputBuilder.SceneWindow(0, 100_000_000,
                true, true, new ArrayList<>(), new ArrayList<>());
        CueTiming t = CueTiming.fromCue(JsonParser.parseString("{\"from\":[300,350],\"until\":[800,900]}")
                .getAsJsonObject());
        BedSegmentPlanner.BedWindow bw = SoundscapeInputBuilder.bedWindowFor(
                new SoundscapeInputBuilder.LayerSpec("rain.ogg", "BED", 10, null, 1L, t), window, c);
        assertEquals(30_000_000, bw.getStartUs());
        assertEquals(90_000_000, bw.getEndUs());
        assertFalse(bw.isOpenAtStart());
        assertFalse(bw.isOpenAtEnd());
        BedSegmentPlanner.BedWindow whole = SoundscapeInputBuilder.bedWindowFor(
                new SoundscapeInputBuilder.LayerSpec("forest.ogg", "BED", 10, null, 1L), window, c);
        assertEquals(0, whole.getStartUs());
        assertTrue(whole.isOpenAtStart());
        assertTrue(whole.isOpenAtEnd());
    }

    private static BedSegmentPlanner.BedWindow bedOf(String timing) {
        AnchorClock c = AnchorClock.proportional(0, 1000, 100_000_000);   // 100 ms a byte
        SoundscapeInputBuilder.SceneWindow window = new SoundscapeInputBuilder.SceneWindow(0, 100_000_000,
                false, false, new ArrayList<>(), new ArrayList<>());
        return SoundscapeInputBuilder.bedWindowFor(new SoundscapeInputBuilder.LayerSpec("rain.ogg", "BED", 10, null,
                1L, CueTiming.fromCue(JsonParser.parseString(timing).getAsJsonObject())), window, c);
    }

    /** Every planned segment stays inside the page with a sane envelope: gains in [0, 1], times in order. */
    private static void assertPlansCleanly(BedSegmentPlanner.BedWindow w) {
        List<BedSegmentPlanner.BedSegment> plan = BedSegmentPlanner.plan(Collections.singletonList(w), 100_000_000);
        assertEquals(1, plan.size());
        BedSegmentPlanner.BedSegment seg = plan.get(0);
        assertTrue(seg.getStartUs() >= 0 && seg.getDurationUs() > 0
                && seg.getStartUs() + seg.getDurationUs() <= 100_000_000);
        long t = -1;
        for (BedSegmentPlanner.GainPoint g : seg.getEnvelope()) {
            assertTrue(g.getTUs() >= t && g.getTUs() <= seg.getDurationUs());
            assertTrue(g.getGain() >= 0f && g.getGain() <= 1f);
            t = g.getTUs();
        }
        assertEquals("a bounded bed ends silent", 0f, seg.getEnvelope().get(seg.getEnvelope().size() - 1).getGain(), 0f);
    }

    @Test
    public void degenerateBedWindowsStillPlanCleanly() {
        // from and until in one short sentence (1 s, shorter than the 1.5 s fades): a short swell
        BedSegmentPlanner.BedWindow one = bedOf("{\"from\":[500,510],\"until\":[500,510]}");
        assertEquals(50_000_000, one.getStartUs());
        assertEquals(51_000_000, one.getEndUs());
        assertPlansCleanly(one);
        // until before from: the until is ignored, the bed plays on from its start
        BedSegmentPlanner.BedWindow backwards = bedOf("{\"from\":[600,650],\"until\":[100,200]}");
        assertEquals(60_000_000, backwards.getStartUs());
        assertEquals(100_000_000, backwards.getEndUs());
        assertPlansCleanly(backwards);
        // from in the scene's last sentence, ending the scene
        BedSegmentPlanner.BedWindow last = bedOf("{\"from\":[995,1000]}");
        assertEquals(99_500_000, last.getStartUs());
        assertPlansCleanly(last);
    }
}
