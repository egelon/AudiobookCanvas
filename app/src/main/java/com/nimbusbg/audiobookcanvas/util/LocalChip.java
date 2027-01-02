package com.nimbusbg.audiobookcanvas.util;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;

import androidx.preference.PreferenceManager;

import com.nimbusbg.audiobookcanvas.R;

import java.io.File;
import java.util.List;

/**
 * The phone's AI chip for the on-device analysis model: the switch in Settings, what is known about the chip
 * on this phone, and how long a passage took in each place. The engine ({@code LocalGemmaFactory}) decides with
 * {@link #mayUse}; it runs {@link ChipTrial} once per {@link #version} and stores the outcome here.
 *
 * <p>A refusal holds for one version only: another model file, add-on, app build or Android build is tried again,
 * and so is the same one after the switch was turned off and on ({@link #forget}).</p>
 */
public final class LocalChip
{
    public static final String KEY = "local_llm_chip";

    /** Why the processor does the work although the switch is on. */
    public enum Refusal
    {
        /** No Hexagon chip the engine can open. */
        NO_CHIP(R.string.local_chip_refused_no_chip),
        /** The model or its working memory did not load there. */
        LOAD(R.string.local_chip_refused_load),
        /** {@link ChipTrial}: the model alone answers differently. */
        MODEL_DIFFERS(R.string.local_chip_refused_model),
        /** {@link ChipTrial}: an add-on answers differently. */
        ADD_ON_DIFFERS(R.string.local_chip_refused_add_on),
        /** A request failed on the chip and worked on the processor. */
        FAILED(R.string.local_chip_refused_failed),
        /** The app was closed by a fault in native code while the model was on the chip. */
        CRASHED(R.string.local_chip_refused_crashed),
        /** Android closed the app for lack of memory while the model was on the chip. */
        MEMORY(R.string.local_chip_refused_memory);

        final int text;

        Refusal(int text) { this.text = text; }
    }

    // A file of its own: it describes this phone and is left out of backups.
    private static final String FILE = "local_chip";
    private static final String APPROVED = "approved", SAME = "same", REFUSED = "refused", REFUSAL = "refusal";
    private static final String USER_PID = "user_pid";
    private static final String CHIP_MILLIS = "chip_ms", PROCESSOR_MILLIS = "processor_ms", LAST_ON_CHIP = "last_on_chip";

    private LocalChip() { }

    public static boolean isOn(Context ctx)
    {
        return PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(KEY, true);
    }

