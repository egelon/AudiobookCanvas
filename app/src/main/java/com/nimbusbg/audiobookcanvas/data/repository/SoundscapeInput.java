package com.nimbusbg.audiobookcanvas.data.repository;

import java.io.File;

/**
 * One placed input of a block's baked soundscape (soundscape Phase C, task 16) — the
 * unit {@code AudioMixingRepository.mixSoundscape} consumes. Produced purely by
 * {@code SoundscapeInputBuilder} from a scene's selected layers + the block timeline +
 * the one-shot schedule.
 *
 * <p>Plain POJO with NO Android/Room dependency so the assembly that builds these stays
 * unit-testable headlessly.</p>
 *
 * <ul>
 *   <li>{@code role} — {@code "BED"} or {@code "ONESHOT"} (matches {@code SceneLayer.role}).</li>
 *   <li>{@code volume} — 0..100.</li>
 *   <li>{@code startUs}/{@code endUs} — the scene's time window on the page audio (µs).</li>
 *   <li>{@code looping} — advisory: a bed wants to loop-to-fill its window. (The bundled
 *       {@code android_audio_mixer} library only supports MIXER-WIDE looping, so v1
 *       cannot honor this per-input; see the task-16 handoff entry.)</li>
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
