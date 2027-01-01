package com.nimbusbg.audiobookcanvas.debug;

import android.content.Context;
import android.util.Log;

import com.google.gson.JsonObject;
import com.nimbusbg.audiobookcanvas.data.extraction.JsonSalvage;
import com.nimbusbg.audiobookcanvas.data.extraction.LlmClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.repository.ModelActivity;
import com.nimbusbg.audiobookcanvas.util.BatteryReserve;
import com.nimbusbg.audiobookcanvas.util.CooldownPolicy;
import com.nimbusbg.audiobookcanvas.util.CpuClusters;
import com.nimbusbg.audiobookcanvas.util.PhoneThermal;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LocalModelCheck;
import com.nimbusbg.audiobookcanvas.util.LocalModelFiles;
import com.nimbusbg.audiobookcanvas.util.ModelAddOn;
import com.nimbusbg.kittentts.KittenSupport;
import com.nimbusbg.llamaspike.LlamaSpike;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * DEBUG BUILDS ONLY: the extraction chain on the side-loaded Gemma 4 E4B GGUF through {@code :llamaspike}
 * (the same engine, template, grammar and sampler the phone replay was scored with: thinking off, so the
 * JSON-schema grammar applies from the first token; temperature 0.2; 16K context). CPU cores come from
 * Settings ({@code LlmProviderPreferences.getLocalThreads}, default 4: the phone overheats on 6).
 *
 * <p>The 16K window is the one the lab and the phone replay were scored with, and it is not raised for a
 * large request: the phone reads about 33 prompt tokens a second, so a request near the window costs
 * about eight minutes before the first reply token, and a larger window costs memory on the 8 GB phones
 * that already struggle. Instead the client tells the chain its window ({@code contextTokens}), and the
 * chain keeps the one request that grows with the number of scenes (the sound pass) inside it.</p>
 *
 * <p>Model: the {@code *.gguf} in {@code getExternalFilesDir(null)/llm_models/} (where the LLM spike reads it)
 * that {@link LocalModelFiles#chosen} names: the one picked in Settings, else the app's pruned model, else
 * Google's QAT Q4_0 (the build the PC lab scores; the phone answers like the PC with it, LEDGER row 68; another
 * Q4_0 of the same model answers differently). Loaded on first use (~5 GB of RAM with Google's build) and kept
 * loaded for the following chunks; {@link #release} frees it. The CPU gate
 * ({@code KittenSupport.isDeviceSupported}) must pass before the native library is touched.</p>
 *
 * <p>Add-ons ({@link ModelAddOn}): those of the chosen model are loaded with it (about 30 MB each), and each
 * request runs with the add-on of its pass, or without one. Switching costs nothing.</p>
 */
final class LocalGemmaFactory implements LocalLlm.Factory
{
    private static final String TAG = "LocalGemma";
    private static final int CONTEXT_TOKENS = 16384;
    private static final float TEMPERATURE = 0.2f;

    private LlamaSpike llm;
    /**
     * What {@link #isLoaded} answers, without this factory's lock: a generation step holds that lock
     * for minutes, and the sound generator asks from another thread. True from a finished load until
     * {@link #release}, and it STAYS true across the reload inside {@link #open}.
     */
    private volatile boolean resident;
    private File loaded;
    /** {@code loaded}'s modification time at its load: a file replaced under the same name is loaded again. */
    private long loadedStamp;
    /** The loaded model's add-ons: pass → file, in the order the engine knows them. */
    private Map<String, File> loadedAddOns;
    /** What {@link #addOnsState} said at the load. */
    private String loadedAddOnsState;
    private int loadedThreads;
    /** When the last generation ended (elapsedRealtime), for the cool-down; 0 = none yet. */
    private long lastGenerationEnd;
    /** Set by {@link #cancel}: a cool-down pause ends at once; cleared by the next {@link #open}. */
    private volatile boolean cancelled;
    private long loadedMask;
    private static Long slowestCluster;

    /** The slowest core cluster of this phone (0 = cores all alike), read once. */
    static synchronized long slowestCluster()
    {
        if (slowestCluster == null) { slowestCluster = CpuClusters.slowestMaskOfThisDevice(); }
        return slowestCluster;
    }

    private static Boolean cpuFeatures;

    /** The facts behind {@link LocalModelCheck}: arm64, dotprod + i8mm (/proc/cpuinfo), total RAM, model file. */
    @Override
    public LocalModelCheck.Result check(Context ctx)
    {
        boolean arm64 = java.util.Arrays.asList(android.os.Build.SUPPORTED_ABIS).contains("arm64-v8a");
        synchronized (LocalGemmaFactory.class)
        {
            if (cpuFeatures == null)
            {
                String info;
                try
                {
                    info = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("/proc/cpuinfo")),
                            java.nio.charset.StandardCharsets.UTF_8);
                }
                catch (IOException | RuntimeException e)
                {
                    info = "";
                }
                cpuFeatures = KittenSupport.cpuSupports(info);
            }
        }
        android.app.ActivityManager am = (android.app.ActivityManager) ctx.getApplicationContext()
                .getSystemService(Context.ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        if (am != null) { am.getMemoryInfo(mi); }
        return LocalModelCheck.assess(arm64, cpuFeatures, mi.totalMem, LocalModelFiles.chosen(ctx) != null);
    }

    @Override
    public boolean isAvailable(Context ctx)
    {
        LocalModelCheck.Verdict v = check(ctx).verdict;
        // The engine's own native-load gate must agree (it refuses to load on unsupported CPUs).
        return (v == LocalModelCheck.Verdict.OK || v == LocalModelCheck.Verdict.STRUGGLES)
                && KittenSupport.isDeviceSupported(ctx);
    }

    @Override
    public String describe(Context ctx)
    {
        if (!KittenSupport.isDeviceSupported(ctx)) { return "this phone's CPU is not supported"; }
        File f = LocalModelFiles.chosen(ctx);
        return f == null ? "no model file on this phone yet" : f.getName();
    }

    @Override
    public synchronized LlmClient open(Context ctx) throws IOException
    {
        File f = LocalModelFiles.chosen(ctx);
        if (f == null || !KittenSupport.isDeviceSupported(ctx)) { throw new IOException(describe(ctx)); }
        // Cores from Settings (cooler vs faster); a changed value reloads the model (~5 s) on the next chunk.
        int threads = LlmProviderPreferences.getLocalThreads(ctx);
        // Efficiency cores (Settings, default on): pin this thread, and so every worker thread the engine
        // spawns from it, to the slowest cluster; never more threads than that cluster has cores.
        final long mask = LlmProviderPreferences.useEfficiencyCores(ctx) ? slowestCluster() : 0;
        if (mask != 0) { threads = Math.min(threads, Long.bitCount(mask)); }
        LlamaSpike.pinCurrentThread(mask);
        final long stamp = f.lastModified();
        final Map<String, File> addOns = LocalModelFiles.addOns(ctx, f);
        final String addOnsState = addOnsState(addOns);
        if (llm == null || !f.equals(loaded) || stamp != loadedStamp || threads != loadedThreads || mask != loadedMask
                || !addOnsState.equals(loadedAddOnsState))
        {
            // Not release(): isLoaded() must not say "gone" in the middle of a reload.
            lastGenerationEnd = 0;   // a fresh load starts without a pause
            closeModel();
            long t0 = System.currentTimeMillis();
            try
            {
                llm = LlamaSpike.load(f, CONTEXT_TOKENS, threads, threads, new ArrayList<>(addOns.values()));
            }
            catch (RuntimeException e)
            {
                throw new IOException("could not load " + f.getName() + ": " + e.getMessage(), e);
            }
            finally
            {
                resident = llm != null;   // false after a failed load, whatever it threw
            }
            loaded = f;
            loadedStamp = stamp;
            loadedAddOns = addOns;
            loadedAddOnsState = addOnsState;
            loadedThreads = threads;
            loadedMask = mask;
            Log.i(TAG, "loaded " + f.getName() + " in " + (System.currentTimeMillis() - t0) + " ms, " + threads
                    + " threads, cpus " + (mask == 0 ? "any" : CpuClusters.describe(mask)) + ", add-ons " + addOns);
        }
        cancelled = false;
        final Context app = ctx.getApplicationContext();
        final LlamaSpike engine = llm;
        final List<String> addOnPasses = new ArrayList<>(loadedAddOns.keySet());
        return new LlmClient()
        {
            /** The chain plans its requests against this window ({@code ChainBudget}). */
            @Override
            public int contextTokens()
            {
                return CONTEXT_TOKENS;
            }

            /** The chain takes the on-device options of its timing pass. */
            @Override
            public boolean onDevice()
            {
                return true;
            }

            @Override
            public JsonObject call(String name, String system, String user, JsonObject schema, int seed, int maxTokens)
                    throws IOException
            {
                long t0 = System.currentTimeMillis();
                int addOn = addOnPasses.indexOf(name);   // -1 = this pass has none
                LlamaSpike.Result r;
                synchronized (LocalGemmaFactory.this)
                {
                    // Battery reserve (Settings): below it and not charging, stop before this step.
                    String low = BatteryReserve.blockReason(app);
                    if (low != null) { throw new IOException(BatteryReserve.ERROR_PREFIX + low); }
                    coolDown(app);
                    LlamaSpike.pinCurrentThread(mask);   // the calling thread may also run cloud calls; re-pin
                    if (!engine.useAddOn(addOn))
                    {
                        Log.e(TAG, name + ": its add-on did not load, the model answers without it");
                        addOn = -1;
                    }
                    final long genStart[] = {0};
                    r = engine.generate(new String[]{"system", "user"}, new String[]{system, user}, schema.toString(),
                            false, maxTokens, TEMPERATURE, seed, (promptDone, promptTotal, generated, piece) ->
                            {
                                // Live status for the import / preparing screens (ModelActivity throttles posts).
                                if (generated == 0)
                                {
                                    ModelActivity.reading(promptDone, promptTotal);
                                }
                                else
                                {
                                    long now = System.currentTimeMillis();
                                    if (genStart[0] == 0) { genStart[0] = now; }
                                    double secs = Math.max(0.001, (now - genStart[0]) / 1000.0);
                                    ModelActivity.writing(generated, generated > 1 ? (generated - 1) / secs : 0);
                                }
                                return true;
                            });
                }
                lastGenerationEnd = android.os.SystemClock.elapsedRealtime();
                Log.i(TAG, String.format(Locale.US, "%s%s: %d prompt tok (%.1f/s), %d gen tok (%.1f/s), stop=%s, %d s",
                        name, addOn < 0 ? "" : " (add-on)", r.promptTokens, r.promptTokensPerSec(), r.genTokens, r.genTokensPerSec(), r.stop,
                        (System.currentTimeMillis() - t0) / 1000));
                if ("cancelled".equals(r.stop)) { throw new IOException("cancelled"); }
                if ("context_full".equals(r.stop))
                {
                    // The chain keeps its sound request inside the window; any other request that ends here
                    // was larger than the window allows (a chunk size far above the default).
                    Log.w(TAG, name + ": the reply was cut, the " + CONTEXT_TOKENS + "-token context is full ("
                            + r.promptTokens + " prompt + " + r.genTokens + " reply tokens)");
                }
                // A cut reply (length / context_full) keeps its complete members; the decoders default the rest.
                JsonObject data = JsonSalvage.parseObject(r.content);
                return data;
            }
        };
    }

    /** Names and times of the add-on files: a new, replaced or removed one loads the model again. */
    private static String addOnsState(Map<String, File> addOns)
    {
        StringBuilder state = new StringBuilder();
        for (File f : addOns.values()) { state.append(f.getName()).append('@').append(f.lastModified()).append('\n'); }
        return state.toString();
    }

    /**
     * Cool-down before a request (Settings -> "Let the phone cool down between steps", {@link CooldownPolicy}):
     * a fixed rest since the previous generation ended, or waiting while the phone is warm (thermal status
     * LIGHT or worse), or above X C battery until it has dropped Y C. The first request after a load never
     * waits; Stop ends the pause at once.
     */
    private void coolDown(Context ctx) throws IOException
    {
        CooldownPolicy.Settings set = CooldownPolicy.read(ctx);
        if (!set.enabled || lastGenerationEnd == 0) { return; }
        long start = android.os.SystemClock.elapsedRealtime();
        double tempAtStart = PhoneThermal.batteryCelsius(ctx);
        boolean waited = false;
        while (true)
        {
            if (cancelled) { throw new IOException("cancelled"); }
            long now = android.os.SystemClock.elapsedRealtime();
            double temp = set.mode == CooldownPolicy.Mode.TEMPERATURE ? PhoneThermal.batteryCelsius(ctx) : Double.NaN;
            int status = set.mode == CooldownPolicy.Mode.WARM ? PhoneThermal.status(ctx) : 0;
            if (!CooldownPolicy.keepWaiting(set, now, lastGenerationEnd, start, status, temp, tempAtStart)) { break; }
            int seconds = set.mode == CooldownPolicy.Mode.FIXED
                    ? (int) ((lastGenerationEnd + set.seconds * 1000L - now + 999) / 1000)
                    : (int) ((now - start) / 1000);
            ModelActivity.cooling(set.mode.ordinal(), seconds, temp, tempAtStart - set.dropC);
            waited = true;
            try
            {
                Thread.sleep(1000);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new IOException("cancelled", e);
            }
        }
        if (waited)
        {
            Log.i(TAG, "cooled down for " + (android.os.SystemClock.elapsedRealtime() - start) / 1000 + " s ("
                    + set.mode + ", battery " + PhoneThermal.batteryCelsius(ctx) + " C, thermal status "
                    + PhoneThermal.status(ctx) + ")");
        }
    }

    @Override
    public void cancel()
    {
        cancelled = true;
        LlamaSpike.cancel();   // not synchronized: generate() holds the lock while it runs
    }

    /** Lock-free on purpose: see {@link #resident}. */
    @Override
    public boolean isLoaded()
    {
        return resident;
    }

    @Override
    public String displayName()
    {
        return "On-device Gemma";
    }

    @Override
    public synchronized void release()
    {
        lastGenerationEnd = 0;   // a fresh load starts without a pause
        closeModel();
        resident = false;
    }

    /** Frees the native model. Callers hold this factory's lock and decide what {@link #isLoaded} says. */
    private void closeModel()
    {
        if (llm != null)
        {
            llm.close();
            llm = null;
            loaded = null;
        }
    }
}
