package com.nimbusbg.audiobookcanvas.util;

/**
 * How on-device sound generation spares the phone: whether a batch waits for it to cool before it
 * starts, and how many threads the batch gets. Pure; the generator supplies the readings. JVM-tested.
 *
 * <p>Under everything lies a safety floor: no batch starts, and none goes on, while Android reports
 * the phone as severely hot or worse. Before a batch the wait also follows the cool-down setting of
 * the on-device analysis model ({@link CooldownPolicy}: a fixed pause since the last batch, while the
 * phone is warm, or by battery temperature), but only while that model is the selected provider
 * ({@link #settingFor}).</p>
 */
public final class SoundGenPacing
{
    /** Android's {@code PowerManager.THERMAL_STATUS_SEVERE}: no batch starts at this status or above. */
    public static final int SAFETY_THERMAL_STATUS = 3;
    /**
     * The longest one call cools before its batch, whatever the reason: after it the batch starts, hot
     * or not. Also, counted apart, the longest its batch is paused in all once it runs (every unit and
     * both takes together): after it the batch goes on without pausing.
     */
    public static final long MAX_WAIT_MS = 10 * 60 * 1000L;

    /**
     * No cool-down setting at all: with it {@link #keepWaiting} is the safety floor alone. Used inside a
     * batch, once the lease is held, and for every user who has not selected the on-device analysis model.
     */
    public static final CooldownPolicy.Settings FLOOR_ONLY = new CooldownPolicy.Settings(false,
            CooldownPolicy.Mode.WARM, CooldownPolicy.DEFAULT_SECONDS, CooldownPolicy.DEFAULT_MAX_TEMP_C,
            CooldownPolicy.DEFAULT_DROP_C);

    private static final int THREADS_ALONE = 4;
    private static final int THREADS_BESIDE_ANOTHER_JOB = 2;

    private SoundGenPacing() { }

    /**
     * Pure. Should the generator keep waiting for the phone to cool: before a batch, or paused inside
     * one (there with {@link #FLOOR_ONLY} and no last batch)?
     *
     * @param lastBatchEndMs when the last batch of the process ended (0 = none yet: the cool-down
     *                       setting does not wait; the safety floor still does)
     * @param waitStartMs    when this wait began (earlier by the cooling the call has already done,
     *                       when one call's waits share their ten minutes)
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
     * The setting that paces batches. The stored cool-down setting is the on-device analysis model's:
     * Settings shows its rows only while that model is the selected provider, and an untouched one
     * reads as "while warm", on. So it counts only then; everybody else gets {@link #FLOOR_ONLY}.
     */
    public static CooldownPolicy.Settings settingFor(boolean onDeviceAnalysis, CooldownPolicy.Settings stored)
    {
        return onDeviceAnalysis ? stored : FLOOR_ONLY;
    }

    /**
     * The engine's worker threads for one batch: fewer when another scene job is busy as the batch
     * starts, i.e. queued or running with work left (its voices will be made, or its page mixed,
     * beside this batch), so the two together heat the phone less.
     */
    public static int threads(boolean anotherJobBusy)
    {
        return anotherJobBusy ? THREADS_BESIDE_ANOTHER_JOB : THREADS_ALONE;
    }
}
