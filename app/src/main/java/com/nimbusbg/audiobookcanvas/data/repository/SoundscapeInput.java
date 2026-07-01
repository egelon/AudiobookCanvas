package com.nimbusbg.audiobookcanvas.data.repository;

import java.io.File;

/**
 * One placed input of a block's baked soundscape — the unit
 * {@code AudioMixingRepository.mixSoundscape} consumes. ONESHOTs are produced by
 * {@code SoundscapeInputBuilder.buildWindows} (scheduled inside their scene window);
 * BEDs are produced by {@code AmbienceRenderRepository} as PRE-RENDERED exact-length
 * WAVs (loop-fill + fades/crossfades/gain envelope already baked into the samples).
 *
 * <p>Plain POJO with NO Android/Room dependency so the assembly that builds these stays
 * unit-testable headlessly.</p>
 *
 * <ul>
 *   <li>{@code role} — {@code "BED"} or {@code "ONESHOT"} (matches {@code SceneLayer.role}).</li>
 *   <li>{@code volume} — 0..100 (pre-rendered beds pass 100: their gain is baked in).</li>
 *   <li>{@code startUs}/{@code endUs} — the input's time window on the page audio (µs).</li>
 *   <li>{@code looping} — always {@code false} since the Phase 5 pre-render pipeline:
 *       beds arrive already filled to their exact window length, so nothing may loop in
 *       the mixer (mixer-wide looping is what made one-shots repeat — the old v1 bug).
 *       Kept so the mixer contract stays explicit.</li>
 *   <li>{@code oneShotTimesUs} — for a one-shot, the deterministic firing times (µs)
 *       from {@code OneShotScheduler}; empty for a bed.</li>
 * </ul>
 */
public final class SoundscapeInput {

    private final File file;
    private final String role;
    private final int volume;
    private final long startUs;
    private final long endUs;
    private final boolean looping;
    private final long[] oneShotTimesUs;

    public SoundscapeInput(File file, String role, int volume, long startUs, long endUs,
                           boolean looping, long[] oneShotTimesUs) {
        this.file = file;
        this.role = role;
        this.volume = volume;
        this.startUs = startUs;
        this.endUs = endUs;
        this.looping = looping;
        this.oneShotTimesUs = oneShotTimesUs == null ? new long[0] : oneShotTimesUs;
    }

    public File getFile() {
        return file;
    }

    public String getRole() {
        return role;
    }

    public int getVolume() {
        return volume;
    }

    public long getStartUs() {
        return startUs;
    }

    public long getEndUs() {
        return endUs;
    }

    public boolean isLooping() {
        return looping;
    }

    public long[] getOneShotTimesUs() {
        return oneShotTimesUs;
    }
}
