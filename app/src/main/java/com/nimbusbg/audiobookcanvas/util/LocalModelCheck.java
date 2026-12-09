package com.nimbusbg.audiobookcanvas.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Can this phone run the on-device analysis model (Gemma 4 E4B, a ~4.6-5.2 GB Q4_0 GGUF + ~0.9 GB context)?
 * Pure, JVM-tested; the engine (debug builds: {@code LocalGemmaFactory}) gathers the facts.
 *
 * <ul>
 * <li>{@link Verdict#CANNOT_RUN}: no arm64, or a CPU without the dotprod + i8mm instructions the engine is
 *     compiled for (it would crash with SIGILL), or under ~8 GB of RAM (the model + context cannot fit).
 *     Settings refuses the choice.</li>
 * <li>{@link Verdict#MISSING_MODEL}: the phone could run it but the .gguf is not there. Refused too.</li>
 * <li>{@link Verdict#STRUGGLES}: 8 GB-class phones: it loads, but Android may close the app (or others)
 *     mid-run. Settings warns and lets the user go ahead.</li>
 * <li>{@link Verdict#OK}: 12 GB-class phones (measured: an 11 GB phone runs it, swapping ~6 GB).</li>
 * </ul>
 */
public final class LocalModelCheck
{
    public enum Verdict { OK, STRUGGLES, MISSING_MODEL, CANNOT_RUN }

    public enum Reason { NOT_ARM64, CPU_FEATURES, RAM_TOO_LOW, RAM_TIGHT, MODEL_MISSING }

    /** Below this the model + context cannot fit ("8 GB" phones report a little under 8e9). Same floor as the engine gate. */
    public static final long MIN_TOTAL_RAM = 7_500_000_000L;
    /** From this up it runs without Android killing it ("12 GB" phones; an "11 GB" report is ~11.6e9). */
    public static final long COMFORTABLE_TOTAL_RAM = 11_000_000_000L;

    public static final class Result
    {
        public final Verdict verdict;
        public final List<Reason> reasons;
        public final long totalRamBytes;

        Result(Verdict verdict, List<Reason> reasons, long totalRamBytes)
        {
            this.verdict = verdict;
            this.reasons = Collections.unmodifiableList(reasons);
            this.totalRamBytes = totalRamBytes;
        }
    }

    private LocalModelCheck() { }

    public static Result assess(boolean arm64, boolean cpuFeatures, long totalRamBytes, boolean modelPresent)
    {
        List<Reason> reasons = new ArrayList<>();
        if (!arm64) { reasons.add(Reason.NOT_ARM64); }
        if (arm64 && !cpuFeatures) { reasons.add(Reason.CPU_FEATURES); }
        if (totalRamBytes < MIN_TOTAL_RAM) { reasons.add(Reason.RAM_TOO_LOW); }
        if (!reasons.isEmpty())
        {
            return new Result(Verdict.CANNOT_RUN, reasons, totalRamBytes);
        }
        if (!modelPresent)
        {
            reasons.add(Reason.MODEL_MISSING);
            return new Result(Verdict.MISSING_MODEL, reasons, totalRamBytes);
        }
        if (totalRamBytes < COMFORTABLE_TOTAL_RAM)
        {
            reasons.add(Reason.RAM_TIGHT);
            return new Result(Verdict.STRUGGLES, reasons, totalRamBytes);
        }
        return new Result(Verdict.OK, reasons, totalRamBytes);
    }

    /** "11.6 GB". */
    public static String gb(long bytes)
    {
        return String.format(java.util.Locale.getDefault(), "%.1f GB", bytes / 1e9);
    }
}
