package com.nimbusbg.audiobookcanvas.data.repository;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.KeyVerdictListener;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import okio.Okio;

/**
 * What the two premium repositories share: ONE plain OkHttp client with no cache, no interceptor
 * and no OpenAI key (never {@code OkHttpSingleton}, whose client logs bodies in debug builds and
 * whose request helpers attach the OpenAI key), and the audio-download step that never lets an
 * error body reach a clip path.
 */
final class PremiumHttp {

    /** An error body is read as a string, at most this many bytes, only to classify it. */
    static final long ERROR_BODY_MAX_BYTES = 4096;

    private static OkHttpClient client;

    private PremiumHttp() {
    }

    /** The shared client: connect 30 s, read and whole call 120 s, no cache. */
    static synchronized OkHttpClient client() {
        if (client == null) {
            client = new OkHttpClient.Builder()
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(120, TimeUnit.SECONDS)
                    .callTimeout(120, TimeUnit.SECONDS)
                    .build();
        }
        return client;
    }

    /** A 4 KB-capped string of an error answer; "" when it cannot be read. */
    static String errorBody(Response response) {
        try {
            return response.peekBody(ERROR_BODY_MAX_BYTES).string();
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    /**
     * Sends {@code request} on {@code http} and, on 2xx, writes the body to {@code out + ".tmp"} then renames it
     * over {@code out}. A non-2xx answer is classified and nothing is written; a failure at any
     * point deletes the partial file. Exactly one listener call.
     */
    static void downloadClip(OkHttpClient http, PremiumKeys.Provider provider, Request request, File out,
                             CloudTtsListener l) {
        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                l.onFailed(PremiumFailure.network(provider));
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (Response r = response) {
                    if (!r.isSuccessful()) {
                        l.onFailed(PremiumFailure.classify(provider, r.code(), errorBody(r), r.header("Retry-After")));
                        return;
                    }
                    ResponseBody body = r.body();
                    File tmp = new File(out.getPath() + ".tmp");
                    long written;
                    try {
                        written = writeBody(body, tmp);
                        if (written <= 0) {
                            tmp.delete();
                            l.onFailed(PremiumFailure.oneOff(provider, r.code()));
                            return;
                        }
                        Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException | RuntimeException e) {
                        tmp.delete();
                        l.onFailed(PremiumFailure.network(provider));
                        return;
                    }
                    l.onDone(out);
                }
            }
        });
    }

    /**
     * Sends a key-check {@code request} and reports the verdict ({@link PremiumFailure#checkKey}).
     * {@code creditsDetail} turns a 2xx body into words (null for none); a throw from it means none.
     * A request that gets no answer is UNVERIFIED, never INVALID. Exactly one listener call.
     */
    static void checkKey(OkHttpClient http, Request request, Function<String, String> creditsDetail,
                         @Nullable String noAccountReadDetail, KeyVerdictListener l) {
        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                l.onVerdict(ApiKeyPreferences.Verdict.UNVERIFIED, null);
            }

            @Override
            public void onResponse(Call call, Response response) {
                PremiumFailure.KeyCheck check;
                try (Response r = response) {
                    String body = errorBody(r);
                    String credits = null;
                    if (r.isSuccessful()) {
                        try {
                            credits = creditsDetail.apply(body);
                        } catch (RuntimeException e) {
                            credits = null;
                        }
                    }
                    check = PremiumFailure.checkKey(r.code(), body, credits, noAccountReadDetail);
                }
                l.onVerdict(check.verdict, check.detail);
            }
        });
    }

    /** The app language code as a provider wants it: {@code "bg_BG"} becomes {@code "bg"}; null when blank. */
    @Nullable
    static String languageOf(@Nullable String appLang) {
        if (appLang == null) {
            return null;
        }
        String code = appLang.trim();
        int cut = code.indexOf('_');
        if (cut < 0) {
            cut = code.indexOf('-');
        }
        if (cut >= 0) {
            code = code.substring(0, cut);
        }
        return code.isEmpty() ? null : code.toLowerCase(Locale.ROOT);
    }

    private static long writeBody(@Nullable ResponseBody body, File tmp) throws IOException {
        if (body == null) {
            return 0;
        }
        try (BufferedSink sink = Okio.buffer(Okio.sink(tmp))) {
            return sink.writeAll(body.source());
        }
    }
}
