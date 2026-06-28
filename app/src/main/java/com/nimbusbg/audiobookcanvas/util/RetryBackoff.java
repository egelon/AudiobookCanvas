package com.nimbusbg.audiobookcanvas.util;

public final class RetryBackoff {
    public static final long BASE_DELAY_MS = 5000L;     // first retry waits 5s
    public static final long MAX_DELAY_MS  = 120000L;   // cap any single wait at 2 min

    private RetryBackoff() {}

    /**
     * Delay before the given retry attempt. attempt is 1-based:
     * attempt 1 -> 5000, 2 -> 10000, 3 -> 20000, 4 -> 40000, ... capped at MAX_DELAY_MS.
     * attempt <= 0 returns 0.
     */
    public static long delayMillis(int attempt) {
        if (attempt <= 0) return 0L;
        // Cap the shift so 1L << n cannot overflow, then clamp the product to MAX_DELAY_MS.
        int shift = Math.min(attempt - 1, 40);
        long delay = BASE_DELAY_MS * (1L << shift);
        if (delay < 0 || delay > MAX_DELAY_MS) return MAX_DELAY_MS;
        return delay;
    }

    /**
     * Whether another retry is allowed. attemptsMade = how many attempts have already FAILED;
     * maxRetries = configured maximum number of RETRIES (so total tries = maxRetries + 1).
     * Retries remain while attemptsMade <= maxRetries.
     */
    public static boolean shouldRetry(int attemptsMade, int maxRetries) {
        return attemptsMade <= maxRetries;
    }
}
