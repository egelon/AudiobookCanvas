package com.nimbusbg.audiobookcanvas.data.repository;

import android.os.SystemClock;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

/**
 * What the analysis model is doing right now, for the import and "Preparing text file" screens: loading
 * the on-device model, which chain step of which chunk is running, and (on-device) live token progress.
 * A chunk on the phone takes ~20 minutes, so without this the screens look frozen.
 *
 * <p>Process-wide static LiveData (like the model installers): the work outlives any screen. Writers are
 * the chain runner ({@link CloudLlmRepository}) and the on-device engine (tokens); any thread may post.
 * Token updates are throttled to ~4 per second.</p>
 */
public final class ModelActivity
{
    public enum Phase { IDLE, LOADING_MODEL, MODEL_LOADED, STEP_STARTED, READING, WRITING, FAILED }

    /** Immutable snapshot. */
    public static final class State
    {
        public final Phase phase;
        /** Human name of the model, e.g. "On-device Gemma". */
        public final String model;
        /** Chain step key ("profile", "cast", ...) or a single call's name; null when idle. */
        public final String step;
        /** 1-based step number and step count (0 when not a chain step). */
        public final int stepIndex;
        public final int stepCount;
        /** READING: prompt tokens done / total. WRITING: tokens generated (done). */
        public final int done;
        public final int total;
        public final double tokensPerSecond;
        /** MODEL_LOADED: load time; FAILED: null. */
        public final long loadMillis;
        public final String detail;
        /** When the current step started (elapsedRealtime). */
        public final long stepStartedAt;

        State(Phase phase, String model, String step, int stepIndex, int stepCount, int done, int total,
              double tokensPerSecond, long loadMillis, String detail, long stepStartedAt)
        {
            this.phase = phase;
            this.model = model;
            this.step = step;
            this.stepIndex = stepIndex;
            this.stepCount = stepCount;
            this.done = done;
            this.total = total;
            this.tokensPerSecond = tokensPerSecond;
            this.loadMillis = loadMillis;
            this.detail = detail;
            this.stepStartedAt = stepStartedAt;
        }
    }

    private static final MutableLiveData<State> LIVE = new MutableLiveData<>(idleState(null));
    private static volatile State current = LIVE.getValue();
    private static volatile long lastTokenPost;

    private ModelActivity() { }

    public static LiveData<State> get()
    {
        return LIVE;
    }

    private static State idleState(String model)
    {
        return new State(Phase.IDLE, model, null, 0, 0, 0, 0, 0, 0, null, 0);
    }

    private static synchronized void post(State s)
    {
        current = s;
        LIVE.postValue(s);
    }

    public static void loadingModel(String model)
    {
        post(new State(Phase.LOADING_MODEL, model, null, 0, 0, 0, 0, 0, 0, null, SystemClock.elapsedRealtime()));
    }

    public static void modelLoaded(String model, long millis)
    {
        post(new State(Phase.MODEL_LOADED, model, null, 0, 0, 0, 0, 0, millis, null, SystemClock.elapsedRealtime()));
    }

    /** A request starts: a chain step (index/count &gt; 0) or a single call (0/0). */
    public static void stepStarted(String model, String step, int index, int count)
    {
        State c = current;
        post(new State(Phase.STEP_STARTED, model, step, index, count, 0, 0, 0, c.loadMillis, null,
                SystemClock.elapsedRealtime()));
    }

    /** On-device: the prompt is being read ({@code done} of {@code total} tokens). */
    public static void reading(int done, int total)
    {
        tokens(Phase.READING, done, total, 0);
    }

    /** On-device: {@code generated} tokens written so far at {@code tokensPerSecond}. */
    public static void writing(int generated, double tokensPerSecond)
    {
        tokens(Phase.WRITING, generated, 0, tokensPerSecond);
    }

    private static void tokens(Phase phase, int done, int total, double tps)
    {
        long now = SystemClock.elapsedRealtime();
        State c = current;
        if (c.phase == phase && now - lastTokenPost < 250) { return; }
        lastTokenPost = now;
        post(new State(phase, c.model, c.step, c.stepIndex, c.stepCount, done, total, tps, c.loadMillis, null,
                c.stepStartedAt));
    }

    public static void failed(String model, String detail)
    {
        State c = current;
        post(new State(Phase.FAILED, model, c.step, c.stepIndex, c.stepCount, 0, 0, 0, 0, detail, c.stepStartedAt));
    }

    public static void idle()
    {
        post(idleState(current.model));
    }
}
