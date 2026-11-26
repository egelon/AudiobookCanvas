package com.nimbusbg.audiobookcanvas.views;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.nimbusbg.audiobookcanvas.data.repository.OpenRouterConnect;
import com.nimbusbg.audiobookcanvas.util.Pkce;

/**
 * Receives the OpenRouter sign-in redirect ({@code audiobookcanvas://openrouter-auth?code=...}), hands it to
 * {@link OpenRouterConnect} and closes. It has no UI: launched as singleTask in the app's own task, finishing
 * reveals the Settings screen the sign-in started from (or opens the app when its task is gone).
 */
public class OpenRouterCallbackActivity extends Activity
{
    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        handle(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent)
    {
        super.onNewIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent)
    {
        if (intent != null && Pkce.isCallback(intent.getData()))
        {
            OpenRouterConnect.handleCallback(this, intent.getData());
        }
        if (isTaskRoot())
        {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        finish();
    }
}
