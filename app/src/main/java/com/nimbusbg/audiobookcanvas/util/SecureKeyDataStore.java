package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.preference.PreferenceDataStore;

/**
 * Routes a Settings key field ({@code EditTextPreference}) to the {@link SecureKeyStore} vault
 * instead of the default preferences, so a pasted key is never written in plaintext. Only the
 * API-key preferences use it; every other preference keeps the default store.
 */
public final class SecureKeyDataStore extends PreferenceDataStore {

    private final Context app;

    public SecureKeyDataStore(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        this.app = appCtx != null ? appCtx : ctx;
    }

    @Nullable
    @Override
    public String getString(String key, @Nullable String defValue) {
        String value = SecureKeyStore.get(app).read(key);
        return value.isEmpty() ? defValue : value;
    }

    @Override
    public void putString(String key, @Nullable String value) {
        SecureKeyStore.get(app).write(key, value);
    }
}
