package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.KeyVerdictListener;
import com.nimbusbg.audiobookcanvas.data.network.SonioxTtsRequest;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.PerformanceTags;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SonioxVoices;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import okhttp3.CacheControl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * The Soniox cloud voice engine ({@code VoiceMode.SONIOX}): raw 16-bit PCM at 24 kHz, written as
 * ONE mono WAV per line at the clip path.
 *
 * <p><b>Long lines are split.</b> Soniox's REST TTS caps the audio of one request at 2 minutes
 * and, past it, still answers 200 with the audio cut short. So a line longer than
 * {@link #SONIOX_MAX_CHARS} is split by {@link KittenTextChunker} (sentence, clause, then word
 * cuts; a leading Soniox mood tag goes onto every piece, {@link #pieces}); the pieces are voiced
 * one after the other with the same key, voice and language, and joined with {@link #GAP_MS} of
 * silence. A piece longer than {@link #MAX_PIECE_SECONDS} was cut by that cap and fails
 * ({@code ONE_OFF}). A piece failing fails the line and nothing is written, except that a
 * {@code RETRYABLE} failure after a piece has arrived is retried here, that piece only, so a paid
 * piece is never bought again ({@code PieceChain}); the clip goes through a unique temp file and
 * one atomic rename.</p>
 *
 * <p>Runs on {@link PremiumHttp}'s own plain client (never the OpenAI client or key). The key is
 * read from the vault at call time and goes only in the Authorization header; it is never logged
 * and never in a body, URL or exception. Results come back through {@link CloudTtsListener} on
 * the OkHttp dispatcher, except a missing key or a voice outside {@link SonioxVoices}, which are
 * reported at once on the caller's thread with nothing sent. This class also owns the key check.
 * Concurrency and line retries are the caller's (the scene orchestrator): only a line none of
 * whose pieces has arrived comes back {@code RETRYABLE}, so a retried line was never paid for.</p>
 */
public class SonioxTtsRepository {

    public static final String MODEL = "tts-rt-v2";
    /** Raw signed 16-bit little-endian PCM, mono. */
    static final String AUDIO_FORMAT = "pcm_s16le";
    static final int SAMPLE_RATE = 24000;
    /** A longer line is split into pieces of at most this many characters (about a minute of speech). */
    static final int SONIOX_MAX_CHARS = 900;
    /** Silence between the pieces of a split line. */
    static final int GAP_MS = 120;
    /** Soniox cuts at 120 s and still answers 200: a piece longer than this was cut. */
    static final int MAX_PIECE_SECONDS = 115;
    static final long MAX_PIECE_BYTES = (long) MAX_PIECE_SECONDS * SAMPLE_RATE * 2;
    /** Tries of one later piece of a split line (the pieces before it are already paid). */
    static final int PIECE_MAX_ATTEMPTS = 5;
    /** Timer for a later piece's retry; daemon, so it never holds the process. */
    private static final ScheduledExecutorService PIECE_RETRY = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "soniox-piece-retry");
        t.setDaemon(true);
        return t;
    });

    /**
     * The model component of the clip key, with everything else that changes how a clip sounds
     * (format, rate, piece length, gap): another value makes another clip.
     */
    public static final String CLIP_KEY = MODEL + "/pcm" + (SAMPLE_RATE / 1000) + "k/split" + SONIOX_MAX_CHARS
            + "/g" + GAP_MS;

    static final String TTS_URL = "https://tts-rt.soniox.com/tts";
    static final String MODELS_URL = "https://api.soniox.com/v1/tts-models";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Gson GSON = new Gson();

    private final OkHttpClient http;
    private final String ttsUrl;
    private final String modelsUrl;
    private final Supplier<String> key;
    /** First back-off of a later piece's retry; doubles per try. A test makes it short. */
    long pieceRetryBaseMillis = 2000;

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
        String language = PremiumHttp.languageOf(appLang);
        String voice = SonioxVoices.voiceName(voiceId);
        List<Request> requests = new ArrayList<>();
        for (String piece : pieces(text)) {
            SonioxTtsRequest body = new SonioxTtsRequest(MODEL, language, voice, AUDIO_FORMAT, SAMPLE_RATE, piece);
            Request request = PremiumHttp.withKeyHeader(new Request.Builder()
                    .url(ttsUrl)
                    .post(RequestBody.create(GSON.toJson(body), JSON)), "Authorization", "Bearer " + apiKey);
            if (request == null) {
                l.onFailed(PremiumFailure.keyRejected(PremiumKeys.Provider.SONIOX));
                return;
            }
            requests.add(request);
        }
        new PieceChain(requests, out, l).sendNext();
    }

    /**
     * The texts sent for one line: the line itself, untouched, when it has at most
     * {@link #SONIOX_MAX_CHARS} characters; else {@link KittenTextChunker}'s pieces (whitespace
     * collapsed), each starting with the line's Soniox mood tag when it has one
     * ({@link PerformanceTags#leadingSonioxMoodTag}; the chunker knows only Kitten's mood words),
     * and none longer than {@link #SONIOX_MAX_CHARS}, tag included. Pure.
     */
    static List<String> pieces(String text) {
        if (text.length() <= SONIOX_MAX_CHARS) {
            return Collections.singletonList(text);
        }
        String tag = PerformanceTags.leadingSonioxMoodTag(text);
        String prefix = tag == null ? "" : tag + " ";
        List<String> parts = KittenTextChunker.split(text.substring(prefix.length()),
                SONIOX_MAX_CHARS - prefix.length());
        List<String> pieces = new ArrayList<>(parts.size());
        for (String part : parts) {
            pieces.add(prefix + part);
        }
        return pieces;
    }

    /**
     * The pieces' PCM joined with {@code gapSamples} of silence between them, as floats for
     * {@link WavWriter#writePcm16Mono} (each piece is little-endian 16-bit, an even byte count).
     */
    static float[] join(List<byte[]> pieces, int gapSamples) {
        long total = (long) Math.max(0, pieces.size() - 1) * gapSamples;
        for (byte[] p : pieces) {
            total += p.length / 2;
        }
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("line too long: " + total + " samples");
        }
        float[] out = new float[(int) total];
        int pos = 0;
        for (int i = 0; i < pieces.size(); i++) {
            if (i > 0) {
                pos += gapSamples;  // already zero
            }
            byte[] p = pieces.get(i);
            for (int b = 0; b + 1 < p.length; b += 2) {
                short s = (short) ((p[b] & 0xff) | (p[b + 1] << 8));
                out[pos++] = s / 32767f;
            }
        }
        return out;
    }

    /**
     * Writes the joined pieces as ONE WAV: {@link WavWriter#writePcm16Mono} into a temp file of its
     * own beside {@code out} (never a name derived from {@code out}: two requests for one
     * content-addressed clip must not share it), then one atomic rename over {@code out}. Null when
     * {@code out} holds the clip; else {@code ONE_OFF} with nothing left behind.
     */
    @Nullable
    static PremiumFailure writeClip(List<byte[]> pieces, File out) {
        File staging = null;
        try {
            float[] samples = join(pieces, SAMPLE_RATE * GAP_MS / 1000);
            staging = File.createTempFile("soniox-", ".tmp", out.getAbsoluteFile().getParentFile());
            WavWriter.writePcm16Mono(staging, samples, SAMPLE_RATE);
            Files.move(staging.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return null;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if (staging != null) {
                staging.delete();
            }
            return PremiumFailure.oneOff(PremiumKeys.Provider.SONIOX, 0);
        }
    }

    /**
     * One line's pieces, sent one after the other: each piece is asked for only once the one before
     * it has arrived whole. After the last piece the clip is written. Exactly one listener call,
     * with {@link CloudTtsListener#onProgress} after each piece that is not the last and before each
     * piece retry.
     *
     * <p><b>Paid pieces are never bought again.</b> A {@code RETRYABLE} failure of the FIRST piece
     * goes to the caller as it is (nothing was paid; the caller retries the line). Once a piece has
     * arrived, a {@code RETRYABLE} failure of a later piece is retried HERE, that piece only, up to
     * {@link #PIECE_MAX_ATTEMPTS} times (Retry-After, else {@code 2^n} x {@link #pieceRetryBaseMillis});
     * if it still fails the line fails {@code ONE_OFF}, so the caller does not send the whole line
     * (and its paid pieces) again. Any other failure ends the line at once.</p>
     */
    private final class PieceChain {
        private final List<Request> requests;
        private final File out;
        private final CloudTtsListener l;
        // Touched by one callback at a time: each piece is sent from the previous piece's callback
        // (or from the retry timer, which only runs after that callback has returned).
        private final List<byte[]> pcm = new ArrayList<>();
        private int attempt = 1;

        PieceChain(List<Request> requests, File out, CloudTtsListener l) {
            this.requests = requests;
            this.out = out;
            this.l = l;
        }

        void sendNext() {
            PremiumHttp.fetchBody(http, PremiumKeys.Provider.SONIOX, requests.get(pcm.size()), MAX_PIECE_BYTES,
                    new PremiumHttp.BodyListener() {
                        @Override
                        public void onBody(byte[] body) {
                            PremiumFailure failure;
                            try {
                                if (body.length % 2 != 0) {
                                    // Not whole 16-bit samples: not the PCM that was asked for.
                                    failure = PremiumFailure.oneOff(PremiumKeys.Provider.SONIOX, 200);
                                } else {
                                    pcm.add(body);
                                    attempt = 1;
                                    if (pcm.size() < requests.size()) {
                                        l.onProgress();
                                        sendNext();
                                        return;
                                    }
                                    failure = writeClip(pcm, out);
                                    pcm.clear();
                                }
                            } catch (RuntimeException | OutOfMemoryError e) {
                                pcm.clear();
                                failure = PremiumFailure.oneOff(PremiumKeys.Provider.SONIOX, 0);
                            }
                            if (failure != null) {
                                l.onFailed(failure);
                            } else {
                                l.onDone(out);
                            }
                        }

                        @Override
                        public void onFailed(PremiumFailure failure) {
                            if (pcm.isEmpty() || failure.kind != PremiumFailure.Kind.RETRYABLE) {
                                pcm.clear();
                                l.onFailed(failure);
                                return;
                            }
                            if (attempt >= PIECE_MAX_ATTEMPTS) {
                                pcm.clear();
                                l.onFailed(PremiumFailure.oneOff(PremiumKeys.Provider.SONIOX, failure.httpCode));
                                return;
                            }
                            long delayMs = failure.retryAfterSeconds > 0
                                    ? failure.retryAfterSeconds * 1000L
                                    : pieceRetryBaseMillis << (attempt - 1);
                            attempt++;
                            l.onProgress();
                            PIECE_RETRY.schedule(PieceChain.this::sendNext, delayMs, TimeUnit.MILLISECONDS);
                        }
                    });
        }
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
