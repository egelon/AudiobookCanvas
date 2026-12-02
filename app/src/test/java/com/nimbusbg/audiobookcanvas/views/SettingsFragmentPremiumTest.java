package com.nimbusbg.audiobookcanvas.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import androidx.fragment.app.FragmentActivity;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SecureKeyStore;
import com.nimbusbg.audiobookcanvas.util.VaultTestSupport;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/**
 * The premium rows on the Settings screen: the two key fields reach the vault, an edit re-locks the
 * provider, and a premium voice engine can only be chosen on a validated key.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SettingsFragmentPremiumTest
{
    private Application app;

    @Before
    public void setUp()
    {
        app = ApplicationProvider.getApplicationContext();
        VaultTestSupport.install();
        PreferenceManager.getDefaultSharedPreferences(app).edit().clear().commit();
        app.getSharedPreferences(SecureKeyStore.FILE, Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown()
    {
        VaultTestSupport.uninstall();
    }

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
    public void premiumEngine_withoutValidatedKey_isRefused()
    {
        SettingsFragment fragment = openSettings();
        ListPreference engine = fragment.findPreference(VoicePreferences.KEY_VOICE_ENGINE);
        assertNotNull(engine);
        String before = engine.getValue();

        assertFalse(engine.callChangeListener(VoicePreferences.ENGINE_ELEVENLABS));
        assertFalse(engine.callChangeListener(VoicePreferences.ENGINE_SONIOX));

        assertEquals(before, engine.getValue());
    }

    @Test
    public void premiumEngine_withKeyButNotValidated_isRefused()
    {
        PremiumKeys.setKey(app, PremiumKeys.Provider.ELEVENLABS, "k");
        SettingsFragment fragment = openSettings();
        ListPreference engine = fragment.findPreference(VoicePreferences.KEY_VOICE_ENGINE);
        assertNotNull(engine);

        assertFalse(engine.callChangeListener(VoicePreferences.ENGINE_ELEVENLABS));
    }

    @Test
    public void premiumEngine_withValidatedKey_isAccepted()
    {
        PremiumKeys.setKey(app, PremiumKeys.Provider.ELEVENLABS, "k");
        PremiumKeys.markValidated(app, PremiumKeys.Provider.ELEVENLABS, "k");
        SettingsFragment fragment = openSettings();
        ListPreference engine = fragment.findPreference(VoicePreferences.KEY_VOICE_ENGINE);
        assertNotNull(engine);

        assertTrue(engine.callChangeListener(VoicePreferences.ENGINE_ELEVENLABS));
        // the other provider has no validated key, so it is still refused
        assertFalse(engine.callChangeListener(VoicePreferences.ENGINE_SONIOX));
    }

    @Test
    public void premiumKeyField_writesVault()
    {
        SettingsFragment fragment = openSettings();
        EditTextPreference field = fragment.findPreference(PremiumKeys.keyName(PremiumKeys.Provider.ELEVENLABS));
        assertNotNull(field);

        field.setText("k");

        assertEquals("k", SecureKeyStore.get(app).read("elevenlabs_API_key"));
        assertFalse(PreferenceManager.getDefaultSharedPreferences(app).contains("elevenlabs_API_key"));
    }

    @Test
    public void premiumKeyField_showsTheStoredKey()
    {
        PremiumKeys.setKey(app, PremiumKeys.Provider.SONIOX, "stored");
        SettingsFragment fragment = openSettings();
        EditTextPreference field = fragment.findPreference(PremiumKeys.keyName(PremiumKeys.Provider.SONIOX));
        assertNotNull(field);

        assertEquals("stored", field.getText());
        assertEquals("stored", PremiumKeys.getKey(app, PremiumKeys.Provider.SONIOX));
    }

    @Test
    public void editingPremiumKey_clearsPause()
    {
        PremiumKeys.setKey(app, PremiumKeys.Provider.ELEVENLABS, "old");
        PremiumKeys.markValidated(app, PremiumKeys.Provider.ELEVENLABS, "old");
        PremiumKeys.setPaused(app, PremiumKeys.Provider.ELEVENLABS, "out of credits");
        SettingsFragment fragment = openSettings();
        EditTextPreference field = fragment.findPreference(PremiumKeys.keyName(PremiumKeys.Provider.ELEVENLABS));
        assertNotNull(field);

        assertTrue(field.callChangeListener("new"));

        assertNull(PremiumKeys.pausedReason(app, PremiumKeys.Provider.ELEVENLABS));
    }

    @Test
    public void editingPremiumKey_relocksTheEngine()
    {
        PremiumKeys.setKey(app, PremiumKeys.Provider.ELEVENLABS, "old");
        PremiumKeys.markValidated(app, PremiumKeys.Provider.ELEVENLABS, "old");
        SettingsFragment fragment = openSettings();
        EditTextPreference field = fragment.findPreference(PremiumKeys.keyName(PremiumKeys.Provider.ELEVENLABS));
        ListPreference engine = fragment.findPreference(VoicePreferences.KEY_VOICE_ENGINE);
        assertNotNull(field);
        assertNotNull(engine);

        assertTrue(field.callChangeListener("new"));   // the way the dialog saves: the listener first,
        field.setText("new");                          // then the value

        assertFalse(PremiumKeys.isReady(app, PremiumKeys.Provider.ELEVENLABS));
        assertFalse(engine.callChangeListener(VoicePreferences.ENGINE_ELEVENLABS));
    }
}
