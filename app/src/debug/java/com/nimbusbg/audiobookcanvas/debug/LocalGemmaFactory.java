package com.nimbusbg.audiobookcanvas.debug;

import android.content.Context;
import android.util.Log;

import com.google.gson.JsonObject;
import com.nimbusbg.audiobookcanvas.data.extraction.JsonSalvage;
import com.nimbusbg.audiobookcanvas.data.extraction.LlmClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.repository.ModelActivity;
import com.nimbusbg.audiobookcanvas.util.BatteryReserve;
import com.nimbusbg.audiobookcanvas.util.ChipTrial;
import com.nimbusbg.audiobookcanvas.util.CooldownPolicy;
import com.nimbusbg.audiobookcanvas.util.CpuClusters;
import com.nimbusbg.audiobookcanvas.util.PhoneThermal;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LocalChip;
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
 *
 * <p>AI chip ({@link LocalChip}): with the switch on, in a build whose engine carries the chip code, the whole
 * model runs on the phone's Hexagon chip. Before the first time, {@link ChipTrial} compares its answers with the
 * processor's. Whatever goes wrong with the chip (none there, no memory, other answers, a failed request, a fault
 * that closed the app) is stored as a refusal and the processor does the work: a failed request is asked again
 * there, so the chunk does not notice.</p>
 */
final class LocalGemmaFactory implements LocalLlm.Factory
{
    private static final String TAG = "LocalGemma";
    private static final int CONTEXT_TOKENS = 16384;
    private static final float TEMPERATURE = 0.2f;

