package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.BigModelGate;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenActivity;
import com.nimbusbg.soundgen.Sa3Engine;

/**
 * Human wording for {@link SoundGenActivity}: the generator card's headline and detail line on the
 * Preparing screen, and the generator's line in the processing notification. Everything is null
 * while the generator is idle. The sibling of {@link ModelActivityText}.
 *
 * <p><b>The scene.</b> A state carries the scene's database id, which is not the number the scene
 * list shows. A caller that knows the row number passes it; without one (0 or less) the id stands
 * in.</p>
 *
 * <p><b>The count.</b> The engine works stage by stage and counts its sounds from 0 again in each,
 * so the "n of m" is {@link SoundGenActivity.State#soundNumber()} (the scene caption's rule), never
 * the raw {@code done}: it reads 1 while the prompts are read, the sound being diffused after that,
 * and m while the sounds are decoded. The words in front of it say which stage it is.</p>
 */
public final class SoundGenActivityText
{
    private SoundGenActivityText() { }

    /** The card's first line, or null when idle. */
    @Nullable
    public static String headline(Context ctx, @Nullable SoundGenActivity.State s)
    {
        if (s == null)
        {
            return null;
        }
        switch (s.phase)
        {
            case WAITING:
                return ctx.getString(R.string.soundgen_card_headline_waiting);
            case LOADING:
                return ctx.getString(R.string.soundgen_card_headline_loading);
            case GENERATING:
                return ctx.getString(R.string.soundgen_card_headline, s.cueLabel);
            case FAILED:
                return ctx.getString(R.string.soundgen_card_headline_failed);
            default:
                return null;
        }
    }

    /** {@link #detail(Context, SoundGenActivity.State, int)} with the scene's id as its number. */
    @Nullable
    public static String detail(Context ctx, @Nullable SoundGenActivity.State s)
    {
        return detail(ctx, s, 0);
    }

    /**
     * The card's second line, or null when idle: why it waits, or the stage, the pace, the scene
     * and which of the batch's sounds is being made.
     *
     * @param sceneNumber the scene's row number on screen; 0 or less when unknown
     */
    @Nullable
    public static String detail(Context ctx, @Nullable SoundGenActivity.State s, int sceneNumber)
    {
        if (s == null)
        {
            return null;
        }
        int scene = sceneNumber > 0 ? sceneNumber : s.sceneId;
        switch (s.phase)
        {
            case WAITING:
                String why = waitReason(ctx, s.waitReason);
                return why == null ? ctx.getString(R.string.soundgen_card_detail_scene, scene)
                        : ctx.getString(R.string.soundgen_card_detail_waiting, why, scene);
            case LOADING:
                return s.total > 0
                        ? ctx.getResources().getQuantityString(R.plurals.soundgen_card_detail_loading,
                                s.total, scene, s.total)
                        : ctx.getString(R.string.soundgen_card_detail_scene, scene);
            case GENERATING:
                String stage = stage(ctx, s);
                // No pace until one sound is through its diffusion.
                return s.secondsPerSound > 0
                        ? ctx.getString(R.string.soundgen_card_detail, stage, s.secondsPerSound, scene,
                                s.soundNumber(), s.total)
                        : ctx.getString(R.string.soundgen_card_detail_untimed, stage, scene,
                                s.soundNumber(), s.total);
            case FAILED:
                return s.detail == null ? ctx.getString(R.string.soundgen_card_detail_scene, scene)
                        : ctx.getString(R.string.soundgen_card_detail_failed, scene, s.detail);
            default:
                return null;
        }
    }

    /** {@link #notificationLine(Context, SoundGenActivity.State, int, int)} with the scene's id as its number. */
    @Nullable
    public static String notificationLine(Context ctx, @Nullable SoundGenActivity.State s, int queuedScenes)
    {
        return notificationLine(ctx, s, queuedScenes, 0);
    }

    /**
     * The generator's one line in the processing notification, or null when idle.
     *
     * @param queuedScenes scene audio jobs queued or running, said while the generator waits
     * @param sceneNumber  the scene's row number on screen; 0 or less when unknown
     */
    @Nullable
    public static String notificationLine(Context ctx, @Nullable SoundGenActivity.State s, int queuedScenes,
                                          int sceneNumber)
    {
        if (s == null)
        {
            return null;
        }
        int scene = sceneNumber > 0 ? sceneNumber : s.sceneId;
        switch (s.phase)
        {
            case WAITING:
                int queued = Math.max(0, queuedScenes);
                return ctx.getResources().getQuantityString(waitingLine(s.waitReason), queued, queued);
            case LOADING:
                return ctx.getString(R.string.notification_sounds_loading, scene);
            case GENERATING:
                return ctx.getString(R.string.notification_sounds_generating, scene, s.soundNumber(), s.total);
            case FAILED:
                return ctx.getString(R.string.soundgen_card_headline_failed);
            default:
                return null;
        }
    }

    /**
     * 0..1 of the batch while its sounds are diffused (a determinate bar), else -1 (the bar just
     * runs). Only DIFFUSION has steps to count; never divides by a zero count.
     */
    public static float fraction(@Nullable SoundGenActivity.State s)
    {
        if (s == null || s.phase != SoundGenActivity.Phase.GENERATING
                || s.stage != Sa3Engine.Stage.DIFFUSION || s.steps <= 0 || s.total <= 0)
        {
            return -1f;
        }
        // "step" is the 1-based step now starting: the ones before it are done.
        float inFlight = Math.max(0, Math.min(s.steps, s.step - 1)) / (float) s.steps;
        return Math.max(0f, Math.min(1f, (Math.max(0, s.done) + inFlight) / s.total));
    }

    /** What the engine is doing to the sound; an unknown stage reads as the last one. */
    private static String stage(Context ctx, SoundGenActivity.State s)
    {
        if (s.stage == Sa3Engine.Stage.TEXT)
        {
            return ctx.getString(R.string.soundgen_stage_text);
        }
        if (s.stage == Sa3Engine.Stage.DIFFUSION)
        {
            return ctx.getString(R.string.soundgen_stage_diffusion, s.step, s.steps);
        }
        return ctx.getString(R.string.soundgen_stage_decode);
    }

    /** Why the generator waits, as a sentence; null when no reason was given. */
    @Nullable
    private static String waitReason(Context ctx, @Nullable BigModelGate.WaitReason reason)
    {
        if (reason == null)
        {
            return null;
        }
        switch (reason)
        {
            case COOLING:
                return ctx.getString(R.string.soundgen_wait_cooling);
            case ANALYSIS_MODEL:
                return ctx.getString(R.string.scene_caption_wait_analysis);
            case VOICE_ENGINE:
                return ctx.getString(R.string.soundgen_wait_voice_engine);
            default:
                return ctx.getString(R.string.soundgen_wait_other_model);
        }
    }

    /** The notification's waiting line for a reason; no reason reads as another model's load. */
    private static int waitingLine(@Nullable BigModelGate.WaitReason reason)
    {
        if (reason == BigModelGate.WaitReason.COOLING)
        {
            return R.plurals.notification_sounds_waiting_cooling;
        }
        if (reason == BigModelGate.WaitReason.ANALYSIS_MODEL)
        {
            return R.plurals.notification_sounds_waiting;
        }
        if (reason == BigModelGate.WaitReason.VOICE_ENGINE)
        {
            return R.plurals.notification_sounds_waiting_voice;
        }
        return R.plurals.notification_sounds_waiting_other;
    }
}
