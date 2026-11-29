package com.nimbusbg.audiobookcanvas.util;

/**
 * How on-device sound generation spares the phone: whether a batch waits for it to cool before it
 * starts, and how many threads the batch gets. Pure; the generator supplies the readings. JVM-tested.
 *
 * <p>The wait follows the owner's cool-down setting for on-device models ({@link CooldownPolicy}: a
 * fixed pause since the last batch, while the phone is warm, or by battery temperature). Under that
 * setting, and also when it is switched off, lies a safety floor: no batch starts while Android
 * reports the phone as severely hot or worse.</p>
 */
public final class SoundGenPacing
{
    /** Android's {@code PowerManager.THERMAL_STATUS_SEVERE}: no batch starts at this status or above. */
    public static final int SAFETY_THERMAL_STATUS = 3;
    /** The longest one batch waits, whatever the reason. After it the batch starts, hot or not. */
    public static final long MAX_WAIT_MS = 10 * 60 * 1000L;

    private static final int THREADS_ALONE = 4;
    private static final int THREADS_BESIDE_ANOTHER_JOB = 2;

    private SoundGenPacing() { }

    /**
     * Pure. Should a batch that has something to generate keep waiting before it starts?
     *
     * @param lastBatchEndMs when the last batch of the process ended (0 = none yet: the cool-down
     *                       setting does not wait; the safety floor still does)
     * @param waitStartMs    when this wait began
     * @param thermalStatus  Android's current thermal status (0 none ... 3 severe, 4 critical, ...)
     * @param tempC          battery temperature now (NaN = unknown)
     * @param tempAtStartC   battery temperature when this wait began
     */
    public static boolean keepWaiting(CooldownPolicy.Settings s, long nowMs, long lastBatchEndMs, long waitStartMs,
                                      int thermalStatus, double tempC, double tempAtStartC)
    {
        if (nowMs - waitStartMs >= MAX_WAIT_MS)
        {
            return false;
        }
        return thermalStatus >= SAFETY_THERMAL_STATUS
                || CooldownPolicy.keepWaiting(s, nowMs, lastBatchEndMs, waitStartMs, thermalStatus, tempC, tempAtStartC);
    }

    /**
     * The engine's worker threads for one batch: fewer while another scene job is busy (its voices
     * are being made at the same time), so the two together do not overheat the phone.
     */
    public static int threads(boolean anotherJobBusy)
    {
        return anotherJobBusy ? THREADS_BESIDE_ANOTHER_JOB : THREADS_ALONE;
    }
}
