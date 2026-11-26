package com.nimbusbg.audiobookcanvas.views;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import androidx.lifecycle.ViewModelProvider;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.KittenModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SupertonicModelRepository;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.repository.OpenRouterConnect;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.Provider;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.viewmodels.SettingsViewModel;

public class SettingsFragment extends PreferenceFragmentCompat
{
    private static final String KEY_VALIDATE_API_KEY = "validate_openai_API_key";
    private static final String KEY_SUPERTONIC_MODEL = "supertonic_model";
    private static final String KEY_KITTEN_MODEL = "kitten_model";
    private static final String KEY_KITTEN_LICENCE = "kitten_licence";
    private static final String KEY_CLOUD_NOTE = "cloud_note";
    private static final String KEY_OPENROUTER_CONNECT = "openrouter_connect";
    private static final String KEY_GEMINI_GET_KEY = "gemini_get_key";
    private static final String KEY_VALIDATE_CLOUD_KEY = "validate_cloud_key";
    private static final String GEMINI_KEY_PAGE = "https://aistudio.google.com/apikey";

    private SettingsViewModel settingsViewModel;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey)
    {
        //read the shared preferences xml file and map it to whatever keys you have in your layout of your settings screen
        //this sets the values of the Shared Preferences object
        setPreferencesFromResource(R.xml.root_preferences, rootKey);

        settingsViewModel = new ViewModelProvider(this).get(SettingsViewModel.class);
        setUpAnalysis();
        setUpVoiceEngine();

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

    /**
     * Form screen: on medium / expanded widths (an unfolded foldable, a tablet) the preference list is
     * centred and capped at {@code content_max_width}, like the app's other form screens.
     */
    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
        RecyclerView list = getListView();
        int max = getResources().getDimensionPixelSize(R.dimen.content_max_width);
        list.setClipToPadding(false);
        list.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
        {
            int pad = Math.max(0, (v.getWidth() - max) / 2);
            if (v.getPaddingStart() != pad || v.getPaddingEnd() != pad)
            {
                v.setPaddingRelative(pad, v.getPaddingTop(), pad, v.getPaddingBottom());
            }
        });
    }

    @Override
    public void onResume()
    {
        super.onResume();
        // Back from the browser (OpenRouter sign-in, AI Studio) or after a key change elsewhere.
        settingsViewModel.refreshCloudKeyState();
    }

    /**
     * Book analysis: which model reads the book, and the selected cloud provider's key. Choosing a cloud
     * provider first asks the user to agree that book text is sent to it; only that provider's rows show.
     */
    private void setUpAnalysis()
    {
        ListPreference provider = findPreference(LlmProviderPreferences.KEY_PROVIDER);
        Preference note = findPreference(KEY_CLOUD_NOTE);
        Preference connect = findPreference(KEY_OPENROUTER_CONNECT);
        EditTextPreference openRouterKey = findPreference(LlmProviderPreferences.KEY_OPENROUTER_KEY);
        Preference geminiGetKey = findPreference(KEY_GEMINI_GET_KEY);
        EditTextPreference geminiKey = findPreference(LlmProviderPreferences.KEY_GEMINI_KEY);
        Preference validate = findPreference(KEY_VALIDATE_CLOUD_KEY);
        if (provider == null || note == null || connect == null || openRouterKey == null || geminiGetKey == null
                || geminiKey == null || validate == null)
        {
            return;
        }
        final LocalLlm.Factory local = LocalLlm.get();
        if (local != null)
        {
            // A build with an on-device engine (debug builds): offer it as a fourth choice.
            java.util.List<CharSequence> entries = new java.util.ArrayList<>(java.util.Arrays.asList(provider.getEntries()));
            java.util.List<CharSequence> values = new java.util.ArrayList<>(java.util.Arrays.asList(provider.getEntryValues()));
            if (!values.contains(LlmProviderPreferences.VALUE_LOCAL))
            {
                entries.add(getString(R.string.llm_provider_option_local));
                values.add(LlmProviderPreferences.VALUE_LOCAL);
                provider.setEntries(entries.toArray(new CharSequence[0]));
                provider.setEntryValues(values.toArray(new CharSequence[0]));
            }
        }
        else if (LlmProviderPreferences.VALUE_LOCAL.equals(provider.getValue()))
        {
            provider.setValue(LlmProviderPreferences.VALUE_OPENAI);   // a build without the engine
        }
        final Runnable showRows = () ->
        {
            Provider p = LlmProviderPreferences.getProvider(requireContext());
            if (p == Provider.LOCAL && local != null)
            {
                note.setSummary(getString(local.isAvailable(requireContext()) ? R.string.cloud_note_local
                        : R.string.cloud_note_local_missing, local.describe(requireContext())));
            }
            else
            {
                note.setSummary(p == Provider.OPENROUTER ? R.string.cloud_note_openrouter
                        : p == Provider.GEMINI ? R.string.cloud_note_gemini : R.string.cloud_note_openai);
            }
            connect.setVisible(p == Provider.OPENROUTER);
            openRouterKey.setVisible(p == Provider.OPENROUTER);
            geminiGetKey.setVisible(p == Provider.GEMINI);
            geminiKey.setVisible(p == Provider.GEMINI);
            validate.setVisible(p == Provider.OPENROUTER || p == Provider.GEMINI);
            settingsViewModel.refreshCloudKeyState();
        };
        showRows.run();

        provider.setOnPreferenceChangeListener((preference, newValue) ->
        {
            Provider p = LlmProviderPreferences.parse((String) newValue);
            if (p == Provider.OPENAI || p == Provider.LOCAL)   // nothing leaves the phone beyond today's OpenAI use
            {
                provider.setValue((String) newValue);
                showRows.run();
                return false;   // set above, so the rows update with the persisted value
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(p == Provider.OPENROUTER ? R.string.cloud_consent_title_openrouter
                            : R.string.cloud_consent_title_gemini)
                    .setMessage(p == Provider.OPENROUTER ? R.string.cloud_consent_message_openrouter
                            : R.string.cloud_consent_message_gemini)
                    .setPositiveButton(R.string.cloud_consent_confirm, (d, w) ->
                    {
                        provider.setValue((String) newValue);
                        showRows.run();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return false;
        });

        openRouterKey.setOnPreferenceChangeListener((preference, newValue) ->
        {
            settingsViewModel.onCloudKeyEdited(Provider.OPENROUTER, (String) newValue);
            return true;
        });
        geminiKey.setOnPreferenceChangeListener((preference, newValue) ->
        {
            settingsViewModel.onCloudKeyEdited(Provider.GEMINI, (String) newValue);
            return true;
        });
        validate.setOnPreferenceClickListener(preference ->
        {
            settingsViewModel.validateCloudKey();
            return true;
        });
        geminiGetKey.setOnPreferenceClickListener(preference ->
        {
            openInBrowser(Uri.parse(GEMINI_KEY_PAGE));
            return true;
        });
        connect.setOnPreferenceClickListener(preference ->
        {
            if (isOpenRouterConnected())
            {
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.openrouter_disconnect_title)
                        .setMessage(R.string.openrouter_disconnect_message)
                        .setPositiveButton(R.string.openrouter_disconnect_confirm, (d, w) ->
                        {
                            OpenRouterConnect.disconnect(requireContext());
                            openRouterKey.setText("");
                            settingsViewModel.refreshCloudKeyState();
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
            else
            {
                openInBrowser(OpenRouterConnect.start(requireContext()));
            }
            return true;
        });

        settingsViewModel.getOpenRouterConnectState().observe(this, state ->
        {
            switch (state.status)
            {
                case WAITING:
                    connect.setSummary(R.string.openrouter_connect_summary_waiting);
                    break;
                case EXCHANGING:
                    connect.setSummary(R.string.openrouter_connect_summary_exchanging);
                    break;
                case FAILED:
                    connect.setSummary(getString(R.string.openrouter_connect_summary_failed, state.detail));
                    break;
                case CONNECTED:
                    openRouterKey.setText(LlmProviderPreferences.getKey(requireContext(), Provider.OPENROUTER));
                    settingsViewModel.refreshCloudKeyState();
                    connect.setSummary(R.string.openrouter_connect_summary_connected);
                    break;
                default:
                    connect.setSummary(isOpenRouterConnected() ? R.string.openrouter_connect_summary_connected
                            : R.string.openrouter_connect_summary_idle);
                    break;
            }
        });

        settingsViewModel.getCloudKeyState().observe(this, state ->
        {
            if (LlmProviderPreferences.getProvider(requireContext()) == Provider.OPENROUTER
                    && state.status != SettingsViewModel.KeyStatus.CHECKING)
            {
                OpenRouterConnect.State cs = settingsViewModel.getOpenRouterConnectState().getValue();
                boolean busy = cs != null && (cs.status == OpenRouterConnect.Status.WAITING
                        || cs.status == OpenRouterConnect.Status.EXCHANGING || cs.status == OpenRouterConnect.Status.FAILED);
                if (!busy)
                {
                    connect.setSummary(isOpenRouterConnected() ? R.string.openrouter_connect_summary_connected
                            : R.string.openrouter_connect_summary_idle);
                }
            }
            switch (state.status)
            {
                case MISSING:
                    validate.setEnabled(false);
                    validate.setSummary(R.string.validate_cloud_key_summary_missing);
                    break;
                case CHECKING:
                    validate.setEnabled(false);
                    validate.setSummary(R.string.validate_cloud_key_summary_checking);
                    break;
                case VALID:
                    validate.setEnabled(true);
                    validate.setSummary(R.string.validate_cloud_key_summary_valid);
                    break;
                case INVALID:
                    validate.setEnabled(true);
                    validate.setSummary(R.string.validate_cloud_key_summary_invalid);
                    break;
                case UNVERIFIED:
                    validate.setEnabled(true);
                    validate.setSummary(getString(R.string.validate_cloud_key_summary_unverified, state.detail));
                    break;
                default:
                    validate.setEnabled(true);
                    validate.setSummary(R.string.validate_cloud_key_summary_unvalidated);
                    break;
            }
        });
    }

    private boolean isOpenRouterConnected()
    {
        String key = LlmProviderPreferences.getKey(requireContext(), Provider.OPENROUTER);
        return !key.isEmpty() && LlmProviderPreferences.isKeyValidated(requireContext(), Provider.OPENROUTER, key);
    }

    private void openInBrowser(Uri uri)
    {
        try
        {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        }
        catch (ActivityNotFoundException e)
        {
            Toast.makeText(requireContext(), R.string.no_browser_toast, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Voice engine list + the on-device model's download/remove entry. An unset engine is
     * written once from the legacy HQ switch so the list shows the mode actually in use.
     */
    private void setUpVoiceEngine()
    {
        ListPreference enginePreference = findPreference(VoicePreferences.KEY_VOICE_ENGINE);
        Preference modelPreference = findPreference(KEY_SUPERTONIC_MODEL);
        if (enginePreference == null || modelPreference == null)
        {
            return;
        }
        if (enginePreference.getValue() == null)
        {
            enginePreference.setValue(VoicePreferences.engineValueFor(
                    VoicePreferences.getVoiceMode(requireContext())));
        }
        // Without the model the orchestrator silently uses Android voices — say so at pick time.
        enginePreference.setOnPreferenceChangeListener((preference, newValue) -> {
            if (VoicePreferences.ENGINE_LOCAL_NEURAL.equals(newValue))
            {
                SupertonicModelRepository.State state = settingsViewModel.getSupertonicModelState().getValue();
                boolean downloading = state != null && (state.status == SupertonicModelRepository.Status.DOWNLOADING
                        || state.status == SupertonicModelRepository.Status.INSTALLING);
                if (downloading)
                {
                    Toast.makeText(requireContext(), R.string.supertonic_toast_downloading, Toast.LENGTH_LONG).show();
                }
                else if (!settingsViewModel.isSupertonicModelInstalled())
                {
                    Toast.makeText(requireContext(), R.string.supertonic_toast_not_downloaded, Toast.LENGTH_LONG).show();
                }
            }
            if (VoicePreferences.ENGINE_KITTEN.equals(newValue))
            {
                KittenModelRepository.State kstate = settingsViewModel.getKittenModelState().getValue();
                boolean kdownloading = kstate != null && (kstate.status == KittenModelRepository.Status.DOWNLOADING
                        || kstate.status == KittenModelRepository.Status.INSTALLING);
                if (kdownloading)
                {
                    Toast.makeText(requireContext(), R.string.kitten_toast_downloading, Toast.LENGTH_LONG).show();
                }
                else if (!settingsViewModel.isKittenModelInstalled())
                {
                    Toast.makeText(requireContext(), R.string.kitten_toast_not_downloaded, Toast.LENGTH_LONG).show();
                }
            }
            return true;
        });

        settingsViewModel.getSupertonicModelState().observe(this, state -> {
            switch (state.status)
            {
                case DOWNLOADING:
                    modelPreference.setEnabled(false);
                    modelPreference.setSummary("retrying".equals(state.detail)
                            ? getString(R.string.supertonic_model_summary_retrying, state.percent)
                            : getString(R.string.supertonic_model_summary_downloading, state.percent));
                    break;
                case PAUSED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(getString(R.string.supertonic_model_summary_paused, state.percent));
                    break;
                case INSTALLING:
                    modelPreference.setEnabled(false);
                    modelPreference.setSummary(R.string.supertonic_model_summary_installing);
                    break;
                case INSTALLED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.supertonic_model_summary_installed);
                    break;
                case ERROR:
                    modelPreference.setEnabled(true);
                    String reason = state.detail != null ? state.detail : "?";
                    modelPreference.setSummary(state.percent > 0
                            ? getString(R.string.supertonic_model_summary_error_resumable, state.percent, reason)
                            : getString(R.string.supertonic_model_summary_error, reason));
                    break;
                default:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.supertonic_model_summary_missing);
                    break;
            }
        });

        modelPreference.setOnPreferenceClickListener(preference -> {
            SupertonicModelRepository.State state = settingsViewModel.getSupertonicModelState().getValue();
            boolean installed = state != null && state.status == SupertonicModelRepository.Status.INSTALLED;
            boolean resumable = !installed && state != null && state.percent > 0
                    && (state.status == SupertonicModelRepository.Status.PAUSED
                    || state.status == SupertonicModelRepository.Status.ERROR);
            String message;
            if (installed)
            {
                message = getString(R.string.supertonic_delete_message);
            }
            else if (resumable)
            {
                long leftMb = SupertonicModelRepository.DOWNLOAD_BYTES * (100 - state.percent) / 100 / (1024 * 1024);
                message = getString(R.string.supertonic_resume_message, state.percent, leftMb);
            }
            else
            {
                message = getString(R.string.supertonic_download_message);
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(installed ? R.string.supertonic_delete_title
                            : resumable ? R.string.supertonic_resume_title : R.string.supertonic_download_title)
                    .setMessage(message)
                    .setPositiveButton(installed ? R.string.supertonic_delete_confirm
                                    : resumable ? R.string.supertonic_resume_confirm : R.string.supertonic_download_confirm,
                            (dialog, which) -> {
                                if (installed)
                                {
                                    settingsViewModel.deleteSupertonicModel();
                                }
                                else
                                {
                                    settingsViewModel.downloadSupertonicModel();
                                }
                            })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });

        setUpKitten(enginePreference);
    }

    /**
     * Kitten engine entry + model row. On devices that fail the CPU/RAM gate the engine option is
     * removed and the model rows hidden (the native library is never touched), and a stored
     * Kitten choice is rewritten to Android voices below. Until this screen opens,
     * {@code VoicePreferences.getVoiceMode} still returns KITTEN; each scene job then drops to
     * ON_DEVICE in {@code SceneAudioOrchestrator.effectiveMode} (the device gate fails
     * {@code KittenTtsRepository.isReady}).
     */
    private void setUpKitten(ListPreference enginePreference)
    {
        Preference modelPreference = findPreference(KEY_KITTEN_MODEL);
        Preference licencePreference = findPreference(KEY_KITTEN_LICENCE);
        if (modelPreference == null)
        {
            return;
        }
        if (!settingsViewModel.isKittenSupported())
        {
            CharSequence[] entries = enginePreference.getEntries();
            CharSequence[] values = enginePreference.getEntryValues();
            java.util.List<CharSequence> keepEntries = new java.util.ArrayList<>();
            java.util.List<CharSequence> keepValues = new java.util.ArrayList<>();
            for (int i = 0; i < values.length; i++)
            {
                if (!VoicePreferences.ENGINE_KITTEN.contentEquals(values[i]))
                {
                    keepEntries.add(entries[i]);
                    keepValues.add(values[i]);
                }
            }
            enginePreference.setEntries(keepEntries.toArray(new CharSequence[0]));
            enginePreference.setEntryValues(keepValues.toArray(new CharSequence[0]));
            if (VoicePreferences.ENGINE_KITTEN.equals(enginePreference.getValue()))
            {
                enginePreference.setValue(VoicePreferences.ENGINE_SYSTEM);
            }
            modelPreference.setVisible(false);
            if (licencePreference != null)
            {
                licencePreference.setVisible(false);
            }
            return;
        }

        settingsViewModel.getKittenModelState().observe(this, state -> {
            switch (state.status)
            {
                case DOWNLOADING:
                    modelPreference.setEnabled(false);
                    modelPreference.setSummary("retrying".equals(state.detail)
                            ? getString(R.string.kitten_model_summary_retrying, state.percent)
                            : getString(R.string.kitten_model_summary_downloading, state.percent));
                    break;
                case PAUSED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(getString(R.string.kitten_model_summary_paused, state.percent));
                    break;
                case INSTALLING:
                    modelPreference.setEnabled(false);
                    modelPreference.setSummary(R.string.kitten_model_summary_installing);
                    break;
                case INSTALLED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.kitten_model_summary_installed);
                    break;
                case ERROR:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(getString(R.string.kitten_model_summary_error,
                            state.detail != null ? state.detail : "?"));
                    break;
                default:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.kitten_model_summary_missing);
                    break;
            }
        });

        modelPreference.setOnPreferenceClickListener(preference -> {
            KittenModelRepository.State state = settingsViewModel.getKittenModelState().getValue();
            boolean installed = state != null && state.status == KittenModelRepository.Status.INSTALLED;
            boolean resumable = !installed && state != null && state.percent > 0
                    && (state.status == KittenModelRepository.Status.PAUSED
                    || state.status == KittenModelRepository.Status.ERROR);
            String message;
            if (installed)
            {
                message = getString(R.string.kitten_delete_message);
            }
            else if (resumable)
            {
                long leftMb = 1400L * (100 - state.percent) / 100;
                message = getString(R.string.kitten_resume_message, state.percent, leftMb);
            }
            else
            {
                message = getString(R.string.kitten_download_message);
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(installed ? R.string.kitten_delete_title
                            : resumable ? R.string.kitten_resume_title : R.string.kitten_download_title)
                    .setMessage(message)
                    .setPositiveButton(installed ? R.string.kitten_delete_confirm
                                    : resumable ? R.string.kitten_resume_confirm : R.string.kitten_download_confirm,
                            (dialog, which) -> {
                                if (installed)
                                {
                                    settingsViewModel.deleteKittenModel();
                                }
                                else
                                {
                                    settingsViewModel.downloadKittenModel();
                                }
                            })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
    }
}
