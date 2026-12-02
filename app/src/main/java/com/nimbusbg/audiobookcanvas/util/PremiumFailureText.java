package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.PremiumFailure;

/**
 * The one place that words a {@link PremiumFailure}, from string resources only
 * (Robolectric-tested for every kind in {@code PremiumFailureTextTest}). A scene a premium engine
 * could not voice reads "{@code <provider>: <reason>}", e.g. "ElevenLabs: out of credits".
 */
public final class PremiumFailureText
{
    private PremiumFailureText()
    {
    }

    /** Why it failed, in words; never empty. A failure with no HTTP answer never reads "HTTP 0". */
    public static String reason(Context ctx, PremiumFailure f)
    {
        switch (f.kind)
        {
            case KEY_MISSING:
                return ctx.getString(R.string.premium_reason_key_missing);
            case KEY_REJECTED:
                return ctx.getString(R.string.premium_reason_key_rejected);
            case OUT_OF_CREDITS:
                return ctx.getString(R.string.premium_reason_no_credits);
            case MISSING_PERMISSION:
                return ctx.getString(R.string.premium_reason_missing_permission);
            case RETRYABLE:
            case ONE_OFF:
            default:
                return f.httpCode > 0
                        ? ctx.getString(R.string.premium_reason_server, f.httpCode)
                        : ctx.getString(R.string.premium_reason_failed);
        }
    }

    /** The scene's error: the provider's name and the reason. */
    public static String sceneError(Context ctx, PremiumFailure f)
    {
        return ctx.getString(R.string.premium_scene_error,
                PremiumKeys.displayName(ctx, f.provider), reason(ctx, f));
    }

    /**
     * Why automatic generation is paused for {@code provider}, and how it ends: the scene list's
     * banner and the processing notification's line ("ElevenLabs is paused: out of credits. Fix it,
     * then validate the key again or press Generate.").
     *
     * @param reason the stored pause reason ({@link PremiumKeys#pausedReason}), already in words
     */
    public static String banner(Context ctx, PremiumKeys.Provider provider, String reason)
    {
        return ctx.getString(R.string.premium_paused_banner, PremiumKeys.displayName(ctx, provider), reason);
    }
}
