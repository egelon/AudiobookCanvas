package com.nimbusbg.audiobookcanvas.views;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import androidx.lifecycle.ViewModelProvider;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.SwitchPreferenceCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.BgTtsModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.KittenModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.LocalModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SupertonicModelRepository;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.repository.OpenRouterConnect;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.Provider;
import com.nimbusbg.audiobookcanvas.util.BatteryReserve;
import com.nimbusbg.audiobookcanvas.util.CooldownPolicy;
import com.nimbusbg.audiobookcanvas.util.CpuClusters;
import com.nimbusbg.audiobookcanvas.util.LocalChip;
import com.nimbusbg.audiobookcanvas.util.LocalModelCheck;
import com.nimbusbg.audiobookcanvas.util.LocalModelFiles;
import com.nimbusbg.audiobookcanvas.util.ModelActivityText;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SecureKeyDataStore;
import com.nimbusbg.audiobookcanvas.util.SecureKeyStore;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.viewmodels.SettingsViewModel;

import java.io.File;
import java.util.Map;

public class SettingsFragment extends PreferenceFragmentCompat
{
    private static final String KEY_VALIDATE_API_KEY = "validate_openai_API_key";
    private static final String KEY_SUPERTONIC_MODEL = "supertonic_model";
    private static final String KEY_KITTEN_MODEL = "kitten_model";
    private static final String KEY_KITTEN_LICENCE = "kitten_licence";
    private static final String KEY_BG_TTS_MODEL = "bg_tts_model";
    private static final String KEY_SOUNDGEN_MODEL = "soundgen_model";
    private static final String KEY_SOUNDGEN_LICENCE = "soundgen_licence";
    private static final String SOUNDGEN_NOTICE_ASSET = "soundgen/NOTICE.txt";
    private static final String KEY_CLOUD_NOTE = "cloud_note";
    private static final String KEY_LOCAL_MODEL_ROW = "local_llm_model_row";
    private static final String KEY_OPENROUTER_CONNECT = "openrouter_connect";
    private static final String KEY_GEMINI_GET_KEY = "gemini_get_key";
    private static final String KEY_VALIDATE_CLOUD_KEY = "validate_cloud_key";
    private static final String GEMINI_KEY_PAGE = "https://aistudio.google.com/apikey";

    private SettingsViewModel settingsViewModel;

