package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;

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
    private final MutableLiveData<KeyState> keyState = new MutableLiveData<>();

    public SettingsViewModel(@NonNull Application application)
    {
        super(application);
        gptApiRepository = new GptApiRepository(application);
        refreshKeyState();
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
}
