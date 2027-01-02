package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Process;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivityManager;
import org.robolectric.shadows.ShadowProcess;

import java.io.File;

/** What the app remembers about the phone's AI chip, and what it says about it in Settings. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class LocalChipTest
{
    private final Application app = ApplicationProvider.getApplicationContext();

    @Test
    public void aRefusalHoldsForItsVersionOnly()
    {
        assertTrue("untried: try it", LocalChip.mayUse(app, "v1"));
        assertFalse(LocalChip.isApproved(app, "v1"));
        LocalChip.approve(app, "v1", 61);
        assertTrue(LocalChip.isApproved(app, "v1"));
        assertFalse("another model is checked again", LocalChip.isApproved(app, "v2"));

        LocalChip.refuse(app, "v1", LocalChip.Refusal.FAILED);
        assertFalse(LocalChip.mayUse(app, "v1"));
        assertFalse(LocalChip.isApproved(app, "v1"));
        assertTrue(LocalChip.mayUse(app, "v2"));
        LocalChip.forget(app);
        assertTrue(LocalChip.mayUse(app, "v1"));
    }

    @Test
    public void switchedOff_theChipIsNotUsed()
    {
        LocalChip.approve(app, "v1", 64);
        PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean(LocalChip.KEY, false).apply();
        assertFalse(LocalChip.mayUse(app, "v1"));
        assertEquals(app.getString(R.string.local_chip_off), LocalChip.summary(app));
    }

    @Test
    public void aVersionNamesTheModelAndItsAddOns()
    {
        File model = new File(app.getFilesDir(), "m.gguf");
        String v = LocalChip.version(app, model, "timing=a@1\n");
        assertEquals(v, LocalChip.version(app, model, "timing=a@1\n"));
        assertNotEquals(v, LocalChip.version(app, model, "timing=a@2\n"));
        assertNotEquals(v, LocalChip.version(app, new File(app.getFilesDir(), "n.gguf"), "timing=a@1\n"));
    }

    private LocalChip.Refusal nextStartAfter(int reason)
    {
        ShadowProcess.setPid(4000);
        LocalChip.inUse(app);
        assertNull("still the same process", LocalChip.endOnChip(app));
        shadowOf((ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE)).addApplicationExitInfo(
                ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                        .setProcessName(app.getPackageName()).setPid(4000).setReason(reason).build());
        ShadowProcess.setPid(4001);
        LocalChip.Refusal end = LocalChip.endOnChip(app);
        assertNull("told once", LocalChip.endOnChip(app));
        return end;
    }

    @Test
    public void aNativeFaultWithTheModelOnTheChip_isBlamedOnIt()
    {
        assertEquals(LocalChip.Refusal.CRASHED, nextStartAfter(ApplicationExitInfo.REASON_CRASH_NATIVE));
    }

    @Test
    public void lackOfMemoryWithTheModelOnTheChip_isBlamedOnIt()
    {
        assertEquals(LocalChip.Refusal.MEMORY, nextStartAfter(ApplicationExitInfo.REASON_LOW_MEMORY));
    }

    @Test
    public void anyOtherEnd_isNot()
    {
        assertNull(nextStartAfter(ApplicationExitInfo.REASON_USER_REQUESTED));
        assertNull("nothing was on the chip", LocalChip.endOnChip(app));
    }

    @Test
    public void aModelThatLeftTheChip_saysNothingAboutIt()
    {
        ShadowProcess.setPid(4000);
        LocalChip.inUse(app);
        LocalChip.notInUse(app);
        ShadowProcess.setPid(4001);
        assertNull(LocalChip.endOnChip(app));
    }

    @Test
    public void theSummaryGivesTheStateAndBothTimes()
    {
        assertEquals(app.getString(R.string.local_chip_untried), LocalChip.summary(app));
        assertNull(LocalChip.lastPassage(app));
        LocalChip.passageDone(app, false, 600_000);
        assertEquals(app.getString(R.string.local_chip_last_on_processor, ModelActivityText.duration(600_000)),
                LocalChip.lastPassage(app));

        LocalChip.approve(app, "v1", 61);
        LocalChip.passageDone(app, true, 185_000);
        assertEquals(app.getString(R.string.local_chip_last_on_chip, ModelActivityText.duration(185_000)),
                LocalChip.lastPassage(app));
        assertEquals(app.getString(R.string.local_chip_good, 61, ChipTrial.PLACES) + "\n"
                + app.getString(R.string.local_chip_times_both, ModelActivityText.duration(185_000),
                ModelActivityText.duration(600_000)), LocalChip.summary(app));
    }
}
