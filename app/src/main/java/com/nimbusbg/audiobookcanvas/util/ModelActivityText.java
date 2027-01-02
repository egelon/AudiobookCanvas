package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.os.SystemClock;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.ModelActivity;

import java.util.Locale;

/**
 * Human wording for {@link ModelActivity}: a headline (model + step) and a detail line (live progress),
 * shared by the import screen, the Preparing screen and the processing notification.
 */
public final class ModelActivityText
{
    private ModelActivityText() { }

    /** The chain step / call key as a lower-case phrase ("finding the characters"). */
    public static String step(Context ctx, String step)
    {
        if (step == null) { return ctx.getString(R.string.model_step_other); }
        switch (step)
        {
            case "profile": return ctx.getString(R.string.model_step_profile);
            case "cast": return ctx.getString(R.string.model_step_cast);
            case "speakers": return ctx.getString(R.string.model_step_speakers);
            case "scenes": return ctx.getString(R.string.model_step_scenes);
            case "sound": return ctx.getString(R.string.model_step_sound);
            case "delivery": return ctx.getString(R.string.model_step_delivery);
            case "timing": return ctx.getString(R.string.model_step_timing);
            case "text_language_response": return ctx.getString(R.string.model_step_language);
            default:
                return step.contains("translat") ? ctx.getString(R.string.model_step_translation)
                        : ctx.getString(R.string.model_step_other);
        }
    }

    /** Headline, or null when idle. */
    public static String headline(Context ctx, ModelActivity.State s)
    {
        if (s == null || s.phase == ModelActivity.Phase.IDLE) { return null; }
        switch (s.phase)
        {
            case LOADING_MODEL:
                return ctx.getString(R.string.model_activity_loading, s.model);
            case CHECKING_CHIP:
                return ctx.getString(R.string.model_activity_checking_chip, s.model);
            case MODEL_LOADED:
                return ctx.getString(R.string.model_activity_loaded, s.model, duration(s.loadMillis));
            case FAILED:
                if (s.detail != null && s.detail.startsWith(BatteryReserve.ERROR_PREFIX))
                {
                    return ctx.getString(R.string.model_activity_battery,
                            s.detail.substring(BatteryReserve.ERROR_PREFIX.length()));
                }
                return ctx.getString(R.string.model_activity_failed, s.model, s.detail);
            default:
                return s.stepCount > 0
                        ? ctx.getString(R.string.model_activity_step, s.model, s.stepIndex, s.stepCount, step(ctx, s.step))
                        : ctx.getString(R.string.model_activity_call, s.model, step(ctx, s.step));
        }
    }

    /** Live progress under the headline, or null. */
    public static String detail(Context ctx, ModelActivity.State s)
    {
        if (s == null) { return null; }
        String elapsed = s.stepStartedAt > 0 ? duration(SystemClock.elapsedRealtime() - s.stepStartedAt) : "";
        switch (s.phase)
        {
            case STEP_STARTED:
                return ctx.getString(R.string.model_activity_waiting, elapsed);
            case READING:
                return ctx.getString(R.string.model_activity_reading, s.done, s.total, elapsed);
            case WRITING:
                return String.format(Locale.getDefault(), ctx.getString(R.string.model_activity_writing),
                        s.done, s.tokensPerSecond, elapsed);
            case COOLING:
                if (s.coolMode == CooldownPolicy.Mode.FIXED.ordinal())
                {
                    return ctx.getString(R.string.model_activity_cooling, duration(s.done * 1000L));
                }
                if (s.coolMode == CooldownPolicy.Mode.TEMPERATURE.ordinal() && !Double.isNaN(s.tempNow))
                {
                    return ctx.getString(R.string.model_activity_cooling_temp,
                            String.format(Locale.getDefault(), "%.1f", s.tempNow),
                            String.format(Locale.getDefault(), "%.1f", s.tempTarget), duration(s.done * 1000L));
                }
                return ctx.getString(R.string.model_activity_cooling_hot, duration(s.done * 1000L));
            default:
                return null;
        }
    }

    /** 0..1 while the prompt is read (determinate bar), else -1 (indeterminate). */
    public static float fraction(ModelActivity.State s)
    {
        if (s != null && s.phase == ModelActivity.Phase.READING && s.total > 0)
        {
            return Math.min(1f, s.done / (float) s.total);
        }
        return -1f;
    }

    /** "45 s", "3 m 12 s". */
    public static String duration(long millis)
    {
        long sec = Math.max(0, millis / 1000);
        return sec < 60 ? sec + " s" : (sec / 60) + " m " + (sec % 60) + " s";
    }
}
