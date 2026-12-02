package com.nimbusbg.audiobookcanvas.views;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.fragment.app.FragmentActivity;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SoundGenSupport;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.VaultTestSupport;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;

import java.util.Arrays;

/**
 * The Settings screen on a phone that fails the sound-generation gate. The Robolectric host is
 * such a phone (no arm64 ABI), which the test asserts first so it cannot pass for another reason.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SettingsFragmentSoundSourceTest
{
    private static SettingsFragment openSettings()
    {
        ActivityController<FragmentActivity> controller = Robolectric.buildActivity(FragmentActivity.class);
        controller.get().setTheme(R.style.Theme_AudiobookCanvas);
        controller.setup();
        SettingsFragment fragment = new SettingsFragment();
        controller.get().getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment).commitNow();
        return fragment;
    }

    @Test
    public void unsupportedPhone_offersOnlyPacks_resetsAStoredGenerate_andHidesTheModelRows()
    {
        Application app = ApplicationProvider.getApplicationContext();
        assertFalse(SoundGenSupport.isDeviceSupported(app));
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putString(SoundscapePreferences.KEY_SOUND_SOURCE, SoundscapePreferences.SOURCE_GENERATE).commit();

        SettingsFragment fragment = openSettings();

        ListPreference source = fragment.findPreference(SoundscapePreferences.KEY_SOUND_SOURCE);
        Preference model = fragment.findPreference("soundgen_model");
        Preference licence = fragment.findPreference("soundgen_licence");
        assertNotNull(source);
        assertNotNull(model);
        assertNotNull(licence);
        // Only the on-phone choice goes: ElevenLabs sounds run on any phone.
        assertArrayEquals(new CharSequence[]{SoundscapePreferences.SOURCE_PACKS, SoundscapePreferences.SOURCE_ELEVENLABS},
                source.getEntryValues());
        assertArrayEquals(new CharSequence[]{app.getString(R.string.sound_source_option_packs),
                app.getString(R.string.sound_source_option_elevenlabs)}, source.getEntries());
        assertEquals(SoundscapePreferences.SOURCE_PACKS, source.getValue());
        assertFalse(SoundscapePreferences.prefersGeneration(app));
        assertFalse(model.isVisible());
        assertFalse(licence.isVisible());
    }

    /** A paid source is chosen only on a validated key; the stored choice stays as it was. */
    @Test
    public void soundSource_elevenLabsWithoutKey_refused()
    {
        Application app = ApplicationProvider.getApplicationContext();
        assertFalse(SoundGenSupport.isDeviceSupported(app));
        SettingsFragment fragment = openSettings();
        ListPreference source = fragment.findPreference(SoundscapePreferences.KEY_SOUND_SOURCE);
        assertNotNull(source);
        assertTrue("the elevenlabs entry is still offered on an unsupported phone",
                Arrays.asList(source.getEntryValues()).contains(SoundscapePreferences.SOURCE_ELEVENLABS));
        String before = source.getValue();

        assertFalse(source.callChangeListener(SoundscapePreferences.SOURCE_ELEVENLABS));

        assertEquals(before, source.getValue());
        assertEquals(app.getString(R.string.premium_needs_validated_key,
                app.getString(R.string.premium_provider_elevenlabs)), ShadowToast.getTextOfLatestToast());
        assertTrue("the packs need no key", source.callChangeListener(SoundscapePreferences.SOURCE_PACKS));
    }

    @Test
    public void soundSource_elevenLabsWithValidatedKey_accepted()
    {
        Application app = ApplicationProvider.getApplicationContext();
        VaultTestSupport.install();
        try
        {
            PremiumKeys.setKey(app, PremiumKeys.Provider.ELEVENLABS, "k");
            PremiumKeys.markValidated(app, PremiumKeys.Provider.ELEVENLABS, "k");
            SettingsFragment fragment = openSettings();
            ListPreference source = fragment.findPreference(SoundscapePreferences.KEY_SOUND_SOURCE);
            assertNotNull(source);

            assertTrue(source.callChangeListener(SoundscapePreferences.SOURCE_ELEVENLABS));
        }
        finally
        {
            VaultTestSupport.uninstall();
        }
    }

    /** The voice-engine list drops its Kitten choice through the same helper; the premium engines stay. */
    @Test
    public void unsupportedPhone_voiceEngineListLosesOnlyKitten()
    {
        SettingsFragment fragment = openSettings();

        ListPreference engine = fragment.findPreference(VoicePreferences.KEY_VOICE_ENGINE);
        assertNotNull(engine);
        assertEquals(Arrays.asList("system", "local_neural", "openai", "soniox", "elevenlabs"),
                Arrays.asList(engine.getEntryValues()));
        assertEquals(5, engine.getEntries().length);
    }
}
