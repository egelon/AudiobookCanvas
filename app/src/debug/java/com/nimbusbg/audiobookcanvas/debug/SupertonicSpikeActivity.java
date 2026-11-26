package com.nimbusbg.audiobookcanvas.debug;

import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.GenerationConfig;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig;
import com.nimbusbg.audiobookcanvas.data.repository.WavWriter;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * DEBUG-ONLY Phase-0 spike: runs Supertonic 3 through sherpa-onnx on this phone and
 * answers the go/no-go questions from docs/research/2026-10-29-on-device-tts-models.md —
 * real-time factor + peak memory per step count, Bulgarian vs English quality across
 * all 10 voices, whether expression tags are audible, and seed determinism.
 *
 * <p>Model setup: unpack a sherpa-onnx Supertonic bundle (e.g.
 * sherpa-onnx-supertonic-3-tts-int8-2026-05-11) and push the folder to
 * {@code /sdcard/Android/data/com.nimbusbg.audiobookcanvas/files/tts_models/<name>/}.
 * Every sub-folder holding {@code tts.json} + {@code voice.bin} + the four
 * {@code duration_predictor / text_encoder / vector_estimator / vocoder *.onnx} graphs
 * becomes a button, so an fp32 bundle can sit beside the int8 one for an A/B.</p>
 *
 * <p>Output: WAVs + {@code results.csv} under
 * {@code files/supertonic_spike/<model>/} (pull with adb), tap a result to play it,
 * logcat tag {@value #TAG}.</p>
 */
public class SupertonicSpikeActivity extends AppCompatActivity
{
    private static final String TAG = "SupertonicSpike";
    private static final String SEED = "42";

    // sid order follows sherpa's generate_voices_bin.py sorted glob: F1-F5 then M1-M5.
    // UNVERIFIED for the published bundle — confirm by ear (the spike prints numSpeakers).
    private static final String[] VOICE_NAMES = {"F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5"};

    private static final String EN_LINE = "The old lighthouse keeper looked up from his book. "
            + "\"You came back,\" he said quietly, \"after all these years.\"";
    private static final String EN_SHORT = "Stop! Don't move.";
    private static final String BG_LINE = "Старият пазач на фара вдигна поглед от книгата си. "
            + "— Ти се върна — каза тихо той, — след толкова години.";
    private static final String BG_SHORT = "Спри! Не мърдай.";
    // Numerals, abbreviations, Roman numerals: Supertonic does no text normalization.
    private static final String BG_NUMBERS = "На 3 март 1878 г. в 10:30 ч. пристигнаха 25 души, "
            + "а проф. Иванов прочете глава XII.";
    private static final String EN_NUMBERS = "On March 3rd, 1878, at 10:30 a.m., 25 people arrived, "
            + "and Dr. Smith read chapter XII.";

    private final ExecutorService spikeExecutor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout controls;
    private LinearLayout results;
    private TextView status;
    private final List<Button> runButtons = new ArrayList<>();

    private OfflineTts tts;           // touched ONLY on spikeExecutor
    private String modelName;
    private File outDir;
    private int numThreads = 4;
    private MediaPlayer player;

    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setTextIsSelectable(true);
        root.addView(status);

        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        root.addView(controls);

        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        root.addView(results);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        buildControls();
    }

    private void buildControls()
    {
        File modelsRoot = new File(getExternalFilesDir(null), "tts_models");
        List<File> models = findModelDirs(modelsRoot);
        // The in-app download (Settings) installs into internal storage.
        models.addAll(findModelDirs(new File(getFilesDir(), "tts_models")));
        if (models.isEmpty())
        {
            status.setText("No Supertonic bundle found.\n\nPush one with:\nadb push "
                    + "sherpa-onnx-supertonic-3-tts-int8-2026-05-11 " + modelsRoot.getAbsolutePath()
                    + "/\n\nthen reopen this screen.");
            return;
        }
        status.setText("Models in " + modelsRoot + "\nDevice: " + android.os.Build.MANUFACTURER + " "
                + android.os.Build.MODEL + ", cores=" + Runtime.getRuntime().availableProcessors()
                + "\nLoad a model, then run tests. Tap a result to play it.");

        Button threads = new Button(this);
        threads.setText("Threads: " + numThreads + " (applies on next load)");
        threads.setOnClickListener(v -> {
            numThreads = numThreads == 4 ? 2 : (numThreads == 2 ? 1 : 4);
            threads.setText("Threads: " + numThreads + " (applies on next load)");
        });
        controls.addView(threads);

        for (File dir : models)
        {
            addRunButton("Load " + dir.getName(), () -> loadModel(dir));
        }
        addRunButton("1. Quick: F5+M5 × en/bg × steps 5/8", this::runQuick);
        addRunButton("2. All 10 voices × en/bg (steps 8)", this::runAllVoices);
        addRunButton("3. Expression tags (en+bg, F5, steps 8)", this::runTags);
        addRunButton("4. Short lines + numbers (en/bg)", this::runShortAndNumbers);
        addRunButton("5. Determinism (seed 42 ×2, seed -1 ×2)", this::runDeterminism);
    }

    private void addRunButton(String label, Runnable work)
    {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> runOnSpikeThread(work));
        runButtons.add(b);
        controls.addView(b);
    }

    private void runOnSpikeThread(Runnable work)
    {
        setButtonsEnabled(false);
        spikeExecutor.execute(() -> {
            try
            {
                work.run();
            }
            catch (Throwable t)
            {
                Log.e(TAG, "spike step failed", t);
                post("ERROR: " + t);
            }
            finally
            {
                main.post(() -> setButtonsEnabled(true));
            }
        });
    }

    private void setButtonsEnabled(boolean enabled)
    {
        for (Button b : runButtons)
        {
            b.setEnabled(enabled);
        }
    }

    // ---- model loading (spikeExecutor) --------------------------------------------

    private void loadModel(File dir)
    {
        if (tts != null)
        {
            tts.release();
            tts = null;
        }
        OfflineTtsSupertonicModelConfig st = new OfflineTtsSupertonicModelConfig();
        st.setDurationPredictor(graph(dir, "duration_predictor"));
        st.setTextEncoder(graph(dir, "text_encoder"));
        st.setVectorEstimator(graph(dir, "vector_estimator"));
        st.setVocoder(graph(dir, "vocoder"));
        st.setTtsJson(new File(dir, "tts.json").getAbsolutePath());
        st.setUnicodeIndexer(new File(dir, "unicode_indexer.bin").getAbsolutePath());
        st.setVoiceStyle(new File(dir, "voice.bin").getAbsolutePath());

        OfflineTtsModelConfig model = new OfflineTtsModelConfig();
        model.setSupertonic(st);
        model.setNumThreads(numThreads);
        model.setProvider("cpu");   // plain CPU EP: XNNPACK measured 2x slower for Supertonic

        OfflineTtsConfig config = new OfflineTtsConfig();
        config.setModel(model);

        long t0 = SystemClock.elapsedRealtime();
        tts = new OfflineTts(null, config);   // null AssetManager → absolute file paths
        long loadMs = SystemClock.elapsedRealtime() - t0;

        modelName = dir.getName();
        outDir = new File(getExternalFilesDir(null), "supertonic_spike/" + modelName);
        //noinspection ResultOfMethodCallIgnored
        outDir.mkdirs();
        post(String.format(Locale.US, "Loaded %s in %d ms (threads=%d, sampleRate=%d, numSpeakers=%d) %s",
                modelName, loadMs, numThreads, tts.sampleRate(), tts.numSpeakers(), memory()));
    }

    private static String graph(File dir, String prefix)
    {
        File[] hits = dir.listFiles((d, name) -> name.startsWith(prefix) && name.endsWith(".onnx"));
        if (hits == null || hits.length == 0)
        {
            throw new IllegalStateException("no " + prefix + "*.onnx in " + dir);
        }
        return hits[0].getAbsolutePath();
    }

    private static List<File> findModelDirs(File root)
    {
        List<File> out = new ArrayList<>();
        File[] dirs = root.listFiles(File::isDirectory);
        if (dirs != null)
        {
            Arrays.sort(dirs);
            for (File d : dirs)
            {
                if (new File(d, "tts.json").isFile() && new File(d, "voice.bin").isFile())
                {
                    out.add(d);
                }
            }
        }
        return out;
    }

    // ---- test suites (spikeExecutor) ------------------------------------------------

    private void runQuick()
    {
        requireModel();
        for (int steps : new int[]{5, 8})
        {
            for (int sid : new int[]{4, 9})
            {
                synth("quick", EN_LINE, sid, "en", steps, SEED);
                synth("quick", BG_LINE, sid, "bg", steps, SEED);
            }
        }
    }

    private void runAllVoices()
    {
        requireModel();
        int voices = Math.min(VOICE_NAMES.length, tts.numSpeakers());
        for (int sid = 0; sid < voices; sid++)
        {
            synth("voices", EN_LINE, sid, "en", 8, SEED);
            synth("voices", BG_LINE, sid, "bg", 8, SEED);
        }
    }

    private void runTags()
    {
        requireModel();
        String[][] lines = {
                {"en", "Oh, that is wonderful news."},
                {"en", "<laugh> Oh, that is wonderful news."},
                {"en", "<sigh> I suppose we have no choice."},
                {"en", "<breath> We have to run, now!"},
                {"bg", "<laugh> О, това е чудесна новина."},
                {"bg", "<sigh> Предполагам, че нямаме избор."},
        };
        for (String[] l : lines)
        {
            synth("tags", l[1], 4, l[0], 8, SEED);
        }
    }

    private void runShortAndNumbers()
    {
        requireModel();
        synth("short", EN_SHORT, 9, "en", 8, SEED);
        synth("short", BG_SHORT, 9, "bg", 8, SEED);
        synth("numbers", EN_NUMBERS, 4, "en", 8, SEED);
        synth("numbers", BG_NUMBERS, 4, "bg", 8, SEED);
    }

    private void runDeterminism()
    {
        requireModel();
        float[] a = synth("determinism", EN_SHORT, 4, "en", 5, SEED);
        float[] b = synth("determinism", EN_SHORT, 4, "en", 5, SEED);
        float[] c = synth("determinism", EN_SHORT, 4, "en", 5, "-1");
        float[] d = synth("determinism", EN_SHORT, 4, "en", 5, "-1");
        post("Determinism: seed 42 identical=" + Arrays.equals(a, b)
                + ", seed -1 identical=" + Arrays.equals(c, d)
                + "  (want true / false for a stable clip cache)");
    }

    private void requireModel()
    {
        if (tts == null)
        {
            throw new IllegalStateException("load a model first");
        }
    }

    /** One generation: time it, write the WAV, log + CSV a row, add a play button. */
    private float[] synth(String suite, String text, int sid, String lang, int steps, String seed)
    {
        GenerationConfig gen = new GenerationConfig();
        gen.setSid(sid);
        gen.setNumSteps(steps);
        gen.setSpeed(1.0f);
        Map<String, String> extra = new HashMap<>();
        extra.put("lang", lang);
        extra.put("seed", seed);
        gen.setExtra(extra);

        long t0 = SystemClock.elapsedRealtime();
        GeneratedAudio audio = tts.generateWithConfig(text, gen);
        long wallMs = SystemClock.elapsedRealtime() - t0;

        float[] samples = audio.getSamples();
        String voice = sid < VOICE_NAMES.length ? VOICE_NAMES[sid] : "sid" + sid;
        if (samples == null || samples.length == 0)
        {
            post(String.format(Locale.US, "[%s] %s %s steps=%d → EMPTY output (unsupported lang?)",
                    suite, voice, lang, steps));
            return new float[0];
        }
        double audioSec = samples.length / (double) audio.getSampleRate();
        double rtf = (wallMs / 1000.0) / audioSec;

        String label = String.format(Locale.US, "%s_%s_%s_s%d_seed%s_%d",
                suite, lang, voice, steps, seed, Math.abs(text.hashCode() % 10_000));
        File wav = new File(outDir, label + ".wav");
        try
        {
            WavWriter.writePcm16Mono(wav, samples, audio.getSampleRate());
        }
        catch (IOException e)
        {
            post("WAV write failed for " + label + ": " + e);
        }

        String mem = memory();
        String line = String.format(Locale.US, "[%s] %s %s steps=%d seed=%s: %.2fs audio in %.2fs → RTF %.2f %s",
                suite, voice, lang, steps, seed, audioSec, wallMs / 1000.0, rtf, mem);
        appendCsv(suite, voice, lang, steps, seed, text.length(), audioSec, wallMs, rtf, mem, wav.getName());
        Log.i(TAG, line + " | " + text);
        main.post(() -> addResult(line + "\n“" + text + "”", wav));
        return samples;
    }

    // ---- reporting --------------------------------------------------------------------

    private void appendCsv(String suite, String voice, String lang, int steps, String seed, int chars,
                           double audioSec, long wallMs, double rtf, String mem, String file)
    {
        File csv = new File(outDir, "results.csv");
        boolean header = !csv.exists();
        try (PrintWriter w = new PrintWriter(new FileWriter(csv, true)))
        {
            if (header)
            {
                w.println("model,threads,device,suite,voice,lang,steps,seed,chars,audio_s,wall_ms,rtf,memory,file");
            }
            w.println(String.format(Locale.US, "%s,%d,%s %s,%s,%s,%s,%d,%s,%d,%.3f,%d,%.3f,\"%s\",%s",
                    modelName, numThreads, android.os.Build.MANUFACTURER, android.os.Build.MODEL,
                    suite, voice, lang, steps, seed, chars, audioSec, wallMs, rtf, mem, file));
        }
        catch (IOException e)
        {
            Log.w(TAG, "CSV append failed", e);
        }
    }

    /** Peak (VmHWM) and current (VmRSS) resident memory of the whole app process. */
    private static String memory()
    {
        String hwm = "?";
        String rss = "?";
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/status")))
        {
            String l;
            while ((l = r.readLine()) != null)
            {
                if (l.startsWith("VmHWM:"))
                {
                    hwm = l.substring(6).trim();
                }
                else if (l.startsWith("VmRSS:"))
                {
                    rss = l.substring(6).trim();
                }
            }
        }
        catch (IOException ignored)
        {
            // best effort
        }
        return "[peakRSS " + hwm + ", RSS " + rss + "]";
    }

    private void post(String message)
    {
        Log.i(TAG, message);
        main.post(() -> {
            TextView tv = new TextView(this);
            tv.setText(message);
            tv.setTextIsSelectable(true);
            results.addView(tv);
        });
    }

    private void addResult(String text, File wav)
    {
        TextView tv = new TextView(this);
        tv.setText("▶ " + text);
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        tv.setPadding(0, pad, 0, pad);
        tv.setOnClickListener(v -> play(wav));
        results.addView(tv);
    }

    private void play(File wav)
    {
        if (player != null)
        {
            player.release();
        }
        player = new MediaPlayer();
        try
        {
            player.setDataSource(wav.getAbsolutePath());
            player.setOnPreparedListener(MediaPlayer::start);
            player.prepareAsync();
        }
        catch (IOException e)
        {
            post("Playback failed: " + e);
        }
    }

    @Override
    protected void onDestroy()
    {
        super.onDestroy();
        if (player != null)
        {
            player.release();
            player = null;
        }
        spikeExecutor.execute(() -> {
            if (tts != null)
            {
                tts.release();
                tts = null;
            }
        });
        spikeExecutor.shutdown();
    }
}
