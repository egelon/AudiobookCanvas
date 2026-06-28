package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure-JVM unit tests for {@link RetryBackoff}.
 * No Robolectric / Android — runs in {@code test/} without a device.
 */
public class RetryBackoffTest {

    @Test
    public void delayMillis_doublesEachAttempt() {
        assertEquals(5000L, RetryBackoff.delayMillis(1));
        assertEquals(10000L, RetryBackoff.delayMillis(2));
        assertEquals(20000L, RetryBackoff.delayMillis(3));
        assertEquals(40000L, RetryBackoff.delayMillis(4));
        assertEquals(80000L, RetryBackoff.delayMillis(5));
    }

    @Test
    public void delayMillis_capsAtMaxDelay() {
        // attempt 6 would be 160000 but is capped at MAX_DELAY_MS.
        assertEquals(RetryBackoff.MAX_DELAY_MS, RetryBackoff.delayMillis(6));
        assertEquals(120000L, RetryBackoff.delayMillis(6));
        // cap holds for later attempts too.
        assertEquals(120000L, RetryBackoff.delayMillis(7));
    }

    @Test
    public void delayMillis_returnsZeroForNonPositiveAttempts() {
        assertEquals(0L, RetryBackoff.delayMillis(0));
        assertEquals(0L, RetryBackoff.delayMillis(-3));
    }

    @Test
    public void delayMillis_doesNotOverflowForLargeAttempts() {
        // Without the shift cap, 1L << (50-1) would blow past the clamp; verify it stays at the cap.
        assertEquals(120000L, RetryBackoff.delayMillis(50));
    }

    @Test
    public void shouldRetry_withFiveMaxRetries() {
        assertTrue(RetryBackoff.shouldRetry(0, 5));
        assertTrue(RetryBackoff.shouldRetry(1, 5));
        assertTrue(RetryBackoff.shouldRetry(2, 5));
        assertTrue(RetryBackoff.shouldRetry(3, 5));
        assertTrue(RetryBackoff.shouldRetry(4, 5));
        assertTrue(RetryBackoff.shouldRetry(5, 5));
        assertFalse(RetryBackoff.shouldRetry(6, 5));
    }

    @Test
    public void shouldRetry_withZeroMaxRetries() {
        assertTrue(RetryBackoff.shouldRetry(0, 0));
        assertFalse(RetryBackoff.shouldRetry(1, 0));
    }
}
