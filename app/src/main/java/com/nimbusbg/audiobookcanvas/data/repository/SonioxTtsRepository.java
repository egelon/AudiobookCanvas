package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.KeyVerdictListener;
import com.nimbusbg.audiobookcanvas.data.network.SonioxTtsRequest;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SonioxVoices;

import java.io.File;
import java.util.function.Supplier;

import okhttp3.CacheControl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * The Soniox cloud voice engine ({@code VoiceMode.SONIOX}): one request per line, the audio bytes
 * in the answer, written to the clip path through {@code .tmp} and a rename.
 *
 * <p>Runs on {@link PremiumHttp}'s own plain client (never the OpenAI client or key). The key is
 * read from the vault at call time and goes only in the Authorization header; it is never logged
 * and never in a body, URL or exception. Results come back through {@link CloudTtsListener} on
 * the OkHttp dispatcher, except a missing key or a voice outside {@link SonioxVoices}, which are
 * reported at once on the caller's thread with nothing sent. This class also owns the key check.
 * Concurrency and retries are the caller's (the scene orchestrator).</p>
 */
public class SonioxTtsRepository {

    public static final String MODEL = "tts-rt-v2";
    /** The model component of the clip key: another model makes another clip. */
    public static final String CLIP_KEY = MODEL;

    static final String TTS_URL = "https://tts-rt.soniox.com/tts";
    static final String MODELS_URL = "https://api.soniox.com/v1/tts-models";
    private static final String AUDIO_FORMAT = "mp3";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Gson GSON = new Gson();

    private final OkHttpClient http;
    private final String ttsUrl;
    private final String modelsUrl;
    private final Supplier<String> key;

    public SonioxTtsRepository(Context ctx) {
        this(PremiumHttp.client(), TTS_URL, MODELS_URL,
                () -> PremiumKeys.getKey(ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx,
                        PremiumKeys.Provider.SONIOX));
    }

    /** Test seam: a client and endpoints of the test's choosing. */
    SonioxTtsRepository(OkHttpClient http, String ttsUrl, String modelsUrl, Supplier<String> key) {
        this.http = http;
        this.ttsUrl = ttsUrl;
        this.modelsUrl = modelsUrl;
        this.key = key;
    }

    /**
     * Voices {@code text} with {@code voiceId} (an {@link SonioxVoices} id, {@code snx:Maya}) into
     * {@code out}. {@code appLang} is the app language code ({@code bg_BG} is sent as {@code bg}).
     */
    public void synthesize(@NonNull String text, @NonNull String voiceId, @Nullable String appLang,
                           @NonNull File out, @NonNull CloudTtsListener l) {
        String apiKey = trimmedKey();
        if (apiKey.isEmpty()) {
            l.onFailed(PremiumFailure.keyMissing(PremiumKeys.Provider.SONIOX));
            return;
        }
        if (!SonioxVoices.isSonioxVoice(voiceId)) {
            l.onFailed(PremiumFailure.oneOff(PremiumKeys.Provider.SONIOX, 0));
            return;
        }
        SonioxTtsRequest body = new SonioxTtsRequest(MODEL, PremiumHttp.languageOf(appLang),
                SonioxVoices.voiceName(voiceId), AUDIO_FORMAT, text);
        Request request = PremiumHttp.withKeyHeader(new Request.Builder()
                .url(ttsUrl)
                .post(RequestBody.create(GSON.toJson(body), JSON)), "Authorization", "Bearer " + apiKey);
        if (request == null) {
            l.onFailed(PremiumFailure.keyRejected(PremiumKeys.Provider.SONIOX));
            return;
        }
        PremiumHttp.downloadClip(http, PremiumKeys.Provider.SONIOX, request, out, l);
    }

    /**
     * Checks {@code key} (trimmed) with the free models list. 2xx is VALID, 401/403 INVALID,
     * anything else (and no answer) UNVERIFIED.
     */
    public void validateKey(@NonNull String key, @NonNull KeyVerdictListener l) {
        Request request = PremiumHttp.withKeyHeader(new Request.Builder()
                .url(modelsUrl)
                .get()
                .cacheControl(CacheControl.FORCE_NETWORK), "Authorization", "Bearer " + key.trim());
        if (request == null) {
            l.onVerdict(ApiKeyPreferences.Verdict.INVALID, null);
            return;
        }
        PremiumHttp.checkKey(http, request, body -> null, null, l);
    }

    private String trimmedKey() {
        String k = key.get();
        return k == null ? "" : k.trim();
    }
}
