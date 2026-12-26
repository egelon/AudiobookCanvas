package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BgTtsModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.KittenModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.LocalModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.SupertonicModelRepository;
import com.nimbusbg.audiobookcanvas.data.repository.CloudLlmRepository;
import com.nimbusbg.audiobookcanvas.data.repository.OpenRouterConnect;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator;
import com.nimbusbg.audiobookcanvas.data.repository.SonioxTtsRepository;
import com.nimbusbg.audiobookcanvas.data.repository.ElevenLabsTtsRepository;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.Provider;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SoundGenSupport;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.Response;

/**
 * Backs the Settings screen's "Validate API key" action. The check runs on OkHttp's
 * dispatcher and lands here via {@link ApiResponseListener}; the outcome is persisted through
 * {@link ApiKeyPreferences} (which is what unlocks project creation) and surfaced as LiveData,
 * so an in-flight check survives rotation.
 */
public class SettingsViewModel extends AndroidViewModel
{
    public enum KeyStatus { MISSING, UNVALIDATED, CHECKING, VALID, INVALID, UNVERIFIED }

    /** Current key status + a short reason for UNVERIFIED (HTTP code or network error). */
    public static final class KeyState
    {
        public final KeyStatus status;
        public final String detail;

        KeyState(KeyStatus status, String detail)
        {
            this.status = status;
            this.detail = detail;
        }
    }

    private final GptApiRepository gptApiRepository;
    private final SupertonicModelRepository supertonicModelRepository;
    private final KittenModelRepository kittenModelRepository;
    private final BgTtsModelRepository bgTtsModelRepository;
    private final SoundGenModelRepository soundGenModelRepository;
    private final LocalModelRepository localModelRepository;
    private final MutableLiveData<KeyState> keyState = new MutableLiveData<>();

    public SettingsViewModel(@NonNull Application application)
    {
        super(application);
        gptApiRepository = new GptApiRepository(application);
        supertonicModelRepository = new SupertonicModelRepository(application);
        kittenModelRepository = new KittenModelRepository(application);
        bgTtsModelRepository = new BgTtsModelRepository(application);
        soundGenModelRepository = new SoundGenModelRepository(application);
        localModelRepository = new LocalModelRepository(application);
        refreshKeyState();
        refreshCloudKeyState();
    }

    /** Process-wide install state of the on-device Supertonic model (survives this screen). */
    public LiveData<SupertonicModelRepository.State> getSupertonicModelState()
    {
        return supertonicModelRepository.getState();
    }

    public boolean isSupertonicModelInstalled()
    {
        return supertonicModelRepository.isInstalled();
    }

    /** Starts the download, or resumes a partial one. */
    public void downloadSupertonicModel()
    {
        supertonicModelRepository.download();
    }

    public void deleteSupertonicModel()
    {
        supertonicModelRepository.delete();
    }

    /** Process-wide install state of the Bulgarian voice model (survives this screen). */
    public LiveData<BgTtsModelRepository.State> getBgTtsModelState()
    {
        return bgTtsModelRepository.getState();
    }

    public void downloadBgTtsModel()
    {
        bgTtsModelRepository.download();
    }

    public void deleteBgTtsModel()
    {
        bgTtsModelRepository.delete();
    }

    /** All three Bulgarian graphs are on disk at their pinned sizes (reads a few file sizes). */
    public boolean isBgTtsModelInstalled()
    {
        return bgTtsModelRepository.isInstalled();
    }

    /** Device can run the Bulgarian model (an arm64-v8a or x86_64 ABI; no CPU gate). */
    public boolean isBgTtsSupported()
    {
        return com.nimbusbg.bgtts.BgTtsSupport.isDeviceSupported();
    }

    /** Process-wide install state of the Kitten model (survives this screen). */
    public LiveData<KittenModelRepository.State> getKittenModelState()
    {
        return kittenModelRepository.getState();
    }

    public boolean isKittenModelInstalled()
    {
        return kittenModelRepository.isInstalled();
    }

    public void downloadKittenModel()
    {
        kittenModelRepository.download();
    }

    public void deleteKittenModel()
    {
        kittenModelRepository.delete();
    }

    /** Device passes the CPU/RAM gate; the native library is not loaded by this check. */
    public boolean isKittenSupported()
    {
        return com.nimbusbg.kittentts.KittenSupport.isDeviceSupported(getApplication());
    }

    /** Process-wide state of adding an on-device analysis model from a file (survives this screen). */
    public LiveData<LocalModelRepository.State> getLocalModelState()
    {
        return localModelRepository.getState();
    }

    /** Uses another of the model files that are already on the phone. */
    public void chooseLocalModel(String fileName)
    {
        localModelRepository.choose(fileName);
    }