    private LlamaSpike llm;
    /** The model is on the AI chip (or on its way there or back), not on the processor; see {@link #moveToChip}. */
    private volatile boolean onChip;
    private Context app;
    /** What a verdict about the chip holds for ({@link LocalChip#version}): the loaded model with its add-ons. */
    private String loadedVersion;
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
        cancelled = false;
        app = ctx.getApplicationContext();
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
        final String version = LocalChip.version(ctx, f, addOnsState);
        final LocalChip.Refusal end = LocalChip.endOnChip(ctx);
        if (end != null)
        {
            Log.e(TAG, "the app was closed while the model was on the AI chip (" + end + "): using the processor");
            LocalChip.refuse(ctx, version, end);
        }
        final boolean chip = hasChip() && LocalChip.mayUse(ctx, version);
        if (llm == null || !f.equals(loaded) || stamp != loadedStamp || threads != loadedThreads || mask != loadedMask
                || !addOnsState.equals(loadedAddOnsState) || chip != onChip)
        {
            // Not release(): isLoaded() must not say "gone" in the middle of a reload.
            lastGenerationEnd = 0;   // a fresh load starts without a pause
            closeModel();
            long t0 = System.currentTimeMillis();
            try
            {
                if (!chip || !loadOnChip(f, new ArrayList<>(addOns.values()), threads, version))
                {
                    llm = LlamaSpike.load(f, CONTEXT_TOKENS, threads, threads, new ArrayList<>(addOns.values()));
                }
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
            loadedVersion = version;
            loadedThreads = threads;
            loadedMask = mask;
            Log.i(TAG, "loaded " + f.getName() + " in " + (System.currentTimeMillis() - t0) + " ms on the "
                    + (onChip ? "AI chip, " : "processor, ") + threads + " threads, cpus "
                    + (mask == 0 ? "any" : CpuClusters.describe(mask)) + ", add-ons " + addOns);
        }
        final List<String> addOnPasses = new ArrayList<>(loadedAddOns.keySet());
        return new LlmClient()
        {
            /** This passage so far: the model's own work, and where it was done. */
            private long workMillis;
            private boolean usedChip;
            private boolean usedProcessor;

            @Override
            public void passageDone()
            {
                Log.i(TAG, "passage analysed: " + workMillis / 1000 + " s of work"
                        + (usedChip ? " on the AI chip" : "") + (usedProcessor ? " on the processor" : ""));
                // A passage that changed places half way says nothing about either.
                if (usedChip != usedProcessor) { LocalChip.passageDone(app, usedChip, workMillis); }
            }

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
                String where;
                synchronized (LocalGemmaFactory.this)
                {
                    // Battery reserve (Settings): below it and not charging, stop before this step.
                    String low = BatteryReserve.blockReason(app);
                    if (low != null) { throw new IOException(BatteryReserve.ERROR_PREFIX + low); }
                    coolDown(app);
                    LlamaSpike.pinCurrentThread(mask);   // the calling thread may also run cloud calls; re-pin
                    final Question q = new Question(name, system, user, schema.toString(), seed, maxTokens, addOn);
                    final long began = android.os.SystemClock.elapsedRealtime();
                    r = answer(q);
                    workMillis += android.os.SystemClock.elapsedRealtime() - began;
                    usedChip |= onChip;
                    usedProcessor |= !onChip;
                    where = onChip ? "chip" : "processor";
                }
                lastGenerationEnd = android.os.SystemClock.elapsedRealtime();
                Log.i(TAG, String.format(Locale.US, "%s%s, %s: %d prompt tok (%.1f/s), %d gen tok (%.1f/s), stop=%s, %d s",
                        name, addOn < 0 ? "" : " (add-on)", where, r.promptTokens, r.promptTokensPerSec(), r.genTokens, r.genTokensPerSec(), r.stop,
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

    /** One request to the model. */
    private static final class Question
    {
        final String name, system, user, schema;
        final int seed, maxTokens, addOn;

        Question(String name, String system, String user, String schema, int seed, int maxTokens, int addOn)
        {
            this.name = name;
            this.system = system;
            this.user = user;
            this.schema = schema;
            this.seed = seed;
            this.maxTokens = maxTokens;
            this.addOn = addOn;
        }
    }

    /**
     * Asks the loaded model. A request that fails on the AI chip is asked again on the processor; when that works,
     * the chip is refused from then on. Callers hold this factory's lock.
     */
    private LlamaSpike.Result answer(Question q) throws IOException
    {
        if (llm == null) { throw new IOException("cancelled"); }   // released since this client was opened
        try
        {
            return generate(q);
        }
        catch (RuntimeException e)
        {
            if (!onChip) { throw e; }
            Log.e(TAG, q.name + " failed on the AI chip, asking the processor", e);
        }
        final File f = loaded;
        closeModel();
        try
        {
            llm = LlamaSpike.load(f, CONTEXT_TOKENS, loadedThreads, loadedThreads, new ArrayList<>(loadedAddOns.values()));
            loaded = f;
        }
        catch (RuntimeException e)
        {
            throw new IOException("could not load " + f.getName() + ": " + e.getMessage(), e);
        }
        finally
        {
            resident = llm != null;
        }
        LlamaSpike.Result r = generate(q);
        LocalChip.refuse(app, loadedVersion, LocalChip.Refusal.FAILED);
        return r;
    }

    private LlamaSpike.Result generate(Question q)
    {
        if (!llm.useAddOn(q.addOn))
        {
            Log.e(TAG, q.name + ": its add-on did not load, the model answers without it");
        }
        final long genStart[] = {0};
        return llm.generate(new String[]{"system", "user"}, new String[]{q.system, q.user}, q.schema,
                false, q.maxTokens, TEMPERATURE, q.seed, (promptDone, promptTotal, generated, piece) ->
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

    /**
     * Puts the model on the AI chip: true, and {@link #llm} is there, when the chip may be used for it. The first
     * time for a {@code version} its answers are compared with the processor's ({@link ChipTrial}, about a minute).
     * False = nothing is loaded, and the reason is stored.
     */
    private boolean loadOnChip(File f, List<File> addOns, int threads, String version) throws IOException
    {
        boolean kept = false;
        LocalChip.Refusal why = LocalChip.Refusal.NO_CHIP;
        try
        {
            moveToChip();   // looking for the chip already opens its driver
            if (LlamaSpike.hasChip())
            {
                final boolean approved = LocalChip.isApproved(app, version);
                float[][] processor = null;
                if (!approved)
                {
                    closeModel();   // back to the processor
                    ModelActivity.checkingChip(displayName());
                    llm = LlamaSpike.load(f, CONTEXT_TOKENS, threads, threads, addOns);
                    processor = expectations(addOns.size());
                    closeModel();
                    moveToChip();
                }
                why = tryChip(f, addOns, threads, version, processor);
            }
            kept = why == null;
        }
        finally
        {
            if (!kept) { closeModel(); }
        }
        if (!kept)
        {
            Log.w(TAG, "AI chip refused: " + why);
            LocalChip.refuse(app, version, why);
        }
        return kept;
    }

    /** Loads the model on the chip and compares it with {@code processor} (null = done before); null = all fine. */
    private LocalChip.Refusal tryChip(File f, List<File> addOns, int threads, String version, float[][] processor)
            throws IOException
    {
        try
        {
            llm = LlamaSpike.load(f, CONTEXT_TOKENS, threads, threads, addOns, true);
        }
        catch (RuntimeException e)
        {
            Log.e(TAG, "the model did not load on the AI chip", e);
            return LocalChip.Refusal.LOAD;
        }
        if (processor == null) { return null; }
        final ChipTrial.Result trial;
        try
        {
            trial = ChipTrial.compare(processor, expectations(addOns.size()));
        }
        catch (RuntimeException e)
        {
            Log.e(TAG, "the AI chip failed while it was checked", e);
            return LocalChip.Refusal.FAILED;
        }
        Log.i(TAG, "AI chip check: " + trial.verdict + ", same next word at " + trial.same + " of " + ChipTrial.PLACES
                + (trial.reading < 0 ? " or more" : " in reading " + trial.reading));
        switch (trial.verdict)
        {
            case SAME:
                LocalChip.approve(app, version, trial.same);
                return null;
            case MODEL_DIFFERS: return LocalChip.Refusal.MODEL_DIFFERS;
            default: return LocalChip.Refusal.ADD_ON_DIFFERS;
        }
    }

    /**
     * From here until {@link #closeModel} the chip is in use. Noted on disk, because most faults of its driver end
     * the whole app at once: the next start then knows who it was ({@link LocalChip#endOnChip}).
     */
    private void moveToChip()
    {
        LocalChip.inUse(app);
        onChip = true;
    }

    /** What the loaded model expects in {@link ChipTrial#TEXT}: alone, then with each add-on. */
    private float[][] expectations(int addOns) throws IOException
    {
        float[][] out = new float[addOns + 1][];
        for (int i = 0; i <= addOns; i++)
        {
            if (cancelled) { throw new IOException("cancelled"); }
            llm.useAddOn(i - 1);
            out[i] = llm.expectations(ChipTrial.TEXT, ChipTrial.PLACES);
        }
        return out;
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
    public boolean hasChip()
    {
        return LlamaSpike.CHIP_IN_BUILD;
    }

    @Override
    public String displayName()
    {
        return onChip ? "On-device Gemma (AI chip)" : "On-device Gemma";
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
        if (onChip)
        {
            onChip = false;
            LocalChip.notInUse(app);
        }
    }
}
