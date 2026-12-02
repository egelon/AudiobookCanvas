package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.repository.PremiumFailure;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.HashSet;
import java.util.Set;

/** The words a premium failure is shown with ({@link PremiumFailureText}), from the real strings. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PremiumFailureTextTest
{
    private final Context ctx = ApplicationProvider.getApplicationContext();

    @Test
    public void everyKind_hasWords()
    {
        for (PremiumFailure.Kind kind : PremiumFailure.Kind.values())
        {
            for (PremiumKeys.Provider provider : PremiumKeys.Provider.values())
            {
                PremiumFailure f = new PremiumFailure(provider, kind, 500, 0);
                String reason = PremiumFailureText.reason(ctx, f);
                assertFalse(kind + " has no words", reason.trim().isEmpty());
                assertEquals(PremiumKeys.displayName(ctx, provider) + ": " + reason,
                        PremiumFailureText.sceneError(ctx, f));
            }
        }
    }

    @Test
    public void accountLevelKinds_eachHaveTheirOwnWords()
    {
        Set<String> seen = new HashSet<>();
        for (PremiumFailure.Kind kind : PremiumFailure.Kind.values())
        {
            PremiumFailure f = new PremiumFailure(PremiumKeys.Provider.ELEVENLABS, kind, 401, 0);
            if (f.isAccountLevel())
            {
                assertTrue(kind + " shares its words", seen.add(PremiumFailureText.reason(ctx, f)));
            }
        }
    }

    @Test
    public void sceneError_namesTheProviderAndTheReason()
    {
        assertEquals("ElevenLabs: key rejected", PremiumFailureText.sceneError(ctx,
                new PremiumFailure(PremiumKeys.Provider.ELEVENLABS, PremiumFailure.Kind.KEY_REJECTED, 401, 0)));
        assertEquals("Soniox: out of credits", PremiumFailureText.sceneError(ctx,
                new PremiumFailure(PremiumKeys.Provider.SONIOX, PremiumFailure.Kind.OUT_OF_CREDITS, 402, 0)));
        assertEquals("ElevenLabs: no validated key", PremiumFailureText.sceneError(ctx,
                PremiumFailure.keyMissing(PremiumKeys.Provider.ELEVENLABS)));
    }

    @Test
    public void serverFailure_carriesTheHttpCode_andNoAnswerSaysSo()
    {
        String withCode = PremiumFailureText.reason(ctx,
                new PremiumFailure(PremiumKeys.Provider.SONIOX, PremiumFailure.Kind.RETRYABLE, 503, 0));
        assertTrue(withCode, withCode.contains("503"));
        String noAnswer = PremiumFailureText.reason(ctx, PremiumFailure.network(PremiumKeys.Provider.SONIOX));
        assertFalse("no answer is never \"HTTP 0\": " + noAnswer, noAnswer.contains("HTTP 0"));
        assertNotEquals(withCode, noAnswer);
        String oneOffNoCode = PremiumFailureText.reason(ctx, PremiumFailure.oneOff(PremiumKeys.Provider.SONIOX, 0));
        assertFalse(oneOffNoCode, oneOffNoCode.contains("HTTP 0"));
    }
}