    /** The system file picker for an on-device model. Any type: no one registers one for .gguf. */
    private final ActivityResultLauncher<String[]> pickLocalModel = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), document ->
            {
                if (document != null) { settingsViewModel.addLocalModel(document); }
            });

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey)
    {
        //read the shared preferences xml file and map it to whatever keys you have in your layout of your settings screen
        //this sets the values of the Shared Preferences object
        setPreferencesFromResource(R.xml.root_preferences, rootKey);

        // An explicit factory over THIS activity's application: the default AndroidViewModelFactory keeps the
        // first application it saw in a static, which is wrong whenever a test process builds a second one.
        settingsViewModel = new ViewModelProvider(this, new ViewModelProvider.Factory()
        {
            @NonNull
            @Override
            @SuppressWarnings("unchecked")
            public <T extends androidx.lifecycle.ViewModel> T create(@NonNull Class<T> modelClass)
            {
                return (T) new SettingsViewModel(requireActivity().getApplication());
            }
        }).get(SettingsViewModel.class);
        bindKeyFieldsToVault();
        setUpAnalysis();
        setUpPremiumKeys();
        setUpVoiceEngine();
        setUpSoundSource();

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
        for (PremiumKeys.Provider p : PremiumKeys.Provider.values()) { settingsViewModel.refreshPremiumKeyState(p); }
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
            Preference threads = findPreference(LlmProviderPreferences.KEY_LOCAL_THREADS);
            if (threads != null) { threads.setVisible(p == Provider.LOCAL); }
            Preference chip = findPreference(LocalChip.KEY);
            if (chip != null) { chip.setVisible(p == Provider.LOCAL && local != null && local.hasChip()); }
            showCooldownRows(p == Provider.LOCAL, null, null);
            Preference reserve = findPreference(BatteryReserve.KEY);
            if (reserve != null) { reserve.setVisible(p == Provider.LOCAL); }
            androidx.preference.SwitchPreferenceCompat eff = findPreference(LlmProviderPreferences.KEY_LOCAL_EFFICIENCY_CORES);
            if (eff != null)
            {
                eff.setVisible(p == Provider.LOCAL);
                long cluster = CpuClusters.slowestMaskOfThisDevice();
                eff.setEnabled(cluster != 0);
                eff.setSummaryOn(cluster != 0 ? getString(R.string.local_llm_efficiency_on,
                        CpuClusters.describe(cluster), Long.bitCount(cluster)) : getString(R.string.local_llm_efficiency_none));
                eff.setSummaryOff(cluster != 0 ? getString(R.string.local_llm_efficiency_off)
                        : getString(R.string.local_llm_efficiency_none));
            }
            settingsViewModel.refreshCloudKeyState();
        };
        showRows.run();
        if (local != null) { setUpLocalModelRow(local, showRows); }
        Preference chip = findPreference(LocalChip.KEY);
        if (chip != null)
        {
            chip.setSummaryProvider(preference -> LocalChip.summary(requireContext()));
            chip.setOnPreferenceChangeListener((preference, newValue) ->
            {
                if (Boolean.TRUE.equals(newValue)) { LocalChip.forget(requireContext()); }   // try it afresh
                return true;
            });
        }

        provider.setOnPreferenceChangeListener((preference, newValue) ->
        {
            Provider p = LlmProviderPreferences.parse((String) newValue);
            if (p == Provider.LOCAL && local != null)
            {
                // Can this phone run it? Refuse (with why) or warn before switching.
                confirmLocalModel(local, () ->
                {
                    provider.setValue((String) newValue);
                    showRows.run();
                });
                return false;
            }
            if (p == Provider.OPENAI)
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

    /**
     * "On-device model file": which file the engine uses, and adding one from the phone. Shown with every
     * provider, because the on-device model can be chosen only once a file is there; hidden on a phone that
     * cannot run it. {@code onChanged} re-renders the rows that name the model.
     */
    private void setUpLocalModelRow(LocalLlm.Factory local, Runnable onChanged)
    {
        Preference row = findPreference(KEY_LOCAL_MODEL_ROW);
        if (row == null || local.check(requireContext()).verdict == LocalModelCheck.Verdict.CANNOT_RUN) { return; }
        row.setVisible(true);
        final boolean[] wasCopying = {false};
        settingsViewModel.getLocalModelState().observe(this, state ->
        {
            row.setEnabled(state.status != LocalModelRepository.Status.COPYING);
            if (state.status == LocalModelRepository.Status.COPYING)
            {
                wasCopying[0] = true;
                row.setSummary(getString(R.string.local_model_summary_copying, state.percent));
                return;
            }
            File model = LocalModelFiles.chosen(requireContext());
            Map<String, File> addOns = LocalModelFiles.addOns(requireContext(), model);
            row.setSummary(localModelSummary(model, addOns));
            if (state.status == LocalModelRepository.Status.ERROR)
            {
                row.setSummary(getString(R.string.local_model_summary_error, state.detail));
            }
            else if (state.status == LocalModelRepository.Status.ADDED && wasCopying[0])
            {
                Toast.makeText(requireContext(), getString(R.string.local_model_added, state.detail),
                        Toast.LENGTH_LONG).show();
                onChanged.run();
            }
            else if (state.status == LocalModelRepository.Status.ADD_ON_ADDED && wasCopying[0])
            {
                boolean used = addOns.values().stream().anyMatch(f -> f.getName().equals(state.detail));
                Toast.makeText(requireContext(), getString(used ? R.string.local_model_add_on_added
                        : R.string.local_model_add_on_unused, state.detail), Toast.LENGTH_LONG).show();
            }
            wasCopying[0] = false;
        });
        row.setOnPreferenceClickListener(preference ->
        {
            java.util.List<File> files = LocalModelFiles.list(LocalModelFiles.dir(requireContext()));
            if (files.isEmpty())
            {
                pickLocalModel.launch(new String[]{"*/*"});
                return true;
            }
            CharSequence[] items = new CharSequence[files.size()];
            for (int i = 0; i < items.length; i++)
            {
                items[i] = getString(R.string.local_model_item, files.get(i).getName(),
                        LocalModelCheck.gb(files.get(i).length()));
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.local_model_title)
                    .setSingleChoiceItems(items, files.indexOf(LocalModelFiles.chosen(requireContext())), (dialog, which) ->
                    {
                        settingsViewModel.chooseLocalModel(files.get(which).getName());   // the observer updates the row
                        onChanged.run();
                        dialog.dismiss();
                    })
                    .setPositiveButton(R.string.local_model_add, (dialog, which) ->
                            pickLocalModel.launch(new String[]{"*/*"}))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
    }

    /** The file in use, its size, and what its add-ons are for. */
    private String localModelSummary(@Nullable File model, Map<String, File> addOns)
    {
        if (model == null) { return getString(R.string.local_model_summary_none); }
        String size = LocalModelCheck.gb(model.length());
        if (addOns.isEmpty()) { return getString(R.string.local_model_summary, model.getName(), size); }
        StringBuilder steps = new StringBuilder();
        for (String pass : addOns.keySet())
        {
            if (steps.length() > 0) { steps.append("; "); }
            steps.append(ModelActivityText.step(requireContext(), pass));
        }
        return getString(R.string.local_model_summary_add_ons, model.getName(), size, steps);
    }

    /**
     * The phone-capability popup for the on-device model: CANNOT_RUN / MISSING_MODEL explain why and keep the
     * current choice (MISSING_MODEL offers to add the file); STRUGGLES warns and offers "Use anyway"; OK switches
     * without a popup.
     */
    private void confirmLocalModel(LocalLlm.Factory local, Runnable onConfirmed)
    {
        LocalModelCheck.Result r = local.check(requireContext());
        if (r.verdict == LocalModelCheck.Verdict.OK)
        {
            onConfirmed.run();
            return;
        }
        StringBuilder why = new StringBuilder();
        for (LocalModelCheck.Reason reason : r.reasons)
        {
            if (why.length() > 0) { why.append("\n\n"); }
            why.append(reasonText(reason, r.totalRamBytes));
        }
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(requireContext());
        switch (r.verdict)
        {
            case STRUGGLES:
                dialog.setTitle(R.string.local_check_struggles_title)
                        .setMessage(getString(R.string.local_check_struggles_message, why))
                        .setPositiveButton(R.string.local_check_use_anyway, (d, w) -> onConfirmed.run())
                        .setNegativeButton(android.R.string.cancel, null);
                break;
            case MISSING_MODEL:
                dialog.setTitle(R.string.local_check_missing_title)
                        .setMessage(why)
                        .setPositiveButton(R.string.local_model_add, (d, w) ->
                                pickLocalModel.launch(new String[]{"*/*"}))
                        .setNegativeButton(android.R.string.cancel, null);
                break;
            default:
                dialog.setTitle(R.string.local_check_cannot_title)
                        .setMessage(getString(R.string.local_check_cannot_message, why))
                        .setPositiveButton(android.R.string.ok, null);
                break;
        }
        dialog.show();
    }

    private String reasonText(LocalModelCheck.Reason reason, long ram)
    {
        switch (reason)
        {
            case NOT_ARM64: return getString(R.string.local_check_reason_arm64);
            case CPU_FEATURES: return getString(R.string.local_check_reason_cpu);
            case RAM_TOO_LOW: return getString(R.string.local_check_reason_ram_low, LocalModelCheck.gb(ram));
            case RAM_TIGHT: return getString(R.string.local_check_reason_ram_tight, LocalModelCheck.gb(ram));
            default: return getString(R.string.local_check_reason_model_missing);
        }
    }

    /**
     * Cool-down rows: the switch shows with the on-device model; the way-to-wait list when the switch is on;
     * the pause length only for a fixed pause; the two temperatures only for the battery mode. The
     * overrides carry a value that is being changed right now (its change listener runs before it is saved).
     */
    private void showCooldownRows(boolean local, Boolean enabledOverride, String modeOverride)
    {
        androidx.preference.SwitchPreferenceCompat sw = findPreference(CooldownPolicy.KEY_ENABLED);
        ListPreference mode = findPreference(CooldownPolicy.KEY_MODE);
        Preference seconds = findPreference(CooldownPolicy.KEY_SECONDS);
        Preference maxTemp = findPreference(CooldownPolicy.KEY_MAX_TEMP);
        Preference drop = findPreference(CooldownPolicy.KEY_DROP);
        if (sw == null || mode == null || seconds == null || maxTemp == null || drop == null) { return; }
        CooldownPolicy.Settings s = CooldownPolicy.read(requireContext());
        if (mode.getValue() == null || !java.util.Arrays.asList(mode.getEntryValues()).contains(mode.getValue()))
        {
            // migrated from the old single list: show the mode the engine actually uses
            mode.setValue(s.mode == CooldownPolicy.Mode.FIXED ? CooldownPolicy.MODE_FIXED
                    : s.mode == CooldownPolicy.Mode.TEMPERATURE ? CooldownPolicy.MODE_TEMPERATURE : CooldownPolicy.MODE_WARM);
        }
        // No XML defaults (they would be saved before the migration runs): set what the engine uses.
        if (!androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
                .contains(CooldownPolicy.KEY_ENABLED)) { sw.setChecked(s.enabled); }
        ListPreference secondsList = (ListPreference) seconds;
        if (secondsList.getValue() == null || !java.util.Arrays.asList(secondsList.getEntryValues())
                .contains(secondsList.getValue())) { secondsList.setValue(String.valueOf(nearestSeconds(s.seconds))); }
        boolean on = enabledOverride != null ? enabledOverride : sw.isChecked();
        String m = modeOverride != null ? modeOverride : mode.getValue();
        sw.setVisible(local);
        mode.setVisible(local && on);
        seconds.setVisible(local && on && CooldownPolicy.MODE_FIXED.equals(m));
        maxTemp.setVisible(local && on && CooldownPolicy.MODE_TEMPERATURE.equals(m));
        drop.setVisible(local && on && CooldownPolicy.MODE_TEMPERATURE.equals(m));
        sw.setOnPreferenceChangeListener((pref, v) -> { showCooldownRows(true, (Boolean) v, null); return true; });
        mode.setOnPreferenceChangeListener((pref, v) -> { showCooldownRows(true, null, (String) v); return true; });
    }

    /** The pause-length list has 15 / 30 / 60 / 120 s: an old value snaps to the nearest. */
    private static int nearestSeconds(int s)
    {
        int best = 15;
        for (int v : new int[]{15, 30, 60, 120}) { if (Math.abs(v - s) < Math.abs(best - s)) { best = v; } }
        return best;
    }

    /**
     * Every API-key field reads and writes the vault ({@link SecureKeyStore}), never the default preferences.
     * Inflating the XML already took each field's initial value from the (now empty) default preferences, so
     * the stored key is loaded into it explicitly: without that the field would show empty and pressing OK
     * would wipe the stored key.
     */
    private void bindKeyFieldsToVault()
    {
        SecureKeyStore vault = SecureKeyStore.get(requireContext());
        for (String name : new String[]{ApiKeyPreferences.KEY_OPENAI_API_KEY, LlmProviderPreferences.KEY_OPENROUTER_KEY,
                LlmProviderPreferences.KEY_GEMINI_KEY, PremiumKeys.keyName(PremiumKeys.Provider.SONIOX),
                PremiumKeys.keyName(PremiumKeys.Provider.ELEVENLABS)})
        {
            EditTextPreference field = findPreference(name);
            if (field != null)
            {
                field.setPreferenceDataStore(new SecureKeyDataStore(requireContext()));
                field.setText(vault.read(name));
            }
        }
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
     * The Soniox and ElevenLabs rows: the key field (its value lives in the vault, see
     * {@link #bindKeyFieldsToVault}) and a validate row each. An edit ends the old key's validation and
     * pause at once ({@code onPremiumKeyEdited}), so the engine list refuses the provider until the new
     * key is validated.
     */
    private void setUpPremiumKeys()
    {
        for (PremiumKeys.Provider p : PremiumKeys.Provider.values())
        {
            EditTextPreference field = findPreference(PremiumKeys.keyName(p));
            Preference validate = findPreference(p == PremiumKeys.Provider.SONIOX
                    ? "validate_soniox_key" : "validate_elevenlabs_key");
            if (field == null || validate == null)
            {
                continue;
            }
            validate.setTitle(getString(R.string.premium_validate_title, PremiumKeys.displayName(requireContext(), p)));
            field.setOnPreferenceChangeListener((preference, newValue) ->
            {
                settingsViewModel.onPremiumKeyEdited(p, (String) newValue);
                return true;
            });
            validate.setOnPreferenceClickListener(preference ->
            {
                settingsViewModel.validatePremiumKey(p);
                return true;
            });
            settingsViewModel.getPremiumKeyState(p).observe(this, state ->
            {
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
                        validate.setSummary(state.detail != null
                                ? getString(R.string.premium_key_summary_valid_detail, state.detail)
                                : getString(R.string.premium_key_summary_valid));
                        break;
                    case INVALID:
                        validate.setEnabled(true);
                        validate.setSummary(R.string.validate_cloud_key_summary_invalid);
                        break;
                    case UNVERIFIED:
                        validate.setEnabled(true);
                        validate.setSummary(getString(R.string.validate_cloud_key_summary_unverified,
                                state.detail != null ? state.detail : getString(R.string.premium_key_unverified_no_answer)));
                        break;
                    default:
                        validate.setEnabled(true);
                        validate.setSummary(R.string.validate_cloud_key_summary_unvalidated);
                        break;
                }
            });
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
            // A premium engine is paid and sends the book's lines off the phone: only on a validated key.
            PremiumKeys.Provider premium = VoicePreferences.ENGINE_SONIOX.equals(newValue) ? PremiumKeys.Provider.SONIOX
                    : VoicePreferences.ENGINE_ELEVENLABS.equals(newValue) ? PremiumKeys.Provider.ELEVENLABS : null;
            if (premium != null)
            {
                if (!PremiumKeys.isReady(requireContext(), premium))
                {
                    Toast.makeText(requireContext(), getString(R.string.premium_needs_validated_key,
                            PremiumKeys.displayName(requireContext(), premium)), Toast.LENGTH_LONG).show();
                    return false;
                }
                Toast.makeText(requireContext(), R.string.premium_engine_switch_note, Toast.LENGTH_LONG).show();
            }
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
            updateBgTtsRows((String) newValue, null);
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
        setUpBgTts();
    }

    /**
     * The switch "Use a dedicated Bulgarian voice model" and the Bulgarian model row (download / resume /
     * remove). Not an engine choice of its own: with an on-device model engine chosen and the switch on,
     * a Bulgarian book is read by it once installed ({@code VoicePreferences.prefersBulgarianModel} +
     * {@code forSpeech}). The switch shows only for the on-device model engines, the row only while the
     * switch is on; both are hidden on a device whose ABI cannot run it (the stored switch then does
     * nothing: the engine reports not ready). Turning the switch on without the model toasts where to get it.
     */
    private void setUpBgTts()
    {
        Preference modelPreference = findPreference(KEY_BG_TTS_MODEL);
        SwitchPreferenceCompat bgSwitch = findPreference(VoicePreferences.KEY_BG_DEDICATED_MODEL);
        if (modelPreference == null || bgSwitch == null)
        {
            return;
        }
        if (!settingsViewModel.isBgTtsSupported())
        {
            bgSwitch.setVisible(false);
            modelPreference.setVisible(false);
            return;
        }
        bgSwitch.setOnPreferenceChangeListener((preference, newValue) -> {
            boolean on = Boolean.TRUE.equals(newValue);
            if (on && !settingsViewModel.isBgTtsModelInstalled())
            {
                Toast.makeText(requireContext(), R.string.bg_tts_toast_not_downloaded, Toast.LENGTH_LONG).show();
            }
            updateBgTtsRows(null, on);
            return true;
        });
        updateBgTtsRows(null, null);
        settingsViewModel.getBgTtsModelState().observe(this, state -> {
            switch (state.status)
            {
                case DOWNLOADING:
                    modelPreference.setEnabled(false);
                    modelPreference.setSummary("retrying".equals(state.detail)
                            ? getString(R.string.bg_tts_model_summary_retrying, state.percent)
                            : getString(R.string.bg_tts_model_summary_downloading, state.percent));
                    break;
                case PAUSED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(getString(R.string.bg_tts_model_summary_paused, state.percent));
                    break;
                case INSTALLED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.bg_tts_model_summary_installed);
                    break;
                case ERROR:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(getString(R.string.bg_tts_model_summary_error,
                            state.detail != null ? state.detail : "?"));
                    break;
                default:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.bg_tts_model_summary_missing);
                    break;
            }
        });
        modelPreference.setOnPreferenceClickListener(preference -> {
            BgTtsModelRepository.State state = settingsViewModel.getBgTtsModelState().getValue();
            boolean installed = state != null && state.status == BgTtsModelRepository.Status.INSTALLED;
            boolean resumable = !installed && state != null && state.percent > 0
                    && (state.status == BgTtsModelRepository.Status.PAUSED
                    || state.status == BgTtsModelRepository.Status.ERROR);
            String message;
            if (installed)
            {
                message = getString(R.string.bg_tts_delete_message);
            }
            else if (resumable)
            {
                long leftMb = BgTtsModelRepository.DOWNLOAD_BYTES / (1024 * 1024) * (100 - state.percent) / 100;
                message = getString(R.string.bg_tts_resume_message, state.percent, leftMb);
            }
            else
            {
                message = getString(R.string.bg_tts_download_message);
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(installed ? R.string.bg_tts_delete_title
                            : resumable ? R.string.kitten_resume_title : R.string.bg_tts_download_title)
                    .setMessage(message)
                    .setPositiveButton(installed ? R.string.kitten_delete_confirm
                                    : resumable ? R.string.kitten_resume_confirm : R.string.kitten_download_confirm,
                            (dialog, which) -> {
                                if (installed)
                                {
                                    settingsViewModel.deleteBgTtsModel();
                                }
                                else
                                {
                                    settingsViewModel.downloadBgTtsModel();
                                }
                            })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
    }

    /**
     * Shows the Bulgarian switch only for an on-device MODEL engine (on-device neural or Kitten) and its
     * model row only while the switch is also on. A null argument means "as stored now" (a change
     * listener passes the value it is about to store). Does nothing on a device that cannot run it.
     */
    private void updateBgTtsRows(@Nullable String engineValue, @Nullable Boolean switchOn)
    {
        Preference modelPreference = findPreference(KEY_BG_TTS_MODEL);
        SwitchPreferenceCompat bgSwitch = findPreference(VoicePreferences.KEY_BG_DEDICATED_MODEL);
        ListPreference enginePreference = findPreference(VoicePreferences.KEY_VOICE_ENGINE);
        if (modelPreference == null || bgSwitch == null || enginePreference == null
                || !settingsViewModel.isBgTtsSupported())
        {
            return;
        }
        String engine = engineValue != null ? engineValue : enginePreference.getValue();
        boolean onDeviceModel = VoicePreferences.ENGINE_LOCAL_NEURAL.equals(engine)
                || VoicePreferences.ENGINE_KITTEN.equals(engine);
        boolean on = switchOn != null ? switchOn : bgSwitch.isChecked();
        bgSwitch.setVisible(onDeviceModel);
        modelPreference.setVisible(onDeviceModel && on);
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
            removeEntry(enginePreference, VoicePreferences.ENGINE_KITTEN);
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

    /** Takes one choice (by its stored value) out of a list preference. */
    private static void removeEntry(ListPreference list, String value)
    {
        CharSequence[] entries = list.getEntries();
        CharSequence[] values = list.getEntryValues();
        java.util.List<CharSequence> keepEntries = new java.util.ArrayList<>();
        java.util.List<CharSequence> keepValues = new java.util.ArrayList<>();
        for (int i = 0; i < values.length; i++)
        {
            if (!value.contentEquals(values[i]))
            {
                keepEntries.add(entries[i]);
                keepValues.add(values[i]);
            }
        }
        list.setEntries(keepEntries.toArray(new CharSequence[0]));
        list.setEntryValues(keepValues.toArray(new CharSequence[0]));
    }

    /**
     * Sound source list + the sound model's download/remove row and its licence row. On devices
     * that fail the CPU/RAM gate the "generate" choice is removed, the two model rows are hidden
     * and a stored "generate" is rewritten to packs; the ElevenLabs choice stays (it runs on any
     * phone). Until this screen opens, {@code SoundscapePreferences.prefersGeneration} still returns
     * true there, so whoever starts generation must check {@code SoundGenSupport.isDeviceSupported}
     * itself. ElevenLabs sounds are paid: like a premium voice engine, they are chosen only on a
     * validated ElevenLabs key.
     */
    private void setUpSoundSource()
    {
        ListPreference sourcePreference = findPreference(SoundscapePreferences.KEY_SOUND_SOURCE);
        Preference modelPreference = findPreference(KEY_SOUNDGEN_MODEL);
        Preference licencePreference = findPreference(KEY_SOUNDGEN_LICENCE);
        if (sourcePreference == null || modelPreference == null || licencePreference == null)
        {
            return;
        }
        sourcePreference.setOnPreferenceChangeListener((preference, newValue) -> {
            if (SoundscapePreferences.SOURCE_ELEVENLABS.equals(newValue)
                    && !PremiumKeys.isReady(requireContext(), PremiumKeys.Provider.ELEVENLABS))
            {
                Toast.makeText(requireContext(), getString(R.string.premium_needs_validated_key,
                        PremiumKeys.displayName(requireContext(), PremiumKeys.Provider.ELEVENLABS)),
                        Toast.LENGTH_LONG).show();
                return false;
            }
            // Without the model the scene job silently uses packs: say so at pick time.
            SoundGenModelRepository.State state = settingsViewModel.getSoundGenModelState().getValue();
            if (SoundscapePreferences.SOURCE_GENERATE.equals(newValue)
                    && (state == null || state.status != SoundGenModelRepository.Status.INSTALLED))
            {
                Toast.makeText(requireContext(), R.string.soundgen_toast_not_downloaded, Toast.LENGTH_LONG).show();
            }
            return true;
        });
        if (!settingsViewModel.isSoundGenSupported())
        {
            removeEntry(sourcePreference, SoundscapePreferences.SOURCE_GENERATE);
            if (SoundscapePreferences.SOURCE_GENERATE.equals(sourcePreference.getValue()))
            {
                sourcePreference.setValue(SoundscapePreferences.SOURCE_PACKS);
            }
            modelPreference.setVisible(false);
            licencePreference.setVisible(false);
            return;
        }

        settingsViewModel.getSoundGenModelState().observe(this, state -> {
            switch (state.status)
            {
                case DOWNLOADING:
                    // Disabled, so no dialog: the repository refuses a delete while it downloads.
                    modelPreference.setEnabled(false);
                    modelPreference.setSummary("retrying".equals(state.detail)
                            ? getString(R.string.soundgen_model_summary_retrying, state.percent)
                            : getString(R.string.soundgen_model_summary_downloading, state.percent));
                    break;
                case PAUSED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(getString(R.string.soundgen_model_summary_paused, state.percent));
                    break;
                case INSTALLING:
                    modelPreference.setEnabled(false);
                    modelPreference.setSummary(R.string.soundgen_model_summary_installing);
                    break;
                case INSTALLED:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.soundgen_model_summary_installed);
                    break;
                case ERROR:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(getString(R.string.soundgen_model_summary_error,
                            state.detail != null ? state.detail : "?"));
                    break;
                default:
                    modelPreference.setEnabled(true);
                    modelPreference.setSummary(R.string.soundgen_model_summary_missing);
                    break;
            }
        });

        modelPreference.setOnPreferenceClickListener(preference -> {
            SoundGenModelRepository.State state = settingsViewModel.getSoundGenModelState().getValue();
            boolean installed = state != null && state.status == SoundGenModelRepository.Status.INSTALLED;
            boolean resumable = !installed && state != null && state.percent > 0
                    && (state.status == SoundGenModelRepository.Status.PAUSED
                    || state.status == SoundGenModelRepository.Status.ERROR);
            String message;
            if (installed)
            {
                message = getString(R.string.soundgen_delete_message);
            }
            else if (resumable)
            {
                long leftMb = SoundGenModelRepository.TOTAL_BYTES * (100 - state.percent) / 100 / (1024 * 1024);
                message = getString(R.string.soundgen_resume_message, state.percent, leftMb);
            }
            else
            {
                message = getString(R.string.soundgen_download_message);
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(installed ? R.string.soundgen_delete_title
                            : resumable ? R.string.soundgen_resume_title : R.string.soundgen_download_title)
                    .setMessage(message)
                    .setPositiveButton(installed ? R.string.soundgen_delete_confirm
                                    : resumable ? R.string.soundgen_resume_confirm : R.string.soundgen_download_confirm,
                            (dialog, which) -> {
                                if (installed)
                                {
                                    settingsViewModel.deleteSoundGenModel();
                                }
                                else
                                {
                                    settingsViewModel.downloadSoundGenModel();
                                }
                            })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });

        licencePreference.setOnPreferenceClickListener(preference -> {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.soundgen_licence_title)
                    .setMessage(readSoundGenNotice())
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return true;
        });
    }

    /** The licence notice shipped in the APK; the row's one-line summary if it cannot be read. */
    private String readSoundGenNotice()
    {
        try (java.io.InputStream in = requireContext().getAssets().open(SOUNDGEN_NOTICE_ASSET))
        {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4 * 1024];
            int n;
            while ((n = in.read(buf)) > 0)
            {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
        catch (java.io.IOException e)
        {
            return getString(R.string.soundgen_model_licence);
        }
    }
}
