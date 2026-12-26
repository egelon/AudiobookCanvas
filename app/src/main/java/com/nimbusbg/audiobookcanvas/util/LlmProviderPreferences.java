package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;

/**
 * Which model analyses the book text (Settings &rarr; Book analysis), and the keys of the cloud providers.
 *
 * <ul>
 * <li>{@link Provider#OPENAI}: gpt-6.2-sol, one request per chunk, the user's OpenAI key (the original path).</li>
 * <li>{@link Provider#OPENROUTER}: Nemotron on OpenRouter's free tier, the multi-pass chain; the user's
 *     OWN OpenRouter key, got by "Connect OpenRouter" (OAuth PKCE) or pasted.</li>
 * <li>{@link Provider#GEMINI}: Gemini Flash-Lite, the multi-pass chain; the user's OWN AI Studio key.</li>
 * <li>{@link Provider#LOCAL}: the multi-pass chain on an on-device model (Gemma 4 E4B), private and free but
 *     slow; exists only when a build registers an engine ({@link LocalLlm}: debug builds).</li>
 * </ul>
 *
 * <p>No key ships in the app. Like the OpenAI key, a cloud key counts only once it has passed a check, stored
 * as the SHA-256 of the key that passed (editing the key re-locks). The pending PKCE verifier lives here
 * too, so a configuration change (fold / unfold) or process death between "Connect" and the callback does
 * not lose the sign-in.</p>
 */
public final class LlmProviderPreferences
{
    public enum Provider { OPENAI, OPENROUTER, GEMINI, LOCAL }

    public static final String KEY_PROVIDER = "llm_provider";
    public static final String VALUE_OPENAI = "openai";
    public static final String VALUE_OPENROUTER = "openrouter";
    public static final String VALUE_GEMINI = "gemini";
    /** On-device model: offered only when a build registers one ({@link LocalLlm}; debug builds). */
    public static final String VALUE_LOCAL = "local";

    public static final String KEY_OPENROUTER_KEY = "openrouter_API_key";
    public static final String KEY_GEMINI_KEY = "gemini_API_key";
    private static final String VALIDATED_SUFFIX = "_validated_hash";

    /** CPU cores the on-device model uses (prompt reading AND generation): fewer = cooler, slower. */
    public static final String KEY_LOCAL_THREADS = "local_llm_threads";
    public static final int DEFAULT_LOCAL_THREADS = 4;
    /** Keep the on-device model on the slowest (efficiency) core cluster ({@link CpuClusters}); default on. */
    public static final String KEY_LOCAL_EFFICIENCY_CORES = "local_llm_efficiency_cores";
    /** File name of the on-device model picked in Settings; unset = {@link LocalModelFiles} decides. */
    private static final String KEY_LOCAL_MODEL = "local_llm_model";

    private static final String KEY_PKCE_VERIFIER = "openrouter_pkce_verifier";
    private static final String KEY_PKCE_STATE = "openrouter_pkce_state";

    private LlmProviderPreferences() { }

    /** Pure: the stored list value -> provider (unknown / unset = OpenAI, the original behaviour). */
    public static Provider parse(String value)
    {
        if (VALUE_OPENROUTER.equals(value)) { return Provider.OPENROUTER; }
        if (VALUE_GEMINI.equals(value)) { return Provider.GEMINI; }
        if (VALUE_LOCAL.equals(value)) { return Provider.LOCAL; }
        return Provider.OPENAI;
    }

    private static SharedPreferences prefs(Context ctx)
    {
        return PreferenceManager.getDefaultSharedPreferences(ctx);
    }

    public static Provider getProvider(Context ctx)
    {
        return parse(prefs(ctx).getString(KEY_PROVIDER, VALUE_OPENAI));
    }

    /** True when the chunk extraction runs the multi-pass chain (every provider but OpenAI). */
    public static boolean usesChain(Context ctx)
    {
        return getProvider(ctx) != Provider.OPENAI;
    }

    /** The preference key holding a cloud provider's key (null for OpenAI, which has its own). */
    public static String keyPreference(Provider p)
    {
        switch (p)
        {
            case OPENROUTER: return KEY_OPENROUTER_KEY;
            case GEMINI: return KEY_GEMINI_KEY;
            default: return null;
        }
    }