    /** What a verdict about the chip holds for: this model file, these add-ons, this app build, this Android build. */
    public static String version(Context ctx, File model, String addOnsState)
    {
        long installed = 0;
        try
        {
            installed = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).lastUpdateTime;
        }
        catch (PackageManager.NameNotFoundException ignored) { }   // never for the own package
        return model.getName() + '@' + model.lastModified() + '\n' + addOnsState + installed + '\n' + Build.FINGERPRINT;
    }

    /** The switch is on and nothing speaks against the chip for this version (it may still be untried). */
    public static boolean mayUse(Context ctx, String version)
    {
        return isOn(ctx) && !version.equals(prefs(ctx).getString(REFUSED, null));
    }

    /** The chip gave the processor's answers for this version: no need to compare again. */
    public static boolean isApproved(Context ctx, String version)
    {
        return version.equals(prefs(ctx).getString(APPROVED, null));
    }

    public static void approve(Context ctx, String version, int same)
    {
        prefs(ctx).edit().putString(APPROVED, version).putInt(SAME, same).remove(REFUSED).remove(REFUSAL).apply();
    }

    public static void refuse(Context ctx, String version, Refusal why)
    {
        prefs(ctx).edit().putString(REFUSED, version).putString(REFUSAL, why.name()).remove(APPROVED).remove(SAME).apply();
    }

    /** The switch was turned on: what was found before counts no more. */
    public static void forget(Context ctx)
    {
        prefs(ctx).edit().remove(REFUSED).remove(REFUSAL).remove(APPROVED).remove(SAME).apply();
    }

    // ---------------------------------------------------------------- an end of the app while the chip was in use

    /** The chip's driver is opened or the model goes there. On disk before it returns. */
    public static void inUse(Context ctx)
    {
        prefs(ctx).edit().putInt(USER_PID, Process.myPid()).commit();
    }

    /** The model left the chip. */
    public static void notInUse(Context ctx)
    {
        prefs(ctx).edit().remove(USER_PID).apply();
    }

    /**
     * Not null, once, when the last process that had the model on the chip was ended by a fault in native code or for
     * lack of memory (the chip's memory cannot be swapped out). Any other end, like an update or the app
     * swiped away, says nothing about the chip.
     */
    public static Refusal endOnChip(Context ctx)
    {
        int pid = prefs(ctx).getInt(USER_PID, 0);
        if (pid == 0 || pid == Process.myPid()) { return null; }
        notInUse(ctx);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { return null; }   // no phone with a usable chip is older
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        List<ApplicationExitInfo> ends = am.getHistoricalProcessExitReasons(ctx.getPackageName(), pid, 1);
        int reason = ends.isEmpty() ? ApplicationExitInfo.REASON_UNKNOWN : ends.get(0).getReason();
        return reason == ApplicationExitInfo.REASON_CRASH_NATIVE ? Refusal.CRASHED
                : reason == ApplicationExitInfo.REASON_LOW_MEMORY ? Refusal.MEMORY : null;
    }

    // ---------------------------------------------------------------- time per passage

    /** A passage was analysed from start to end in one place; {@code millis} = the model's own work, without pauses. */
    public static void passageDone(Context ctx, boolean onChip, long millis)
    {
        prefs(ctx).edit().putLong(onChip ? CHIP_MILLIS : PROCESSOR_MILLIS, millis).putBoolean(LAST_ON_CHIP, onChip).apply();
    }

    /** "Last passage: 3 m 10 s on the AI chip", or null before the first one. */
    public static String lastPassage(Context ctx)
    {
        SharedPreferences p = prefs(ctx);
        if (!p.contains(LAST_ON_CHIP)) { return null; }
        boolean chip = p.getBoolean(LAST_ON_CHIP, false);
        return ctx.getString(chip ? R.string.local_chip_last_on_chip : R.string.local_chip_last_on_processor,
                ModelActivityText.duration(p.getLong(chip ? CHIP_MILLIS : PROCESSOR_MILLIS, 0)));
    }

    /** The text under the switch: what the chip does on this phone, and the last passage in each place. */
    public static String summary(Context ctx)
    {
        SharedPreferences p = prefs(ctx);
        StringBuilder s = new StringBuilder();
        String refusal = p.getString(REFUSAL, null);
        if (!isOn(ctx)) { s.append(ctx.getString(R.string.local_chip_off)); }
        else if (refusal != null) { s.append(ctx.getString(R.string.local_chip_refused, ctx.getString(textOf(refusal)))); }
        else if (p.contains(APPROVED)) { s.append(ctx.getString(R.string.local_chip_good, p.getInt(SAME, 0), ChipTrial.PLACES)); }
        else { s.append(ctx.getString(R.string.local_chip_untried)); }
        long chip = p.getLong(CHIP_MILLIS, 0), processor = p.getLong(PROCESSOR_MILLIS, 0);
        if (chip > 0 && processor > 0)
        {
            s.append('\n').append(ctx.getString(R.string.local_chip_times_both, ModelActivityText.duration(chip),
                    ModelActivityText.duration(processor)));
        }
        else if (chip > 0 || processor > 0) { s.append('\n').append(lastPassage(ctx)); }
        return s.toString();
    }

    private static int textOf(String refusal)
    {
        try
        {
            return Refusal.valueOf(refusal).text;
        }
        catch (IllegalArgumentException e)   // a name from another build of the app
        {
            return Refusal.FAILED.text;
        }
    }

    private static SharedPreferences prefs(Context ctx)
    {
        return ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }
}
