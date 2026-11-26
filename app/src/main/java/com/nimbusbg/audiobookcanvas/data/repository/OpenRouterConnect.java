package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.net.Uri;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.Provider;
import com.nimbusbg.audiobookcanvas.util.Pkce;

/**
 * "Connect OpenRouter": one tap sends the user to OpenRouter's sign-in page (OAuth PKCE); the callback
 * ({@code audiobookcanvas://openrouter-auth}, handled by {@code OpenRouterCallbackActivity}) brings a one-time
 * code that is exchanged for a key on the USER's own OpenRouter account (their own free quota). The key is
 * stored as the OpenRouter key and counts as validated (OpenRouter itself issued it).
 *
 * <p>Process-wide static state, like the model installers: the sign-in outlives the Settings screen, and the
 * verifier is kept in preferences so a fold / unfold or process death in between does not lose it.</p>
 */
public final class OpenRouterConnect
{
    public enum Status { IDLE, WAITING, EXCHANGING, CONNECTED, FAILED }

    public static final class State
    {
        public final Status status;
        public final String detail;

        State(Status status, String detail)
        {
            this.status = status;
            this.detail = detail;
        }
    }

    private static final MutableLiveData<State> STATE = new MutableLiveData<>(new State(Status.IDLE, null));

    private OpenRouterConnect() { }

    public static LiveData<State> getState()
    {
        return STATE;
    }

    /** Starts a sign-in: stores a fresh verifier + state and returns the page to open in the browser. */
    public static Uri start(Context ctx)
    {
        String verifier = Pkce.newVerifier();
        String state = Pkce.newVerifier().substring(0, 16);
        LlmProviderPreferences.savePkce(ctx.getApplicationContext(), verifier, state);
        STATE.postValue(new State(Status.WAITING, null));
        return Pkce.authUrl(verifier, state);
    }

    /** The browser came back: checks the state, exchanges the code, stores the key. */
    public static void handleCallback(Context ctx, Uri uri)
    {
        final Context app = ctx.getApplicationContext();
        String code = uri == null ? null : uri.getQueryParameter("code");
        String state = uri == null ? null : uri.getQueryParameter("state");
        String verifier = LlmProviderPreferences.pkceVerifier(app);
        String expected = LlmProviderPreferences.pkceState(app);
        if (code == null || code.isEmpty())
        {
            STATE.postValue(new State(Status.FAILED, "sign-in was cancelled"));
            return;
        }
        if (verifier == null || (expected != null && state != null && !expected.equals(state)))
        {
            STATE.postValue(new State(Status.FAILED, "this sign-in was not started here"));
            return;
        }
        STATE.postValue(new State(Status.EXCHANGING, null));
        CloudLlmRepository.exchangeOpenRouterCode(code, verifier, new CloudLlmRepository.KeyListener()
        {
            @Override
            public void onKey(String key)
            {
                LlmProviderPreferences.setKey(app, Provider.OPENROUTER, key);
                LlmProviderPreferences.markValidated(app, Provider.OPENROUTER, key);
                LlmProviderPreferences.clearPkce(app);
                STATE.postValue(new State(Status.CONNECTED, null));
            }

            @Override
            public void onError(String message)
            {
                STATE.postValue(new State(Status.FAILED, message));
            }
        });
    }

    /** Forgets the stored OpenRouter key (the user can revoke it at openrouter.ai/keys). */
    public static void disconnect(Context ctx)
    {
        Context app = ctx.getApplicationContext();
        LlmProviderPreferences.setKey(app, Provider.OPENROUTER, "");
        LlmProviderPreferences.clearValidation(app, Provider.OPENROUTER);
        STATE.postValue(new State(Status.IDLE, null));
    }
}