    /** Copies the picked document into the app and uses it as the on-device analysis model. */
    public void addLocalModel(android.net.Uri document)
    {
        localModelRepository.add(document);
    }

    /** Process-wide install state of the sound-generation model (survives this screen). */
    public LiveData<SoundGenModelRepository.State> getSoundGenModelState()
    {
        return soundGenModelRepository.getState();
    }

    /** Starts the download, or resumes a partial one. */
    public void downloadSoundGenModel()
    {
        soundGenModelRepository.download();
    }

    /** Ignored by the repository while a download is running. */
    public void deleteSoundGenModel()
    {
        soundGenModelRepository.delete();
    }

    /** Device passes the sound-generation gate (Kitten's CPU/RAM criteria). */
    public boolean isSoundGenSupported()
    {
        return SoundGenSupport.isDeviceSupported(getApplication());
    }

    public LiveData<KeyState> getKeyState()
    {
        return keyState;
    }

    /** Re-derives the status from the stored key (e.g. after the user edited it). */
    public void refreshKeyState()
    {
        KeyState current = keyState.getValue();
        if (current != null && current.status == KeyStatus.CHECKING)
        {
            return;
        }
        keyState.setValue(deriveStoredState(ApiKeyPreferences.getApiKey(getApplication())));
    }

    /** Same as {@link #refreshKeyState()}, but for a key value that is about to be saved. */
    public void onKeyEdited(String newKey)
    {
        keyState.setValue(deriveStoredState(newKey == null ? "" : newKey.trim()));
    }

