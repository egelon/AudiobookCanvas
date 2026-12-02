package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.util.PremiumKeys;

import org.junit.Test;

/** The failure table: what a provider's answer means for the scene and for automatic generation. */
public class PremiumFailureTest {

    private static final PremiumKeys.Provider EL = PremiumKeys.Provider.ELEVENLABS;
    private static final PremiumKeys.Provider SNX = PremiumKeys.Provider.SONIOX;

    private static String status(String s) {
        return "{\"detail\":{\"status\":\"" + s + "\",\"message\":\"m\"}}";
    }

    @Test
    public void classify_elevenLabs401QuotaExceeded_isOutOfCredits() {
        PremiumFailure f = PremiumFailure.classify(EL, 401, status("quota_exceeded"), null);
        assertEquals(PremiumFailure.Kind.OUT_OF_CREDITS, f.kind);
        assertEquals(401, f.httpCode);
        assertEquals(EL, f.provider);
    }

    @Test
    public void classify_elevenLabs401MissingPermissions_isMissingPermission() {
        assertEquals(PremiumFailure.Kind.MISSING_PERMISSION,
                PremiumFailure.classify(EL, 401, status("missing_permissions"), null).kind);
        assertEquals(PremiumFailure.Kind.MISSING_PERMISSION,
                PremiumFailure.classify(EL, 403, status("missing_permissions"), null).kind);
        assertEquals(PremiumFailure.Kind.MISSING_PERMISSION,
                PremiumFailure.classify(EL, 403, status("insufficient_permissions"), null).kind);
    }

    @Test
    public void classify_invalidApiKeyStatus_isKeyRejected_whateverTheCode() {
        assertEquals(PremiumFailure.Kind.KEY_REJECTED,
                PremiumFailure.classify(EL, 401, status("invalid_api_key"), null).kind);
        assertEquals(PremiumFailure.Kind.KEY_REJECTED,
                PremiumFailure.classify(EL, 400, status("invalid_api_key"), null).kind);
    }

    @Test
    public void classify_bodyStatusWinsOverRetryableCode() {
        assertEquals(PremiumFailure.Kind.OUT_OF_CREDITS,
                PremiumFailure.classify(EL, 429, status("quota_exceeded"), "5").kind);
    }

    @Test
    public void classify_nonJsonBody_fallsBackToCode() {
        assertEquals(PremiumFailure.Kind.KEY_REJECTED,
                PremiumFailure.classify(EL, 401, "<html>nope</html>", null).kind);
        assertEquals(PremiumFailure.Kind.ONE_OFF,
                PremiumFailure.classify(EL, 400, "not json", null).kind);
        assertEquals(PremiumFailure.Kind.KEY_REJECTED,
                PremiumFailure.classify(EL, 401, null, null).kind);
    }

    @Test
    public void classify_detailThatIsNotAnObject_fallsBackToCode() {
        // A 422 validation error carries detail as an array; a string detail is also seen.
        assertEquals(PremiumFailure.Kind.ONE_OFF,
                PremiumFailure.classify(EL, 422, "{\"detail\":[{\"loc\":[\"body\"],\"msg\":\"x\"}]}", null).kind);
        assertEquals(PremiumFailure.Kind.KEY_REJECTED,
                PremiumFailure.classify(EL, 401, "{\"detail\":\"Invalid key\"}", null).kind);
    }

    @Test
    public void classify_soniox402_isOutOfCredits() {
        assertEquals(PremiumFailure.Kind.OUT_OF_CREDITS,
                PremiumFailure.classify(SNX, 402, "{\"error\":\"payment\"}", null).kind);
    }

    @Test
    public void classify_401And403_areKeyRejected() {
        assertEquals(PremiumFailure.Kind.KEY_REJECTED, PremiumFailure.classify(SNX, 401, "", null).kind);
        assertEquals(PremiumFailure.Kind.KEY_REJECTED, PremiumFailure.classify(SNX, 403, "", null).kind);
    }

    @Test
    public void classify_retryableCodes() {
        assertEquals(PremiumFailure.Kind.RETRYABLE, PremiumFailure.classify(SNX, 408, "", null).kind);
        assertEquals(PremiumFailure.Kind.RETRYABLE, PremiumFailure.classify(SNX, 429, "", null).kind);
        assertEquals(PremiumFailure.Kind.RETRYABLE, PremiumFailure.classify(SNX, 500, "", null).kind);
        assertEquals(PremiumFailure.Kind.RETRYABLE, PremiumFailure.classify(SNX, 503, "", null).kind);
    }

    @Test
    public void classify_429_retryAfterClamped() {
        assertEquals(60, PremiumFailure.classify(EL, 429, "", "120").retryAfterSeconds);
        assertEquals(7, PremiumFailure.classify(EL, 429, "", "7").retryAfterSeconds);
        assertEquals(1, PremiumFailure.classify(EL, 429, "", "0").retryAfterSeconds);
        assertEquals(7, PremiumFailure.classify(EL, 429, "", " 7 ").retryAfterSeconds);
    }

    @Test
    public void classify_retryAfterMissingOrNotNumeric_isZero() {
        assertEquals(0, PremiumFailure.classify(EL, 503, "", null).retryAfterSeconds);
        assertEquals(0, PremiumFailure.classify(EL, 503, "", "Wed, 21 Oct 2026 07:28:00 GMT").retryAfterSeconds);
    }

    @Test
    public void classify_422_isOneOff() {
        PremiumFailure f = PremiumFailure.classify(EL, 422, "{}", null);
        assertEquals(PremiumFailure.Kind.ONE_OFF, f.kind);
        assertEquals(0, f.retryAfterSeconds);
    }

    @Test
    public void network_isRetryableWithCodeZero() {
        PremiumFailure f = PremiumFailure.network(SNX);
        assertEquals(PremiumFailure.Kind.RETRYABLE, f.kind);
        assertEquals(0, f.httpCode);
        assertEquals(SNX, f.provider);
    }

    @Test
    public void accountLevel_onlyFirstFourKinds() {
        for (PremiumFailure.Kind k : PremiumFailure.Kind.values()) {
            boolean expected = k == PremiumFailure.Kind.KEY_MISSING
                    || k == PremiumFailure.Kind.KEY_REJECTED
                    || k == PremiumFailure.Kind.OUT_OF_CREDITS
                    || k == PremiumFailure.Kind.MISSING_PERMISSION;
            assertEquals(k.name(), expected, new PremiumFailure(SNX, k, 0, 0).isAccountLevel());
        }
        assertTrue(PremiumFailure.keyMissing(EL).isAccountLevel());
        assertFalse(PremiumFailure.network(EL).isAccountLevel());
        assertFalse(PremiumFailure.classify(EL, 422, "", null).isAccountLevel());
    }
}
