package com.nimbusbg.audiobookcanvas.util;

import android.net.Uri;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * OAuth PKCE (RFC 7636, S256) for "Connect OpenRouter": the app sends the user to OpenRouter's /auth page
 * with a code challenge, OpenRouter redirects back to {@link #CALLBACK} with a one-time code, and only the
 * holder of the verifier can exchange that code for the user's own key. Pure except {@link #authUrl}.
 */
public final class Pkce
{
    /** Registered in the manifest on MainActivity. */
    public static final String CALLBACK = "audiobookcanvas://openrouter-auth";
    public static final String AUTH_URL = "https://openrouter.ai/auth";
    public static final String EXCHANGE_URL = "https://openrouter.ai/api/v1/auth/keys";

    private static final SecureRandom RANDOM = new SecureRandom();

    private Pkce() { }

    /** 32 random bytes, base64url without padding (43 characters). */
    public static String newVerifier()
    {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** base64url(SHA-256(verifier)) without padding. */
    public static String challenge(String verifier)
    {
        try
        {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    /** True when {@code uri} is our OpenRouter callback. */
    public static boolean isCallback(Uri uri)
    {
        return uri != null && "audiobookcanvas".equals(uri.getScheme()) && "openrouter-auth".equals(uri.getHost());
    }

    public static Uri authUrl(String verifier, String state)
    {
        return Uri.parse(AUTH_URL).buildUpon()
                .appendQueryParameter("callback_url", CALLBACK)
                .appendQueryParameter("code_challenge", challenge(verifier))
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("state", state)
                .appendQueryParameter("key_label", "Audiobook Canvas")
                .build();
    }
}
