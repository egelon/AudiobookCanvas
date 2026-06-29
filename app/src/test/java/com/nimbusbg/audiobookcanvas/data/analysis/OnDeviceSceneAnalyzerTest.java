package com.nimbusbg.audiobookcanvas.data.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.network.SceneDraft;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JVM unit tests for {@link OnDeviceSceneAnalyzer} — the free, offline scene
 * analyzer. No Android / Context / network: the setting dictionary and the
 * sentiment lexicon are injected so the tests run headlessly in {@code test/}.
 *
 * <p>Contract under test (task 09):
 * <ol>
 *   <li><b>Setting:</b> a passage dense with rain words resolves its segment's
 *       dominant effect to {@code rain}; a tavern passage resolves to
 *       {@code tavern}.</li>
 *   <li><b>Mood:</b> an upbeat passage yields valence &gt; 0; a violent/fearful
 *       passage yields higher arousal than a calm descriptive one.</li>
 *   <li><b>Boundaries:</b> every emitted draft boundary offset sits on a
 *       {@code \n} (paragraph/line) boundary or the document ends — never inside
 *       a word/multibyte sequence.</li>
 *   <li><b>Coverage:</b> drafts are ordered, non-overlapping and span
 *       {@code [0, byteLen]}.</li>
 *   <li><b>Determinism:</b> same input → identical output.</li>
 * </ol>
 */
public class OnDeviceSceneAnalyzerTest {

    /** The example setting dictionary from the task, used as an injected fixture. */
    private static Map<String, List<String>> fixtureDict() {
        Map<String, List<String>> dict = new LinkedHashMap<>();
        dict.put("fireplace", Arrays.asList("fire", "hearth", "campfire", "flame"));
        dict.put("rain", Arrays.asList("rain", "storm", "thunder", "downpour"));
        dict.put("tavern", Arrays.asList("tavern", "inn", "ale", "alehouse"));
        dict.put("forest", Arrays.asList("forest", "woods", "trees", "birds"));
        dict.put("combat", Arrays.asList("sword", "battle", "clash", "blade", "blood"));
        dict.put("ocean", Arrays.asList("sea", "waves", "ship", "harbor"));
        dict.put("wind", Arrays.asList("wind", "gale", "blizzard"));
        return dict;
    }

    // Two paragraphs separated by a blank line (\n\n paragraph break). Paragraph 1
    // is rain-dense; paragraph 2 is tavern-dense.
    private static final String RAIN_THEN_TAVERN =
            "Rain poured down as thunder cracked and the storm raged across the dark rainy valley tonight.\n\n"
          + "The tavern was loud with ale and song as the inn keeper poured more ale for weary travelers.";

    /** Small-window analyzer so two short paragraphs become two windows/segments. */
    private static OnDeviceSceneAnalyzer smallWindow() {
        return new OnDeviceSceneAnalyzer(
                fixtureDict(),
                OnDeviceSceneAnalyzer.defaultLexicon(),
                /* windowTokens */ 12,
                /* overlap */ 0.0,
                /* emaAlpha */ 0.5,
                /* vaThreshold */ 0.5);
    }

    // ---- 1. Setting ----

    @Test
    public void dominantSettingPerSegment_rainThenTavern() {
        List<SceneDraft> drafts = smallWindow().analyze(RAIN_THEN_TAVERN);

        assertTrue("expected at least two segments (setting change)", drafts.size() >= 2);

        SceneDraft first = drafts.get(0);
        SceneDraft last = drafts.get(drafts.size() - 1);
        assertEquals("first segment's dominant setting", "rain", first.getDescription());
        assertEquals("last segment's dominant setting", "tavern", last.getDescription());
    }

    // ---- 2. Mood ----

    @Test
    public void upbeatPassageHasPositiveValence() {
        String upbeat = "She laughed with joy and danced, her happy heart full of warm love and bright delight.";
        List<SceneDraft> drafts = OnDeviceSceneAnalyzer.analyzeText(upbeat, fixtureDict());
        assertEquals("upbeat passage should be a single scene", 1, drafts.size());
        assertTrue("valence should be positive, was " + drafts.get(0).getValence(),
                drafts.get(0).getValence() > 0.0);
    }