    public static String getKey(Context ctx, Provider p)
    {
        if (p == Provider.OPENAI) { return ApiKeyPreferences.getApiKey(ctx); }
        if (keyPreference(p) == null) { return ""; }   // the on-device model has no key
        return SecureKeyStore.get(ctx).read(keyPreference(p));
    }

    public static void setKey(Context ctx, Provider p, String key)
    {
        SecureKeyStore.get(ctx).write(keyPreference(p), key);
    }

    public static boolean isKeyValidated(Context ctx, Provider p, String key)
    {
        if (p == Provider.OPENAI) { return ApiKeyPreferences.isKeyValidated(ctx, key); }
        return ApiKeyPreferences.isValidated(key, prefs(ctx).getString(keyPreference(p) + VALIDATED_SUFFIX, null));
    }

    public static void markValidated(Context ctx, Provider p, String key)
    {
        if (p == Provider.OPENAI) { ApiKeyPreferences.markValidated(ctx, key); return; }
        prefs(ctx).edit().putString(keyPreference(p) + VALIDATED_SUFFIX, ApiKeyPreferences.hashKey(key)).apply();
    }

    public static void clearValidation(Context ctx, Provider p)
    {
        if (p == Provider.OPENAI) { ApiKeyPreferences.clearValidation(ctx); return; }
        prefs(ctx).edit().remove(keyPreference(p) + VALIDATED_SUFFIX).apply();
    }

    /** Gate for project creation: the SELECTED provider's current key has passed its check. */
    public static boolean isReady(Context ctx)
    {
        Provider p = getProvider(ctx);
        if (p == Provider.LOCAL)
        {
            LocalLlm.Factory f = LocalLlm.get();
            return f != null && f.isAvailable(ctx);
        }
        return isKeyValidated(ctx, p, getKey(ctx, p));
    }

    /** Whether any key is entered for the selected provider (validated or not). */
    public static boolean hasKey(Context ctx)
    {
        Provider p = getProvider(ctx);
        if (p == Provider.LOCAL) { return isReady(ctx); }
        return !getKey(ctx, p).isEmpty();
    }

    /** Pure: the stored list value -> core count (1..8; anything else = the default). */
    public static int parseThreads(String value)
    {
        try
        {
            int n = Integer.parseInt(value == null ? "" : value.trim());
            return n >= 1 && n <= 8 ? n : DEFAULT_LOCAL_THREADS;
        }
        catch (NumberFormatException e)
        {
            return DEFAULT_LOCAL_THREADS;
        }
    }

    /** Cores for the on-device model (Settings -> Book analysis -> On-device model speed). */
    public static int getLocalThreads(Context ctx)
    {
        return parseThreads(prefs(ctx).getString(KEY_LOCAL_THREADS, String.valueOf(DEFAULT_LOCAL_THREADS)));
    }

    public static boolean useEfficiencyCores(Context ctx)
    {
        return prefs(ctx).getBoolean(KEY_LOCAL_EFFICIENCY_CORES, true);
    }

    /** The picked model's file name, or null. The file may be gone: ask {@link LocalModelFiles#chosen}. */
    public static String getLocalModel(Context ctx)
    {
        return prefs(ctx).getString(KEY_LOCAL_MODEL, null);
    }

    public static void setLocalModel(Context ctx, String fileName)
    {
        prefs(ctx).edit().putString(KEY_LOCAL_MODEL, fileName).apply();
    }

    // ---------------------------------------------------------------- pending OpenRouter sign-in

    public static void savePkce(Context ctx, String verifier, String state)
    {
        prefs(ctx).edit().putString(KEY_PKCE_VERIFIER, verifier).putString(KEY_PKCE_STATE, state).apply();
    }

    public static String pkceVerifier(Context ctx)
    {
        return prefs(ctx).getString(KEY_PKCE_VERIFIER, null);
    }

    public static String pkceState(Context ctx)
    {
        return prefs(ctx).getString(KEY_PKCE_STATE, null);
    }

    public static void clearPkce(Context ctx)
    {
        prefs(ctx).edit().remove(KEY_PKCE_VERIFIER).remove(KEY_PKCE_STATE).apply();
    }
}
