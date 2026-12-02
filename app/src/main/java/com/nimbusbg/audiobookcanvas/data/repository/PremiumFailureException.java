package com.nimbusbg.audiobookcanvas.data.repository;

/**
 * A premium provider call failed in a way the caller must not paper over: the scene is not baked
 * and the failure is stored and, when account-level, pauses the provider (the scene job's
 * {@code onPremiumFailure}). Thrown by the synchronous premium calls ({@link ElevenLabsSoundRepository}).
 *
 * <p>The message names the provider, the kind and the HTTP code only: never a key, a body or a URL.</p>
 */
public class PremiumFailureException extends Exception {

    /** What failed, classified ({@link PremiumFailure#classify}); never null. */
    public final PremiumFailure failure;

    public PremiumFailureException(PremiumFailure failure) {
        super(failure.provider + " " + failure.kind + " (HTTP " + failure.httpCode + ")");
        this.failure = failure;
    }

    public PremiumFailure getFailure() {
        return failure;
    }
}
