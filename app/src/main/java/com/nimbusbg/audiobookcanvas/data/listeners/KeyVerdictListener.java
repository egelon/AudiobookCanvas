package com.nimbusbg.audiobookcanvas.data.listeners;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;

/**
 * The answer to a premium provider's key check. Called on a network thread, once.
 * {@code detail} is words for the user (e.g. the credits left), or for UNVERIFIED the HTTP code
 * when there was one; null when there is nothing to add.
 */
public interface KeyVerdictListener {
    void onVerdict(ApiKeyPreferences.Verdict verdict, @Nullable String detail);
}
