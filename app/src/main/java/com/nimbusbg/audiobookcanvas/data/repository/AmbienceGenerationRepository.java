package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.network.ElevenSfxRequest;
import com.nimbusbg.audiobookcanvas.data.singletons.OkHttpSingleton;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * BYO-key ElevenLabs ambience generation + per-project dedup cache (Phase D, Task 17).
 *
 * <p>For users who supply their OWN ElevenLabs API key (stored separately in
 * {@code SharedPreferences} under {@code elevenlabs_API_key}), this repository turns a
 * scene's mood into an instrumental/ambience prompt, calls ElevenLabs, writes the
 * returned audio to internal storage, and caches it as a per-project
 * {@link AmbienceAsset} ({@code source = "GENERATED"}). Generation is DEDUPED so each
 * distinct {@code (project, effect_key, intensity_level)} generates at most once per
 * book (~10–20 generations for a whole book).
 *
 * <p><b>Pure / testable core:</b> {@link #buildPrompt} and {@link #shouldGenerate} carry
 * the only non-trivial decisions and have NO Android/IO/network dependency. The HTTP
 * call + file write + DB insert in {@link #generateForAtmosphere} are thin glue (gated by
 * the compile gate; never exercised in unit tests).
 *
 * <p><b>Licensing (load-bearing):</b> BYO-key means the user's account holds the
 * commercial license, so generation is OK. Do NOT route generation to Suno/Udio (no
 * official API + litigation), MusicGen weights (CC-BY-NC), or AIVA (no output
 * ownership). <b>Endpoints/prices/terms below are a mid-2026 snapshot and MUST be
 * re-verified before shipping.</b>
 */
public class AmbienceGenerationRepository
{
    private static final String TAG = "AmbienceGenerationRepo";

    /** BYO-key store — the user's OWN ElevenLabs key (distinct from {@code openai_API_key}). */
    public static final String PREF_ELEVENLABS_API_KEY = "elevenlabs_API_key";

    // ---- ENDPOINTS (RE-VERIFY before shipping — mid-2026 snapshot) -------------
    private static final String ELEVENLABS_BASE = "https://api.elevenlabs.io";
    /** Prompt-driven ambience / SFX (~$0.12/min). */
    public static final String SFX_ENDPOINT = ELEVENLABS_BASE + "/v1/sound-generation";
    /** Prompt-driven instrumental music (~$0.15/min). */
    public static final String MUSIC_COMPOSE_ENDPOINT = ELEVENLABS_BASE + "/v1/music/compose";

    public static final String SOURCE_GENERATED = "GENERATED";

    private final Context appContext;
    private final AmbienceAssetDao ambienceAssetDao;
    private final String apiKey;
    private final Gson gson = new Gson();

    public AmbienceGenerationRepository(Application application)
    {
        this.appContext = application.getApplicationContext();
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(appContext);
        this.apiKey = preferences.getString(PREF_ELEVENLABS_API_KEY, "");
        this.ambienceAssetDao = AudiobookProjectDatabase.getInstance(application).ambienceAssetDao();
    }

    // ==========================================================================
    // Pure, unit-testable core (no Android / IO / network)
    // ==========================================================================

    /**
     * Compose a clear, fully-instrumental ambience prompt from the book's genre and the
     * scene's mood. Pure — null/blank parts are skipped, an instrumental instruction is
     * ALWAYS appended so the bed never carries vocals/speech under narration.
     *
     * @param genre          the book genre (e.g. "fantasy", "sci-fi") — flavors the prompt
     * @param description    a short scene/setting description (optional)
     * @param primaryAtmo    primary atmosphere family (e.g. "tension")
     * @param secondaryAtmo  secondary atmosphere family (optional)
     * @param intensityLevel discrete intensity 1..4
     */
    public static String buildPrompt(String genre, String description, String primaryAtmo,
                                     String secondaryAtmo, int intensityLevel)
    {
        StringBuilder sb = new StringBuilder();

        if (isPresent(genre))
        {
            sb.append(genre.trim()).append(' ');
        }
        sb.append("instrumental ambience bed.");

        StringBuilder atmo = new StringBuilder();
        if (isPresent(primaryAtmo))
        {
            atmo.append(primaryAtmo.trim());
        }
        if (isPresent(secondaryAtmo))
        {
            if (atmo.length() > 0)
            {
                atmo.append(", ");
            }
            atmo.append(secondaryAtmo.trim());
        }
        if (atmo.length() > 0)
        {
            sb.append(" Atmosphere: ").append(atmo).append('.');
        }

        if (isPresent(description))
        {
            sb.append(" Scene: ").append(description.trim()).append('.');
        }

        int level = Math.max(1, intensityLevel);
        sb.append(" Intensity ").append(level).append(" of 4.");

        // ALWAYS present — the instrumental / ambience instruction.
        sb.append(" Background music only, fully instrumental, no vocals, no speech, "
                + "seamless looping ambience.");

        return sb.toString();
    }

    /**
     * Dedup decision: should a fresh ElevenLabs generation be issued for
     * {@code (effectKey, level)}?
     *
     * <p>Returns {@code false} (REUSE, do not regenerate) iff {@code existingAssets} already
     * holds a {@code GENERATED} asset with the same {@code effect_key} and
     * {@code intensity_level}; {@code true} otherwise. Dedup is over GENERATED assets only —
     * a BUNDLED asset with the same key does NOT suppress generation. Callers pass the
     * project's existing assets ({@link AmbienceAssetDao#getForProject(int)}); the
     * effective dedup key is therefore {@code (project_id, effect_key, intensity_level)}.
     */
    public static boolean shouldGenerate(List<AmbienceAsset> existingAssets, String effectKey,
                                         int level)
    {
        return findGenerated(existingAssets, effectKey, level) == null;
    }

    private static AmbienceAsset findGenerated(List<AmbienceAsset> existingAssets,
                                               String effectKey, int level)
    {
        if (existingAssets == null || effectKey == null)
        {
            return null;
        }
        for (AmbienceAsset a : existingAssets)
        {
            if (a == null)
            {
                continue;
            }
            if (SOURCE_GENERATED.equals(a.getSource())
                    && a.getIntensityLevel() == level
                    && effectKey.equals(a.getEffectKey()))
            {
                return a;
            }
        }
        return null;
    }

    private static boolean isPresent(String s)
    {
        return s != null && !s.trim().isEmpty();
    }

    // ==========================================================================
    // Async glue (HTTP + file write + DB insert) — compile-gate only, NOT unit-tested
    // ==========================================================================

    /** True iff the user has supplied an ElevenLabs key (generation is otherwise unavailable). */
    public boolean hasApiKey()
    {
        return apiKey != null && !apiKey.isEmpty();
    }

    /**
     * Background generation job. On the DB write executor: deduplicate against the
     * project's existing assets; if a matching GENERATED asset exists, REUSE it (report its
     * id, no API call). Otherwise call ElevenLabs (BYO-key, {@code xi-api-key} header),
     * write the returned audio to internal storage, and insert a GENERATED
     * {@link AmbienceAsset}. Reports the asset id (or {@code -1} on failure / missing key)
     * via {@code listener}.
     *
     * <p>Latency is ~30–60 s — callers must NEVER block playback on this; fall back to the
     * bundled bed for the atmosphere (Task 13/16) while a generation is in flight or has
     * failed.
     *
     * @param prompt     the instrumental prompt (typically {@link #buildPrompt}'s output)
     * @param durationMs target clip length in milliseconds
     */
    public void generateForAtmosphere(int projectId, String effectKey, int intensityLevel,
                                      String prompt, long durationMs, InsertedItemListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            int resultId = -1;
            try
            {
                List<AmbienceAsset> existing = ambienceAssetDao.getForProject(projectId);
                AmbienceAsset match = findGenerated(existing, effectKey, intensityLevel);
                if (match != null)
                {
                    // Dedup hit: reuse the cached generation, no API call.
                    resultId = match.getId();
                }
                else if (!hasApiKey())
                {
                    Log.w(TAG, "No ElevenLabs key set; cannot generate ambience.");
                }
                else
                {
                    byte[] audio = requestSfx(prompt, durationMs);
                    if (audio != null && audio.length > 0)
                    {
                        File out = generatedFileFor(projectId, effectKey, intensityLevel);
                        try (FileOutputStream fos = new FileOutputStream(out))
                        {
                            fos.write(audio);
                        }
                        String provenance = "elevenlabs:" + SFX_ENDPOINT
                                + " durationMs=" + durationMs + " prompt=" + prompt;
                        AmbienceAsset asset = new AmbienceAsset(
                                projectId, effectKey, "BED", intensityLevel,
                                out.getAbsolutePath(), 0.0, 0.0,
                                SOURCE_GENERATED, "BYO-key (user ElevenLabs account)", provenance);
                        resultId = (int) ambienceAssetDao.insert(asset);
                    }
                }
            }
            catch (IOException e)
            {
                Log.e(TAG, "Ambience generation failed", e);
                resultId = -1;
            }
            if (listener != null)
            {
                listener.onInsert(resultId);
            }
        });
    }

    private File generatedFileFor(int projectId, String effectKey, int intensityLevel)
    {
        String safeKey = effectKey == null ? "x" : effectKey.replaceAll("[^a-zA-Z0-9]+", "_");
        return new File(appContext.getFilesDir(),
                "ambience_gen_" + projectId + "_" + safeKey + "_" + intensityLevel + ".mp3");
    }

    /**
     * Synchronous ElevenLabs SFX/ambience call (already on the executor). Uses the
     * {@code xi-api-key} header (ElevenLabs convention) over the shared OkHttp client.
     */
    private byte[] requestSfx(String prompt, long durationMs) throws IOException
    {
        ElevenSfxRequest body = new ElevenSfxRequest(prompt, durationMs / 1000.0);
        OkHttpClient client = OkHttpSingleton.getInstance(appContext).getGptApiClient();
        Request request = new Request.Builder()
                .url(SFX_ENDPOINT)
                .post(RequestBody.create(gson.toJson(body),
                        MediaType.parse("application/json; charset=utf-8")))
                .addHeader("Content-Type", "application/json")
                .addHeader("xi-api-key", apiKey)
                .build();
        try (Response response = client.newCall(request).execute())
        {
            if (!response.isSuccessful())
            {
                throw new IOException("ElevenLabs SFX HTTP " + response.code());
            }
            ResponseBody respBody = response.body();
            return respBody == null ? null : respBody.bytes();
        }
    }
}
