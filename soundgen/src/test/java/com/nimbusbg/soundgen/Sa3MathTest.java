package com.nimbusbg.soundgen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * The engine's pure maths (no model needed). The expected numbers are the PC reference's
 * (sa3spike/pc_reference/sa3_port_ref.py), which the Java engine must match 1:1.
 */
public class Sa3MathTest {

    @Test
    public void scheduleRunsFromOneDownToZero() {
        float[] s = Sa3Engine.schedule(8);
        assertEquals(9, s.length);
        assertEquals(1f, s[0], 0f);
        assertEquals(0f, s[8], 0f);
        for (int i = 1; i < s.length; i++) assertTrue("step " + i, s[i] < s[i - 1]);
    }

    @Test
    public void productLengthsLandOnExactRungs() {
        assertEquals(192, Sa3Engine.latents(17.8f));
        assertEquals(192, Sa3Engine.ditRung(192));
        assertEquals(416, Sa3Engine.latents(38.6f));    // bed
        assertEquals(48, Sa3Engine.latents(4.45f));     // one-shot
    }

    /** 48 latents are 4.458 s: one hundredth more spills onto the next rung (twice the DiT work). */
    @Test
    public void justOverARungPadsUpToTheNextOne() {
        assertEquals(49, Sa3Engine.latents(4.46f));
        assertEquals(96, Sa3Engine.ditRung(49));
    }

    @Test
    public void lengthBeyondTheLargestRungIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Sa3Engine.ditRung(1293));
    }

    @Test
    public void noiseMatchesThePcReference() {
        float[] g = new Sa3Engine.Noise(42).gauss(8);
        assertEquals(0.414720f, g[0], 1e-6f);
        assertEquals(1.729593f, g[2], 1e-6f);
    }

    @Test
    public void emptyBatchReturnsNothingAndOpensNoModel() throws Exception {
        try (Sa3Engine engine = new Sa3Engine(new File("no-such-model-dir"), 4, line -> { })) {
            List<float[][]> clips = engine.generateBatch(Collections.<Sa3Engine.Request>emptyList(), 8, null);
            assertTrue(clips.isEmpty());
        }
    }

    /** Stage-major: a request that cannot fit must fail before the first (1.9 GB) model is opened. */
    @Test
    public void overLongRequestFailsBeforeAnyModelIsOpened() throws Exception {
        try (Sa3Engine engine = new Sa3Engine(new File("no-such-model-dir"), 4, line -> { })) {
            List<Sa3Engine.Request> reqs = Collections.singletonList(new Sa3Engine.Request("rain", 121f, 1L));
            assertThrows(IllegalArgumentException.class, () -> engine.generateBatch(reqs, 8, null));
        }
    }
}
