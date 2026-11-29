package com.nimbusbg.audiobookcanvas.data.repository;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.soundgen.Sa3Engine;

/**
 * What the on-device sound generator is doing right now, for the generator card and the processing
 * notification: waiting (for the phone to cool or for the big-model lease, and which), loading, or
 * which sound of which scene it is making.
 *
 * <p>Process-wide static LiveData, like {@link ModelActivity}: the work outlives any screen, and there
 * is one generator. Any thread may post. Who posts what: the scene job that asked for the sounds
 * (only it knows the scene) posts {@link #waiting}, {@link #loading} and {@link #generating} as its
 * {@link SoundGenRepository.Listener} is called; {@link SoundGenRepository} posts {@link #idle} when
 * a batch ends, whatever its result, so a status can never outlive its batch. That idle also wipes a
 * {@link #failed} posted during the batch: post it AFTER {@code ensureGeneratedSync} has returned.
 * A failure stays until the next post, so the scene job that posted it takes it down when it ends
 * ({@link #clearFailed}): it can never outlive its job.</p>
 */
public final class SoundGenActivity
{
    public enum Phase { IDLE, WAITING, LOADING, GENERATING, FAILED }

    /** Immutable snapshot. */
    public static final class State
    {
        public final Phase phase;
        /**
         * WAITING: what the generator waits for (the phone to cool, the analysis model, another
         * model's load or another batch, or the voice engine still speaking). Null in every other phase.
         */
        @Nullable
        public final BigModelGate.WaitReason waitReason;
        /** The scene the sounds are for; 0 when idle. */
        public final int sceneId;
        /** GENERATING: the sound being made, e.g. "'desert' bed (intense)". Null otherwise. */
        @Nullable
        public final String cueLabel;
        /**
         * GENERATING: what the engine is doing to that sound. The batch runs stage by stage, and
         * {@link #done} counts from 0 again in each, so read {@code done} and {@code step} against
         * this, never against {@code steps == 0}. Null in every other phase.
         */
        @Nullable
        public final Sa3Engine.Stage stage;
        /** New sounds of this batch already through {@link #stage}, and how many it makes in all. */
        public final int done;
        public final int total;
        /** The diffusion step now running, of {@code steps}; both 0 in a stage that has no steps. */
        public final int step;
        public final int steps;
        /** Measured seconds of work per sound so far; 0 until one is known. */
        public final double secondsPerSound;
        /** FAILED: why, for the card. Null otherwise. */
        @Nullable
        public final String detail;

        State(Phase phase, @Nullable BigModelGate.WaitReason waitReason, int sceneId, @Nullable String cueLabel,
              @Nullable Sa3Engine.Stage stage, int done, int total, int step, int steps, double secondsPerSound,
              @Nullable String detail)
        {
            this.phase = phase;
            this.waitReason = waitReason;
            this.sceneId = sceneId;
            this.cueLabel = cueLabel;
            this.stage = stage;
            this.done = done;
            this.total = total;
            this.step = step;
            this.steps = steps;
            this.secondsPerSound = secondsPerSound;
            this.detail = detail;
        }

        /**
         * GENERATING: the "n" of "n of {@link #total}", the sound being made, by the rule the scene's
         * own caption uses ({@link SceneSoundSource#soundNumber}), so the card and the row always
         * agree and the number never counts up once per stage. 0 in every other phase.
         */
        public int soundNumber()
        {
            return stage == null ? 0 : SceneSoundSource.soundNumber(stage, done, total);
        }
    }

    private static final State IDLE = new State(Phase.IDLE, null, 0, null, null, 0, 0, 0, 0, 0, null);
    private static final MutableLiveData<State> LIVE = new MutableLiveData<>(IDLE);
    /** The last state posted: {@code postValue} reaches the LiveData only on the main thread's next turn. */
    private static volatile State current = IDLE;

    private SoundGenActivity() { }

    public static LiveData<State> get()
    {
        return LIVE;
    }

    /** The last state posted, from any thread (the LiveData lags it by a main-thread turn). */
    public static State current()
    {
        return current;
    }

    private static synchronized void post(State s)
    {
        current = s;
        LIVE.postValue(s);
    }

    /**
     * The batch for {@code sceneId} waits: for the phone to cool, or for the big-model lease. Posted
     * again at every re-check.
     */
    public static void waiting(int sceneId, BigModelGate.WaitReason reason)
    {
        post(new State(Phase.WAITING, reason, sceneId, null, null, 0, 0, 0, 0, 0, null));
    }

    /** The batch holds the lease and a model is being loaded; no sound is being diffused yet. */
    public static void loading(int sceneId, int total)
    {
        post(new State(Phase.LOADING, null, sceneId, null, null, 0, total, 0, 0, 0, null));
    }

    /**
     * A sound is being made.
     *
     * @param stage what the engine is doing to it; {@code done} is the count within this stage
     * @param step  the 1-based diffusion step now running, of {@code steps}; pass 0 and 0 for the
     *              stages that have no steps (never divide by {@code steps})
     */
    public static void generating(int sceneId, String cueLabel, Sa3Engine.Stage stage, int done, int total,
                                  int step, int steps, double secondsPerSound)
    {
        post(new State(Phase.GENERATING, null, sceneId, cueLabel, stage, done, total, step, steps,
                secondsPerSound, null));
    }

    /**
     * Generation for {@code sceneId} failed. It stays until the next post, so post it after the call
     * into {@link SoundGenRepository} has returned (the end of a batch posts idle).
     */
    public static void failed(int sceneId, @Nullable String detail)
    {
        post(new State(Phase.FAILED, null, sceneId, null, null, 0, 0, 0, 0, 0, detail));
    }

    public static void idle()
    {
        post(IDLE);
    }

    /**
     * The job of {@code sceneId} is over: a failure it posted has been shown for as long as it
     * mattered. Goes idle only if that failure is still the last post (one step with the check, so
     * another scene's batch is never wiped).
     */
    public static synchronized void clearFailed(int sceneId)
    {
        if (current.phase == Phase.FAILED && current.sceneId == sceneId)
        {
            post(IDLE);
        }
    }
}
