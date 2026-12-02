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
import okio.BufferedSource;
import okio.Okio;

/**
 * What the premium repositories share: ONE plain OkHttp client with no cache, no interceptor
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
                    // A redirect strips only Authorization: xi-api-key would follow it to wherever it points.
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build();
        }
        return client;
    }

    /**
     * Adds the key header and builds. Null when the key has a character a header cannot carry
     * (outside printable ASCII): OkHttp's {@code IllegalArgumentException} names the offending
     * value, the key, so it is swallowed here, never logged or rethrown. Nothing has been sent then.
     */
    @Nullable
    static Request withKeyHeader(Request.Builder builder, String name, String value) {
        try {
            return builder.header(name, value).build();
        } catch (IllegalArgumentException e) {
            return null;
        }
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
     * Sends {@code request} on {@code http} and, on 2xx, writes the body to a temp file of its own
     * beside {@code out} then renames it over {@code out}. A non-2xx answer is classified and nothing is written; a failure at any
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
                PremiumFailure failure;
                try (Response r = response) {
                    failure = save(provider, r, out);
                }
                if (failure != null) {
                    l.onFailed(failure);
                } else {
                    l.onDone(out);
                }
            }
        });
    }

    /** What {@link #fetchBody} hands back: exactly one of the two calls, once. */
    interface BodyListener {
        /** The whole 2xx body: not empty, at most the cap. */
        void onBody(byte[] body);

        void onFailed(PremiumFailure failure);
    }

    /**
     * {@link #downloadClip} into memory instead of a file (Soniox's raw PCM pieces, joined by the
     * caller): a non-2xx answer is classified; after a 2xx, an empty body, a stream cut mid-body
     * and a body longer than {@code maxBytes} are {@code ONE_OFF} (paid for, never retried);
     * no answer is {@code RETRYABLE}. At most {@code maxBytes + 1} bytes are ever buffered; running
     * out of memory reading them is {@code ONE_OFF} too (the listener is always called).
     * Exactly one listener call, on the OkHttp dispatcher.
     */
    static void fetchBody(OkHttpClient http, PremiumKeys.Provider provider, Request request, long maxBytes,
                          BodyListener l) {
        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                l.onFailed(PremiumFailure.network(provider));
            }

            @Override
            public void onResponse(Call call, Response response) {
                byte[] body = null;
                PremiumFailure failure;
                try (Response r = response) {
                    if (!r.isSuccessful()) {
                        failure = PremiumFailure.classify(provider, r.code(), errorBody(r), r.header("Retry-After"));
                    } else {
                        failure = PremiumFailure.oneOff(provider, r.code());
                        try {
                            body = readBounded(r.body(), maxBytes);
                            if (body != null && body.length > 0) {
                                failure = null;
                            }
                        } catch (IOException | RuntimeException | OutOfMemoryError e) {
                            body = null;
                        }
                    }
                }
                if (failure != null) {
                    l.onFailed(failure);
                } else {
                    l.onBody(body);
                }
            }
        });
    }

    /** The whole body, or null when there is none or it is longer than {@code maxBytes}. */
    @Nullable
    private static byte[] readBounded(@Nullable ResponseBody body, long maxBytes) throws IOException {
        if (body == null) {
            return null;
        }
        BufferedSource source = body.source();
        if (source.request(maxBytes + 1)) {
            return null;
        }
        return source.readByteArray();
    }

    /**
     * {@link #downloadClip} on the calling thread (the ElevenLabs sounds, bought one after the other
     * on a scene-job thread): the same rules, so only a 2xx body reaches {@code out}.
     *
     * @return null when {@code out} holds the body; else why not (no answer is {@code RETRYABLE})
     */
    @Nullable
    static PremiumFailure downloadSync(OkHttpClient http, PremiumKeys.Provider provider, Request request, File out) {
        try (Response r = http.newCall(request).execute()) {
            return save(provider, r, out);
        } catch (IOException | RuntimeException e) {
            return PremiumFailure.network(provider);
        }
    }

    /**
     * A non-2xx answer (a redirect included: the client does not follow) is classified and nothing is
     * written; a 2xx body goes to a UNIQUE temp file in {@code out}'s directory (two requests for
     * one content-addressed clip never share it) and is renamed atomically over {@code out}.
     * Every failure after the 2xx (an empty body, a cut stream, a failed write or rename) is
     * {@code ONE_OFF}, never {@code RETRYABLE}: the answer was paid for, and the automatic path
     * retries the scene on its next round. A failed write deletes the partial file. Null when
     * {@code out} holds the body.
     */
    @Nullable
    private static PremiumFailure save(PremiumKeys.Provider provider, Response r, File out) {
        if (!r.isSuccessful()) {
            return PremiumFailure.classify(provider, r.code(), errorBody(r), r.header("Retry-After"));
        }
        File tmp = null;
        try {
            tmp = File.createTempFile("premium-", ".tmp", out.getAbsoluteFile().getParentFile());
            if (writeBody(r.body(), tmp) <= 0) {
                tmp.delete();
                return PremiumFailure.oneOff(provider, r.code());
            }
            Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return null;
        } catch (IOException | RuntimeException e) {
            if (tmp != null) {
                tmp.delete();
            }
            return PremiumFailure.oneOff(provider, r.code());
        }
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
