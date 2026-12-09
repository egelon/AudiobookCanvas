package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** The stored switch "Use a dedicated Bulgarian voice model": its default and the rule that reads it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class BgModelSwitchTest
{
    private Context ctx;

    @Before
    public void setUp()
    {
        ctx = ApplicationProvider.getApplicationContext();
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear().commit();
    }

    @Test
    public void offUntilTheUserTurnsItOn()
    {
        assertFalse(VoicePreferences.isBgModelEnabled(ctx));
        assertFalse(VoicePreferences.prefersBulgarianModel(ctx, VoiceMode.LOCAL_NEURAL, "bg_BG"));
    }

    @Test
    public void xmlDefault_matchesTheReaderDefault()
    {
        // The Settings screen writes its XML defaults on first open; they must not turn it on.
        PreferenceManager.setDefaultValues(ctx, R.xml.root_preferences, true);
        assertFalse(PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean(VoicePreferences.KEY_BG_DEDICATED_MODEL, true));
    }

    @Test
    public void on_routesBulgarianSpeechOfTheOnDeviceModelEnginesOnly()
    {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putBoolean(VoicePreferences.KEY_BG_DEDICATED_MODEL, true).commit();
        assertTrue(VoicePreferences.isBgModelEnabled(ctx));
        assertTrue(VoicePreferences.prefersBulgarianModel(ctx, VoiceMode.LOCAL_NEURAL, "bg_BG"));
        assertTrue(VoicePreferences.prefersBulgarianModel(ctx, VoiceMode.KITTEN, "bg_BG"));
        assertFalse(VoicePreferences.prefersBulgarianModel(ctx, VoiceMode.LOCAL_NEURAL, "en_US"));
        assertFalse(VoicePreferences.prefersBulgarianModel(ctx, VoiceMode.OPENAI, "bg_BG"));
        assertFalse(VoicePreferences.prefersBulgarianModel(ctx, VoiceMode.ON_DEVICE, "bg_BG"));
    }
}
