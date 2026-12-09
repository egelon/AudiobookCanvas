package com.nimbusbg.audiobookcanvas.debug;

import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Button;
import android.widget.EditText;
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
import com.nimbusbg.bgtts.BgData;
import com.nimbusbg.bgtts.BgTtsEngine;
import com.nimbusbg.bgtts.BgTtsSupport;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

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
 *
 * <p><b>bgmtts2 (Bulgarian, {@code :bgtts})</b>: the "B" buttons download its three graphs
 * (~63 MB, SHA-256 pinned, the same folder the app's own installer will use:
 * {@code files/bg_tts_models/bgmtts2-0.4.1/}), load them, and voice Bulgarian lines with its
 * five voices, so they can be heard next to Supertonic's Bulgarian. A folder holding
 * {@code text.onnx} + {@code decoder.onnx} + {@code stress_small.onnx} pushed into external
 * {@code files/bg_tts_models/<name>/} is found too. Output: {@code files/supertonic_spike/bgmtts2/}.</p>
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
    private static final String BG_DIALOGUE = "— Къде беше цяла нощ? — попита майка ѝ, без да вдига очи от огнището. "
            + "— При Иван — отвърна тя тихо. — Той е болен.";
    private static final String BG_QUESTION = "Наистина ли мислиш, че ще се върне? Аз не вярвам…";

    // bgmtts2 graphs: monydochev/bgmtts2 at the revision bgtts/README.md pins (name, bytes, SHA-256).
    private static final String BG_DIR_NAME = "bgmtts2-0.4.1";
    private static final String BG_HF_BASE =
            "https://huggingface.co/monydochev/bgmtts2/resolve/d40fbc29660d60ce11e057e17128b65a0551a975/";
    private static final String[][] BG_FILES = {
            {"text.onnx", "7832219", "b142c5e6d345ea62fd8f7e3773a36f14c9fdfbf58e57679345b3d979cf6e7a2d"},
            {"decoder.onnx", "37139846", "4c12ed692698bbd3beec27059e1a59f02a3d9e0f3b53b6cad4d0820da3d57e39"},
            {"stress_small.onnx", "18430612", "608529df8a9050bb18e2c2ba586b0d5bc7aa095ad91cf0c470b20d3cfef6f5c8"},
    };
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

    private BgTtsEngine bg;           // touched ONLY on spikeExecutor
    private BgData bgData;            // touched ONLY on spikeExecutor
    private File bgOutDir;
    private int bgVoice;              // index into BgTtsEngine.VOICES (UI thread)
    private EditText bgInput;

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
        String device = "Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                + ", cores=" + Runtime.getRuntime().availableProcessors();
        if (models.isEmpty())
        {
            status.setText("No Supertonic bundle found (Supertonic tests hidden). Push one with:\nadb push "
                    + "sherpa-onnx-supertonic-3-tts-int8-2026-05-11 " + modelsRoot.getAbsolutePath()
                    + "/\nthen reopen this screen.\n" + device);
        }
        else
        {
            status.setText("Models in " + modelsRoot + "\n" + device
                    + "\nLoad a model, then run tests. Tap a result to play it.");
        }

        Button threads = new Button(this);
        threads.setText("Threads: " + numThreads + " (applies on next load)");
        threads.setOnClickListener(v -> {
            numThreads = numThreads == 4 ? 2 : (numThreads == 2 ? 1 : 4);
            threads.setText("Threads: " + numThreads + " (applies on next load)");
        });
        controls.addView(threads);

        if (!models.isEmpty())
        {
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
        buildBgControls();
    }

    // ---- bgmtts2 (Bulgarian) ------------------------------------------------------------

    private void buildBgControls()
    {
        TextView header = new TextView(this);
        header.setText("\nbgmtts2 — Bulgarian voices (Глас БГ / BRAIN++, MIT)");
        controls.addView(header);
        if (!BgTtsSupport.isDeviceSupported())
        {
            header.append("\nNot available: needs an arm64-v8a or x86_64 device.");
            return;
        }
        addRunButton("B0. Download bgmtts2 graphs (~63 MB, SHA-256 checked)", this::downloadBg);
        for (File dir : findBgModelDirs())
        {
            addRunButton("B. Load bgmtts2: " + dir.getParentFile().getName() + "/" + dir.getName(),
                    () -> loadBg(dir));
        }
        addRunButton("B. Load bgmtts2 (after B0; rescans)", () -> {
            List<File> dirs = findBgModelDirs();
            if (dirs.isEmpty())
            {
                throw new IllegalStateException("no bgmtts2 folder yet: run B0 first");
            }
            loadBg(dirs.get(0));
        });
        addRunButton("B1. All 5 voices × narration + dialogue", this::runBgVoices);
        addRunButton("B2. Short line, question, numbers (woman + man, shows stress)", this::runBgShortAndNumbers);
        addRunButton("B3. Same BG lines: Supertonic F5/M5 vs bgmtts2 woman/man", this::runBgVsSupertonic);

        bgInput = new EditText(this);
        bgInput.setText(BG_LINE);
        bgInput.setMinLines(2);
        controls.addView(bgInput);
        Button voice = new Button(this);
        voice.setAllCaps(false);
        voice.setText("Voice: " + BgTtsEngine.VOICES.get(bgVoice));
        voice.setOnClickListener(v -> {
            bgVoice = (bgVoice + 1) % BgTtsEngine.VOICES.size();
            voice.setText("Voice: " + BgTtsEngine.VOICES.get(bgVoice));
        });
        controls.addView(voice);
        Button speak = new Button(this);
        speak.setAllCaps(false);
        speak.setText("B4. Speak the text above (voice tags like [мъж2] switch voices)");
        speak.setOnClickListener(v -> {
            String text = bgInput.getText().toString();
            int voiceIndex = bgVoice;
            runOnSpikeThread(() -> {
                requireBg();
                post("Stress: " + bg.stressText(text));
                synthBg("typed", text, voiceIndex);
            });
        });
        runButtons.add(speak);
        controls.addView(speak);
    }

    /** The in-app download folder first, then any pushed folder in external storage. */
    private List<File> findBgModelDirs()
    {
        List<File> out = new ArrayList<>();
        File internal = bgInstallDir();
        if (BgTtsEngine.looksLikeModelDir(internal))
        {
            out.add(internal);
        }
        File ext = getExternalFilesDir(null);
        for (File root : new File[]{new File(ext, "bg_tts_models"), new File(ext, "tts_models")})
        {
            File[] dirs = root.listFiles(File::isDirectory);
            if (dirs != null)
            {
                Arrays.sort(dirs);
                for (File d : dirs)
                {
                    if (BgTtsEngine.looksLikeModelDir(d))
                    {
                        out.add(d);
                    }
                }
            }
        }
        return out;
    }

    private File bgInstallDir()
    {
        return new File(new File(getFilesDir(), "bg_tts_models"), BG_DIR_NAME);
    }

    /** Downloads each graph to .part, checks its size + SHA-256, then moves it into place. */
    private void downloadBg()
    {
        File dir = bgInstallDir();
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            throw new IllegalStateException("cannot create " + dir);
        }
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();
        for (String[] f : BG_FILES)
        {
            File target = new File(dir, f[0]);
            long bytes = Long.parseLong(f[1]);
            if (target.isFile() && target.length() == bytes)
            {
                post("bgmtts2: " + f[0] + " already here");
                continue;
            }
            File part = new File(dir, f[0] + ".part");
            long t0 = SystemClock.elapsedRealtime();
            try (Response r = client.newCall(new Request.Builder().url(BG_HF_BASE + f[0]).build()).execute())
            {
                if (!r.isSuccessful() || r.body() == null)
                {
                    throw new IllegalStateException("HTTP " + r.code() + " for " + f[0]);
                }
                try (InputStream in = r.body().byteStream(); OutputStream out = new FileOutputStream(part))
                {
                    byte[] buf = new byte[64 * 1024];
                    long done = 0;
                    int lastTenth = -1;
                    int n;
                    while ((n = in.read(buf)) > 0)
                    {
                        out.write(buf, 0, n);
                        done += n;
                        int tenth = (int) (done * 10 / bytes);
                        if (tenth != lastTenth && tenth < 10)
                        {
                            lastTenth = tenth;
                            setStatus("Downloading " + f[0] + ": " + tenth * 10 + "%");
                        }
                    }
                }
            }
            catch (IOException e)
            {
                throw new IllegalStateException("download of " + f[0] + " failed", e);
            }
            String sha = sha256(part);
            if (part.length() != bytes || !sha.equals(f[2]))
            {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                throw new IllegalStateException(f[0] + ": got " + part.length() + " bytes, SHA-256 " + sha
                        + " (expected " + bytes + " / " + f[2] + ")");
            }
            if (target.exists() && !target.delete() || !part.renameTo(target))
            {
                throw new IllegalStateException("could not move " + f[0] + " into place");
            }
            post(String.format(Locale.US, "bgmtts2: %s OK (%.1f MB in %.1f s)", f[0], bytes / 1e6,
                    (SystemClock.elapsedRealtime() - t0) / 1000.0));
        }
        setStatus("bgmtts2 graphs in " + dir + ". Tap \"Load bgmtts2\".");
    }

    private static String sha256(File f)
    {
        try (InputStream in = new FileInputStream(f))
        {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0)
            {
                md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest())
            {
                sb.append(String.format(Locale.US, "%02x", b));
            }
            return sb.toString();
        }
        catch (Exception e)
        {
            throw new IllegalStateException("cannot hash " + f, e);
        }
    }

    private void loadBg(File dir)
    {
        if (bg != null)
        {
            bg.close();
            bg = null;
        }
        long t0 = SystemClock.elapsedRealtime();
        if (bgData == null)
        {
            try
            {
                bgData = BgTtsEngine.loadData(getAssets());
            }
            catch (IOException e)
            {
                throw new IllegalStateException("bgtts word tables failed to load", e);
            }
        }
        long dataMs = SystemClock.elapsedRealtime() - t0;
        bg = BgTtsEngine.load(dir, numThreads, bgData);
        long loadMs = SystemClock.elapsedRealtime() - t0 - dataMs;
        bgOutDir = new File(getExternalFilesDir(null), "supertonic_spike/bgmtts2");
        //noinspection ResultOfMethodCallIgnored
        bgOutDir.mkdirs();
        post(String.format(Locale.US, "Loaded bgmtts2 from %s: tables %d ms, graphs %d ms (threads=%d, %d Hz) %s",
                dir, dataMs, loadMs, numThreads, BgTtsEngine.SAMPLE_RATE, memory()));
    }

    private void requireBg()
    {
        if (bg == null)
        {
            throw new IllegalStateException("load bgmtts2 first (B0 to download it)");
        }
    }

    private void runBgVoices()
    {
        requireBg();
        for (int v = 0; v < BgTtsEngine.VOICES.size(); v++)
        {
            synthBg("voices", BG_LINE, v);
            synthBg("voices", BG_DIALOGUE, v);
        }
    }

    private void runBgShortAndNumbers()
    {
        requireBg();
        for (String line : new String[]{BG_SHORT, BG_QUESTION, BG_NUMBERS})
        {
            post("Stress: " + bg.stressText(line));
            synthBg("short", line, 0);
            synthBg("short", line, 1);
        }
    }

    private void runBgVsSupertonic()
    {
        requireBg();
        requireModel();
        for (String line : new String[]{BG_LINE, BG_DIALOGUE, BG_NUMBERS})
        {
            synth("vs_bgmtts2", line, 4, "bg", 8, SEED);
            synthBg("vs_supertonic", line, 0);
            synth("vs_bgmtts2", line, 9, "bg", 8, SEED);
            synthBg("vs_supertonic", line, 1);
        }
    }

    /** One bgmtts2 generation: time it, write the WAV, log + CSV a row, add a play button. */
    private void synthBg(String suite, String text, int voiceIndex)
    {
        String voice = BgTtsEngine.VOICES.get(voiceIndex);
        long t0 = SystemClock.elapsedRealtime();
        float[] samples = bg.synthesize(text, voiceIndex);
        long wallMs = SystemClock.elapsedRealtime() - t0;
        if (samples.length == 0)
        {
            post(String.format(Locale.US, "[bg %s] %s → EMPTY output", suite, voice));
            return;
        }
        double audioSec = samples.length / (double) BgTtsEngine.SAMPLE_RATE;
        double rtf = (wallMs / 1000.0) / audioSec;
        String label = String.format(Locale.US, "bg_%s_%s_%d_%d", suite, voice,
                Math.abs(text.hashCode() % 10_000), System.currentTimeMillis() % 100_000);
        File wav = new File(bgOutDir, label + ".wav");
        try
        {
            WavWriter.writePcm16Mono(wav, samples, BgTtsEngine.SAMPLE_RATE);
        }
        catch (IOException e)
        {
            post("WAV write failed for " + label + ": " + e);
        }
        String mem = memory();
        String line = String.format(Locale.US, "[bgmtts2 %s] %s: %.2fs audio in %.2fs → RTF %.2f %s",
                suite, voice, audioSec, wallMs / 1000.0, rtf, mem);
        appendCsv(bgOutDir, "bgmtts2", suite, voice, "bg", 0, "-", text.length(), audioSec, wallMs, rtf, mem,
                wav.getName());
        Log.i(TAG, line + " | " + text);
        main.post(() -> addResult(line + "\n“" + text + "”", wav));
    }

    private void setStatus(String message)
    {
        Log.i(TAG, message);
        main.post(() -> status.setText(message));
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
        appendCsv(outDir, modelName, suite, voice, lang, steps, seed, text.length(), audioSec, wallMs, rtf, mem,
                wav.getName());
        Log.i(TAG, line + " | " + text);
        main.post(() -> addResult(line + "\n“" + text + "”", wav));
        return samples;
    }

    // ---- reporting --------------------------------------------------------------------

    private void appendCsv(File dir, String model, String suite, String voice, String lang, int steps,
                           String seed, int chars, double audioSec, long wallMs, double rtf, String mem, String file)
    {
        File csv = new File(dir, "results.csv");
        boolean header = !csv.exists();
        try (PrintWriter w = new PrintWriter(new FileWriter(csv, true)))
        {
            if (header)
            {
                w.println("model,threads,device,suite,voice,lang,steps,seed,chars,audio_s,wall_ms,rtf,memory,file");
            }
            w.println(String.format(Locale.US, "%s,%d,%s %s,%s,%s,%s,%d,%s,%d,%.3f,%d,%.3f,\"%s\",%s",
                    model, numThreads, android.os.Build.MANUFACTURER, android.os.Build.MODEL,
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
            if (bg != null)
            {
                bg.close();
                bg = null;
            }
        });
        spikeExecutor.shutdown();
    }
}
