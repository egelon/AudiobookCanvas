package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.KeyVerdictListener;
import com.nimbusbg.audiobookcanvas.data.network.ElevenLabsTtsRequest;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.ElevenLabsVoices;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;

import java.io.File;
import java.util.function.Supplier;

import okhttp3.CacheControl;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * The ElevenLabs cloud voice engine ({@code VoiceMode.ELEVENLABS}): same shape and rules as
 * {@link SonioxTtsRepository} (own plain client, key from the vault at call time and only in the
 * {@code xi-api-key} header, a unique temp file beside the clip then one atomic rename, no key in a log, body, URL or exception).
 *
 * <p>The voice id is the path segment ({@code el:<voice_id>} from {@link ElevenLabsVoices},
 * stripped here; only catalog ids are sent) and {@code output_format=mp3_44100_128} is the query.
 * The key check is {@code GET /v1/user/subscription}; on 2xx its detail is the credits left.</p>
 */
public class ElevenLabsTtsRepository {

    public static final String MODEL = "eleven_v4";
    /** The model component of the clip key: another model makes another clip. */
    public static final String CLIP_KEY = MODEL;

    static final String BASE_URL = "https://api.elevenlabs.io";
    private static final String OUTPUT_FORMAT = "mp3_44100_128";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Gson GSON = new Gson();

    private final Context app;
    private final OkHttpClient http;
    private final String baseUrl;
    private final Supplier<String> key;

    public ElevenLabsTtsRepository(Context ctx) {
        this(ctx, PremiumHttp.client(), BASE_URL, null);
    }

    /** Test seam: a client, a base URL and a key of the test's choosing ({@code null} key = the vault). */
    ElevenLabsTtsRepository(Context ctx, OkHttpClient http, String baseUrl, @Nullable Supplier<String> key) {
        Context appCtx = ctx.getApplicationContext();
        this.app = appCtx != null ? appCtx : ctx;
        this.http = http;
        this.baseUrl = baseUrl;
        this.key = key != null ? key : () -> PremiumKeys.getKey(app, PremiumKeys.Provider.ELEVENLABS);
    }

    /**
     * Voices {@code text} (already carrying its tags) with {@code voiceId} into {@code out}.
     * {@code appLang} is the app language code ({@code en_US} is sent as {@code en}).
     */
    public void synthesize(@NonNull String text, @NonNull String voiceId, @Nullable String appLang,
                           @NonNull File out, @NonNull CloudTtsListener l) {
        String apiKey = trimmedKey();
        if (apiKey.isEmpty()) {
            l.onFailed(PremiumFailure.keyMissing(PremiumKeys.Provider.ELEVENLABS));
            return;
        }
        HttpUrl base = HttpUrl.parse(baseUrl);
        if (!ElevenLabsVoices.isElevenLabsVoice(voiceId) || base == null) {
            l.onFailed(PremiumFailure.oneOff(PremiumKeys.Provider.ELEVENLABS, 0));
            return;
        }
        HttpUrl url = base.newBuilder()
                .addPathSegments("v1/text-to-speech")
                .addPathSegment(ElevenLabsVoices.voiceName(voiceId))
                .addQueryParameter("output_format", OUTPUT_FORMAT)
                .build();
        ElevenLabsTtsRequest body = new ElevenLabsTtsRequest(text, MODEL, PremiumHttp.languageOf(appLang));
        Request request = PremiumHttp.withKeyHeader(new Request.Builder()
                .url(url)
                .post(RequestBody.create(GSON.toJson(body), JSON)), "xi-api-key", apiKey);
        if (request == null) {
            l.onFailed(PremiumFailure.keyRejected(PremiumKeys.Provider.ELEVENLABS));
            return;
        }
        PremiumHttp.downloadClip(http, PremiumKeys.Provider.ELEVENLABS, request, out, l);
    }

    /**
     * Checks {@code key} (trimmed) with the free subscription read. 2xx is VALID with the credits
     * left as detail; a key that authenticates but cannot read the account is VALID with that
     * said; 401/403 otherwise INVALID; anything else (and no answer) UNVERIFIED.
     */
    public void validateKey(@NonNull String key, @NonNull KeyVerdictListener l) {
        HttpUrl base = HttpUrl.parse(baseUrl);
        if (base == null) {
            l.onVerdict(ApiKeyPreferences.Verdict.UNVERIFIED, null);
            return;
        }
        Request request = PremiumHttp.withKeyHeader(new Request.Builder()
                .url(base.newBuilder().addPathSegments("v1/user/subscription").build())
                .get()
                .cacheControl(CacheControl.FORCE_NETWORK), "xi-api-key", key.trim());
        if (request == null) {
            l.onVerdict(ApiKeyPreferences.Verdict.INVALID, null);
            return;
        }
        PremiumHttp.checkKey(http, request, this::creditsLeft,
                app.getString(R.string.premium_key_no_account_read), l);
    }

    /** "9,000 credits left" from a subscription body; null when the counts are not there. */
    @Nullable
    private String creditsLeft(String body) {
        JsonObject o = JsonParser.parseString(body).getAsJsonObject();
        if (!o.has("character_limit") || !o.has("character_count")) {
            return null;
        }
        long left = Math.max(0L, o.get("character_limit").getAsLong() - o.get("character_count").getAsLong());
        return app.getString(R.string.premium_key_credits_left, left);
    }

    private String trimmedKey() {
        String k = key.get();
        return k == null ? "" : k.trim();
    }
}
