package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.data.repository.CloudLlmRepository;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.Provider;

import org.junit.Test;

public class LlmProviderPreferencesTest
{
    @Test
    public void unknownOrUnsetProviderIsOpenAi()
    {
        assertEquals(Provider.OPENAI, LlmProviderPreferences.parse(null));
        assertEquals(Provider.OPENAI, LlmProviderPreferences.parse("something"));
        assertEquals(Provider.OPENROUTER, LlmProviderPreferences.parse("openrouter"));
        assertEquals(Provider.GEMINI, LlmProviderPreferences.parse("gemini"));
    }

    /** RFC 7636 appendix B. */
    @Test
    public void pkceChallengeMatchesTheRfcExample()
    {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
        assertEquals(43, Pkce.newVerifier().length());
    }

    @Test
    public void keyCheckVerdicts()
    {
        assertEquals(ApiKeyPreferences.Verdict.VALID, CloudLlmRepository.classify(Provider.OPENROUTER, 200, ""));
        assertEquals(ApiKeyPreferences.Verdict.INVALID, CloudLlmRepository.classify(Provider.OPENROUTER, 401, ""));
        assertEquals(ApiKeyPreferences.Verdict.INVALID,
                CloudLlmRepository.classify(Provider.GEMINI, 400, "{\"reason\":\"API_KEY_INVALID\"}"));
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, CloudLlmRepository.classify(Provider.GEMINI, 400, "other"));
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, CloudLlmRepository.classify(Provider.OPENROUTER, 503, ""));
    }
}