    /** Checks the stored key against OpenAI; no-op when empty or a check is already running. */
    public void validateKey()
    {
        final String key = ApiKeyPreferences.getApiKey(getApplication());
        KeyState current = keyState.getValue();
        if (key.isEmpty() || (current != null && current.status == KeyStatus.CHECKING))
        {
            return;
        }
        keyState.setValue(new KeyState(KeyStatus.CHECKING, null));
        gptApiRepository.validateApiKey(key, new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response)
            {
                int code = response.code();
                response.close();
                onVerdict(key, ApiKeyPreferences.classifyStatus(code), "HTTP " + code);
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                onVerdict(key, ApiKeyPreferences.Verdict.UNVERIFIED, e.getClass().getSimpleName());
            }
        });
    }

    private void onVerdict(String checkedKey, ApiKeyPreferences.Verdict verdict, String detail)
    {
        // The user may have edited the key while the check was in flight — only persist a
        // verdict about the key that is still configured.
        boolean stillCurrent = checkedKey.equals(ApiKeyPreferences.getApiKey(getApplication()));
        switch (verdict)
        {
            case VALID:
                if (stillCurrent)
                {
                    ApiKeyPreferences.markValidated(getApplication(), checkedKey);
                }
                keyState.postValue(stillCurrent
                        ? new KeyState(KeyStatus.VALID, null)
                        : deriveStoredState(ApiKeyPreferences.getApiKey(getApplication())));
                break;
            case INVALID:
                if (stillCurrent)
                {
                    ApiKeyPreferences.clearValidation(getApplication());
                }
                keyState.postValue(stillCurrent
                        ? new KeyState(KeyStatus.INVALID, null)
                        : deriveStoredState(ApiKeyPreferences.getApiKey(getApplication())));
                break;
            default:
                // Never unlocks, never revokes — a transient failure says nothing about the key.
                keyState.postValue(new KeyState(KeyStatus.UNVERIFIED, detail));
                break;
        }
    }

    private KeyState deriveStoredState(String key)
    {
        if (key.isEmpty())
        {
            return new KeyState(KeyStatus.MISSING, null);
        }
        return new KeyState(ApiKeyPreferences.isKeyValidated(getApplication(), key)
                ? KeyStatus.VALID : KeyStatus.UNVALIDATED, null);
    }

    // ---------------------------------------------------------------- cloud analysis model key

    private final MutableLiveData<KeyState> cloudKeyState = new MutableLiveData<>();

    /** Status of the SELECTED cloud provider's key (OpenRouter / Gemini); same states as the OpenAI key. */
    public LiveData<KeyState> getCloudKeyState()
    {
        return cloudKeyState;
    }

    /** Process-wide state of the "Connect OpenRouter" sign-in (it outlives this screen). */
    public LiveData<OpenRouterConnect.State> getOpenRouterConnectState()
    {
        return OpenRouterConnect.getState();
    }

    public void refreshCloudKeyState()
    {
        KeyState current = cloudKeyState.getValue();
        if (current != null && current.status == KeyStatus.CHECKING)
        {
            return;
        }
        Provider p = LlmProviderPreferences.getProvider(getApplication());
        cloudKeyState.setValue(deriveCloudState(p, LlmProviderPreferences.getKey(getApplication(), p)));
    }

    /** For a key value that is about to be saved. */
    public void onCloudKeyEdited(Provider p, String newKey)
    {
        cloudKeyState.setValue(deriveCloudState(p, newKey == null ? "" : newKey.trim()));
    }

    /** Checks the selected cloud provider's stored key; no-op when empty or a check is running. */
    public void validateCloudKey()
    {
        final Provider p = LlmProviderPreferences.getProvider(getApplication());
        final String key = LlmProviderPreferences.getKey(getApplication(), p);
        KeyState current = cloudKeyState.getValue();
        if (p == Provider.OPENAI || key.isEmpty() || (current != null && current.status == KeyStatus.CHECKING))
        {
            return;
        }
        cloudKeyState.setValue(new KeyState(KeyStatus.CHECKING, null));
        CloudLlmRepository.validateKey(p, key, (verdict, detail) ->
        {
            boolean stillCurrent = p == LlmProviderPreferences.getProvider(getApplication())
                    && key.equals(LlmProviderPreferences.getKey(getApplication(), p));
            if (stillCurrent && verdict == ApiKeyPreferences.Verdict.VALID)
            {
                LlmProviderPreferences.markValidated(getApplication(), p, key);
            }
            else if (stillCurrent && verdict == ApiKeyPreferences.Verdict.INVALID)
            {
                LlmProviderPreferences.clearValidation(getApplication(), p);
            }
            if (verdict == ApiKeyPreferences.Verdict.UNVERIFIED)
            {
                cloudKeyState.postValue(new KeyState(KeyStatus.UNVERIFIED, detail));
            }
            else if (stillCurrent)
            {
                cloudKeyState.postValue(new KeyState(verdict == ApiKeyPreferences.Verdict.VALID
                        ? KeyStatus.VALID : KeyStatus.INVALID, null));
            }
            else
            {
                Provider now = LlmProviderPreferences.getProvider(getApplication());
                cloudKeyState.postValue(deriveCloudState(now, LlmProviderPreferences.getKey(getApplication(), now)));
            }
        });
    }

    private KeyState deriveCloudState(Provider p, String key)
    {
        if (p == Provider.OPENAI || key.isEmpty())
        {
            return new KeyState(KeyStatus.MISSING, null);
        }
        return new KeyState(LlmProviderPreferences.isKeyValidated(getApplication(), p, key)
                ? KeyStatus.VALID : KeyStatus.UNVALIDATED, null);
    }

    // ---------------------------------------------------------------- premium voice / sound keys

    private final java.util.Map<PremiumKeys.Provider, MutableLiveData<KeyState>> premiumKeyState =
            new java.util.EnumMap<>(PremiumKeys.Provider.class);

    /**
     * A VALID verdict for a provider's stored key: the automatic scene audio it held back (paused, or
     * no validated key) may go on. {@code PremiumKeys} (util) cannot reach the scene jobs, so this is
     * where the automatic path is resumed ({@link SceneAudioOrchestrator#resumeAfterPauseCleared}).
     */
    private volatile java.util.function.Consumer<PremiumKeys.Provider> resumeAutomaticAudio =
            p -> SceneAudioOrchestrator.getInstance(getApplication()).resumeAfterPauseCleared(p);

    /** Test seam: what a VALID verdict resumes (production: the scene-job queue's singleton). */
    @androidx.annotation.VisibleForTesting
    public void setAutomaticAudioResumeForTest(java.util.function.Consumer<PremiumKeys.Provider> resume)
    {
        resumeAutomaticAudio = resume;
    }

    /** Status of a premium provider's key (Soniox / ElevenLabs); same states as the OpenAI key. */
    public LiveData<KeyState> getPremiumKeyState(PremiumKeys.Provider p)
    {
        return premiumState(p);
    }

    private MutableLiveData<KeyState> premiumState(PremiumKeys.Provider p)
    {
        MutableLiveData<KeyState> state = premiumKeyState.get(p);
        if (state == null)
        {
            state = new MutableLiveData<>();
            premiumKeyState.put(p, state);
            state.setValue(derivePremiumState(p, PremiumKeys.getKey(getApplication(), p)));
        }
        return state;
    }

    /** Re-derives the status from the stored key (after the screen came back, or a key changed). */
    public void refreshPremiumKeyState(PremiumKeys.Provider p)
    {
        MutableLiveData<KeyState> state = premiumState(p);
        KeyState current = state.getValue();
        if (current != null && current.status == KeyStatus.CHECKING)
        {
            return;
        }
        state.setValue(derivePremiumState(p, PremiumKeys.getKey(getApplication(), p)));
    }

    /**
     * For a key value that is about to be saved (the field's change listener runs before the value is
     * stored). A key that differs from the stored one ends the old key's validation and the provider's
     * pause: both belonged to the old key. The key itself is stored by the field's data store. It
     * resumes NOTHING: the new key is not validated, so the automatic path stays held back for the
     * provider (no validated key) until a VALID verdict ({@link #onPremiumKeyVerdict}); resuming here
     * ran jobs that could spend on translation and sounds before failing on the key.
     */
    public void onPremiumKeyEdited(PremiumKeys.Provider p, String newValue)
    {
        String trimmed = newValue == null ? "" : newValue.trim();
        if (!trimmed.equals(PremiumKeys.getKey(getApplication(), p)))
        {
            PremiumKeys.clearValidation(getApplication(), p);
            PremiumKeys.clearPause(getApplication(), p);
        }
        // The stored key is still the old one here, so the state is derived from the new value:
        // a new key is never validated (its hash is not the stored one) unless it is the validated key.
        premiumState(p).setValue(derivePremiumState(p, trimmed));
    }

    /** Checks the stored key with its provider; no-op when empty or a check is already running. */
    public void validatePremiumKey(PremiumKeys.Provider p)
    {
        final String key = PremiumKeys.getKey(getApplication(), p);
        final MutableLiveData<KeyState> state = premiumState(p);
        KeyState current = state.getValue();
        if (key.isEmpty() || (current != null && current.status == KeyStatus.CHECKING))
        {
            return;
        }
        state.setValue(new KeyState(KeyStatus.CHECKING, null));
        com.nimbusbg.audiobookcanvas.data.listeners.KeyVerdictListener listener =
                (verdict, detail) -> applyPremiumVerdict(p, key, state, verdict, detail);
        if (p == PremiumKeys.Provider.SONIOX)
        {
            new SonioxTtsRepository(getApplication()).validateKey(key, listener);
        }
        else
        {
            new ElevenLabsTtsRepository(getApplication()).validateKey(key, listener);
        }
    }

    /**
     * The provider's verdict on {@code checkedKey} (production: from {@link #validatePremiumKey}, on
     * OkHttp's dispatcher). Main thread here, as a test calls it.
     */
    @androidx.annotation.VisibleForTesting
    public void onPremiumKeyVerdict(PremiumKeys.Provider p, String checkedKey, ApiKeyPreferences.Verdict verdict,
                                    String detail)
    {
        applyPremiumVerdict(p, checkedKey, premiumState(p), verdict, detail);
    }

    /**
     * Keeps a verdict only for the key that is still stored. VALID records it and resumes the
     * automatic scene audio for the provider, ALWAYS: the pause may already be gone (a key edit
     * clears it) while books are still held back for want of a validated key. INVALID clears the
     * validation; UNVERIFIED changes nothing. {@code state} was made on the main thread; it is only
     * posted to here.
     */
    private void applyPremiumVerdict(PremiumKeys.Provider p, String key, MutableLiveData<KeyState> state,
                                     ApiKeyPreferences.Verdict verdict, String detail)
    {
        // The user may have edited the key while the check was in flight: only a verdict about the
        // key that is still stored is kept.
        boolean stillCurrent = key.equals(PremiumKeys.getKey(getApplication(), p));
        if (stillCurrent && verdict == ApiKeyPreferences.Verdict.VALID)
        {
            PremiumKeys.markValidated(getApplication(), p, key);
            resumeAutomaticAudio.accept(p);
        }
        else if (stillCurrent && verdict == ApiKeyPreferences.Verdict.INVALID)
        {
            PremiumKeys.clearValidation(getApplication(), p);
        }
        if (verdict == ApiKeyPreferences.Verdict.UNVERIFIED)
        {
            // Never unlocks, never revokes: a transient failure says nothing about the key.
            state.postValue(new KeyState(KeyStatus.UNVERIFIED, detail));
        }
        else if (stillCurrent)
        {
            state.postValue(new KeyState(verdict == ApiKeyPreferences.Verdict.VALID
                    ? KeyStatus.VALID : KeyStatus.INVALID, verdict == ApiKeyPreferences.Verdict.VALID ? detail : null));
        }
        else
        {
            state.postValue(derivePremiumState(p, PremiumKeys.getKey(getApplication(), p)));
        }
    }

    private KeyState derivePremiumState(PremiumKeys.Provider p, String key)
    {
        if (key.isEmpty())
        {
            return new KeyState(KeyStatus.MISSING, null);
        }
        boolean validated = key.equals(PremiumKeys.getKey(getApplication(), p))
                && PremiumKeys.isReady(getApplication(), p);
        return new KeyState(validated ? KeyStatus.VALID : KeyStatus.UNVALIDATED, null);
    }
}