    @Test
    public void violentPassageHasHigherArousalThanCalmPassage() {
        String calm = "The quiet meadow lay still beneath the soft pale light of a gentle calm "
                + "morning while a slow breeze drifted over the peaceful grass.";
        String violent = "Blood! He screamed in terror! The blade killed him! Death and pain everywhere!";

        double calmArousal = OnDeviceSceneAnalyzer.analyzeText(calm, fixtureDict()).get(0).getArousal();
        double violentArousal = OnDeviceSceneAnalyzer.analyzeText(violent, fixtureDict()).get(0).getArousal();

        assertTrue("violent (" + violentArousal + ") should exceed calm (" + calmArousal + ")",
                violentArousal > calmArousal);
    }

    // ---- 3. Boundaries snap to \n ----

    @Test
    public void everyBoundaryOffsetSitsOnNewlineOrDocumentEnd() {
        byte[] bytes = RAIN_THEN_TAVERN.getBytes(StandardCharsets.UTF_8);
        long byteLen = bytes.length;
        List<SceneDraft> drafts = smallWindow().analyze(RAIN_THEN_TAVERN);

        for (SceneDraft d : drafts) {
            assertSafeBoundary(bytes, byteLen, d.getStartOffset());
            assertSafeBoundary(bytes, byteLen, d.getEndOffset());
        }
    }

    private static void assertSafeBoundary(byte[] bytes, long byteLen, long offset) {
        boolean safe = offset == 0L || offset == byteLen
                || (offset > 0 && offset <= byteLen && bytes[(int) offset - 1] == (byte) '\n');
        assertTrue("offset " + offset + " must be 0, byteLen, or immediately after a \\n", safe);
    }

    // ---- 4. Coverage: ordered, non-overlapping, span [0, byteLen] ----

    @Test
    public void draftsAreOrderedNonOverlappingAndCoverWholeSource() {
        long byteLen = RAIN_THEN_TAVERN.getBytes(StandardCharsets.UTF_8).length;
        List<SceneDraft> drafts = smallWindow().analyze(RAIN_THEN_TAVERN);

        assertNotNull(drafts);
        assertTrue("at least one draft", !drafts.isEmpty());
        assertEquals("first draft must start at 0", 0L, drafts.get(0).getStartOffset());
        assertEquals("last draft must end at byteLen", byteLen,
                drafts.get(drafts.size() - 1).getEndOffset());

        for (int i = 0; i < drafts.size(); i++) {
            SceneDraft d = drafts.get(i);
            assertTrue("each draft is non-empty [" + i + "]", d.getEndOffset() > d.getStartOffset());
            if (i > 0) {
                assertEquals("draft[" + (i - 1) + "].end must equal draft[" + i + "].start (contiguous)",
                        drafts.get(i - 1).getEndOffset(), d.getStartOffset());
            }
        }
    }

    // ---- 5. Determinism ----

    @Test
    public void sameInputProducesIdenticalOutput() {
        List<SceneDraft> a = smallWindow().analyze(RAIN_THEN_TAVERN);
        List<SceneDraft> b = smallWindow().analyze(RAIN_THEN_TAVERN);

        assertEquals("draft count must be stable", a.size(), b.size());
        for (int i = 0; i < a.size(); i++) {
            assertEquals("start[" + i + "]", a.get(i).getStartOffset(), b.get(i).getStartOffset());
            assertEquals("end[" + i + "]", a.get(i).getEndOffset(), b.get(i).getEndOffset());
            assertEquals("valence[" + i + "]", a.get(i).getValence(), b.get(i).getValence(), 0.0);
            assertEquals("arousal[" + i + "]", a.get(i).getArousal(), b.get(i).getArousal(), 0.0);
            assertEquals("desc[" + i + "]", a.get(i).getDescription(), b.get(i).getDescription());
        }
    }
}
