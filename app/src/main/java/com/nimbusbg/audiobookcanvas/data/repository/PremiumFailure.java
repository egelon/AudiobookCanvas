package com.nimbusbg.audiobookcanvas.data.repository;

import androidx.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;

/**
 * What a premium provider's answer means: an immutable verdict on one failed request, built by
 * {@link #classify}. The first four kinds are account-level (they cannot heal by retrying and
 * pause automatic generation for the provider); {@code RETRYABLE} is worth another attempt and
 * {@code ONE_OFF} just fails the scene.
 *
 * <p>The body's {@code detail.status} wins over the HTTP code: ElevenLabs uses 401 for a bad key,
 * for {@code quota_exceeded} and for {@code missing_permissions} (the last also seen as 403).
 * Soniox bodies carry no such status, so only its code applies. A body that is not JSON, or has
 * no such field, means no status. Pure and JVM-tested.</p>
 */
public final class PremiumFailure {

    public enum Kind { KEY_MISSING, KEY_REJECTED, OUT_OF_CREDITS, MISSING_PERMISSION, RETRYABLE, ONE_OFF }

    public final PremiumKeys.Provider provider;
    public final Kind kind;
    /** The HTTP status; 0 when the request never got an answer or never left the phone. */
    public final int httpCode;
    /** For {@code RETRYABLE}: the server's {@code Retry-After} clamped to 1..60 seconds, else 0. */
    public final long retryAfterSeconds;

    static final String STATUS_QUOTA = "quota_exceeded";
    static final String STATUS_MISSING_PERMISSIONS = "missing_permissions";
    static final String STATUS_INSUFFICIENT_PERMISSIONS = "insufficient_permissions";
    static final String STATUS_INVALID_KEY = "invalid_api_key";

    private static final long RETRY_AFTER_MAX_SECONDS = 60;

    public PremiumFailure(PremiumKeys.Provider provider, Kind kind, int httpCode, long retryAfterSeconds) {
        this.provider = provider;
        this.kind = kind;
        this.httpCode = httpCode;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    /** True for the kinds that cannot heal by retrying: the first four. */
    public boolean isAccountLevel() {
        return kind == Kind.KEY_MISSING || kind == Kind.KEY_REJECTED
                || kind == Kind.OUT_OF_CREDITS || kind == Kind.MISSING_PERMISSION;
    }

    /** No answer arrived (timeout, dropped connection): worth another attempt. */
    public static PremiumFailure network(PremiumKeys.Provider p) {
        return new PremiumFailure(p, Kind.RETRYABLE, 0, 0);
    }

    /** There is no key to send. */
    public static PremiumFailure keyMissing(PremiumKeys.Provider p) {
        return new PremiumFailure(p, Kind.KEY_MISSING, 0, 0);
    }

    /** The key cannot be sent at all (a character a header may not carry): the same as a rejected key. */
    public static PremiumFailure keyRejected(PremiumKeys.Provider p) {
        return new PremiumFailure(p, Kind.KEY_REJECTED, 0, 0);
    }

    /** A failure that retrying will not fix and that is not about the account (a refused voice, an empty answer). */
    public static PremiumFailure oneOff(PremiumKeys.Provider p, int httpCode) {
        return new PremiumFailure(p, Kind.ONE_OFF, httpCode, 0);
    }

    /** Classifies a non-2xx answer. First matching row wins; see the class comment. */
    public static PremiumFailure classify(PremiumKeys.Provider p, int code, @Nullable String body,
                                          @Nullable String retryAfterHeader) {
        String status = statusOf(body);
        Kind kind;
        if (STATUS_QUOTA.equals(status)) {
            kind = Kind.OUT_OF_CREDITS;
        } else if (isPermissionStatus(status)) {
            kind = Kind.MISSING_PERMISSION;
        } else if (STATUS_INVALID_KEY.equals(status)) {
            kind = Kind.KEY_REJECTED;
        } else if (code == 402) {
            kind = Kind.OUT_OF_CREDITS;
        } else if (code == 401 || code == 403) {
            kind = Kind.KEY_REJECTED;
        } else if (code == 408 || code == 429 || code >= 500) {
            kind = Kind.RETRYABLE;
        } else {
            kind = Kind.ONE_OFF;
        }
        long retryAfter = kind == Kind.RETRYABLE ? parseRetryAfter(retryAfterHeader) : 0;
        return new PremiumFailure(p, kind, code, retryAfter);
    }

    /**
     * What a key-check answer means. 2xx is VALID; a permission status with any code is VALID too
     * (the key authenticates, and a missing TTS or sound permission shows at use time) with
     * {@code noAccountReadDetail}; otherwise 401/403 is INVALID and anything else UNVERIFIED with
     * the code as its detail.
     */
    static KeyCheck checkKey(int code, @Nullable String body, @Nullable String creditsDetail,
                             @Nullable String noAccountReadDetail) {
        if (code >= 200 && code < 300) {
            return new KeyCheck(ApiKeyPreferences.Verdict.VALID, creditsDetail);
        }
        if (isPermissionStatus(statusOf(body))) {
            return new KeyCheck(ApiKeyPreferences.Verdict.VALID, noAccountReadDetail);
        }
        if (code == 401 || code == 403) {
            return new KeyCheck(ApiKeyPreferences.Verdict.INVALID, null);
        }
        return new KeyCheck(ApiKeyPreferences.Verdict.UNVERIFIED, Integer.toString(code));
    }

    /** A key check's verdict and the words that go with it (null when there are none). */
    static final class KeyCheck {
        final ApiKeyPreferences.Verdict verdict;
        @Nullable
        final String detail;

        KeyCheck(ApiKeyPreferences.Verdict verdict, @Nullable String detail) {
            this.verdict = verdict;
            this.detail = detail;
        }
    }

    private static boolean isPermissionStatus(@Nullable String status) {
        return STATUS_MISSING_PERMISSIONS.equals(status) || STATUS_INSUFFICIENT_PERMISSIONS.equals(status);
    }

    /** {@code detail.status} of an ElevenLabs error body; null for anything else. */
    @Nullable
    static String statusOf(@Nullable String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        try {
            JsonElement root = JsonParser.parseString(body);
            if (!root.isJsonObject()) {
                return null;
            }
            JsonElement detail = root.getAsJsonObject().get("detail");
            if (detail == null || !detail.isJsonObject()) {
                return null;
            }
            JsonObject d = detail.getAsJsonObject();
            JsonElement status = d.get("status");
            if (status == null || !status.isJsonPrimitive()) {
                return null;
            }
            return status.getAsString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long parseRetryAfter(@Nullable String header) {
        if (header == null) {
            return 0;
        }
        try {
            long seconds = Long.parseLong(header.trim());
            return Math.max(1, Math.min(RETRY_AFTER_MAX_SECONDS, seconds));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
