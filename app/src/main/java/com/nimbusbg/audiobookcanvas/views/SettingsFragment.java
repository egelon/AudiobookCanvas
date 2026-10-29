package com.nimbusbg.audiobookcanvas.views;

import android.os.Bundle;

import androidx.lifecycle.ViewModelProvider;
import androidx.preference.EditTextPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.viewmodels.SettingsViewModel;

public class SettingsFragment extends PreferenceFragmentCompat
{
    private static final String KEY_VALIDATE_API_KEY = "validate_openai_API_key";

    private SettingsViewModel settingsViewModel;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey)
    {
        //read the shared preferences xml file and map it to whatever keys you have in your layout of your settings screen
        //this sets the values of the Shared Preferences object
        setPreferencesFromResource(R.xml.root_preferences, rootKey);

        settingsViewModel = new ViewModelProvider(this).get(SettingsViewModel.class);

        EditTextPreference apiKeyPreference = findPreference(ApiKeyPreferences.KEY_OPENAI_API_KEY);
        Preference validatePreference = findPreference(KEY_VALIDATE_API_KEY);
        if (apiKeyPreference == null || validatePreference == null)
        {
            return;
        }

        // Editing the key invalidates it (the stored validation is bound to the old key's hash).
        apiKeyPreference.setOnPreferenceChangeListener((preference, newValue) -> {
            settingsViewModel.onKeyEdited((String) newValue);
            return true;
        });

        validatePreference.setOnPreferenceClickListener(preference -> {
            settingsViewModel.validateKey();
            return true;
        });

        settingsViewModel.getKeyState().observe(this, state -> {
            switch (state.status)
            {
                case MISSING:
                    validatePreference.setEnabled(false);
                    validatePreference.setSummary(R.string.validate_api_key_summary_missing);
                    break;
                case CHECKING:
                    validatePreference.setEnabled(false);
                    validatePreference.setSummary(R.string.validate_api_key_summary_checking);
                    break;
                case VALID:
                    validatePreference.setEnabled(true);
                    validatePreference.setSummary(R.string.validate_api_key_summary_valid);
                    break;
                case INVALID:
                    validatePreference.setEnabled(true);
                    validatePreference.setSummary(R.string.validate_api_key_summary_invalid);
                    break;
                case UNVERIFIED:
                    validatePreference.setEnabled(true);
                    validatePreference.setSummary(getString(R.string.validate_api_key_summary_unverified, state.detail));
                    break;
                default:
                    validatePreference.setEnabled(true);
                    validatePreference.setSummary(R.string.validate_api_key_summary_unvalidated);
                    break;
            }
        });
    }
}
