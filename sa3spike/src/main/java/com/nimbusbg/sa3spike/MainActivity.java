package com.nimbusbg.sa3spike;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.nimbusbg.soundgen.Sa3Engine;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * SA3 spike UI over the :soundgen engine. Models are side-loaded into getExternalFilesDir("sa3") (see README).
 * Also drivable from adb:
 *   am start -n com.nimbusbg.sa3spike/.MainActivity --es mode gen|parity --es prompt "..." --es seconds 17.8
 *            --es steps 8 --es threads 6 --es seed 42 [--es prompts "a|b|c"]   (results in logcat tag SA3Spike)
 * "prompts" run as ONE batch; a prompt may end in "@seconds" to get its own length ("rain@38.6|door slam@4.45").
 */
public class MainActivity extends Activity {
    private static final String TAG = "SA3Spike";
    private static final String[] PRESETS = {
            "Heavy rain on a tin roof, distant thunder",
            "gentle forest ambience, birds chirping, light wind through leaves",
            "crackling campfire at night with crickets",
            "busy medieval tavern crowd murmur, clinking mugs",
            "sword clash, metal on metal, single hit",
            "creaky wooden door slowly opening",
            "a dragon roars overhead, huge wings flapping",
            "ocean waves crashing on rocks, seagulls",
    };

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private EditText prompt, seconds, steps, threads, seed;
    private TextView status, info, logView;
    private ScrollView logScroll;
    private Button genBtn, parityBtn, playBtn;
    private File modelDir, outDir, lastWav;
    private MediaPlayer player;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        modelDir = getExternalFilesDir("sa3");
        outDir = getExternalFilesDir("out");
        buildUi();
        refreshStatus();
        // Only a fresh launch carries a new adb command. On recreation the system replays the ORIGINAL
        // launch intent, which would silently re-run the previous job.
        if (b == null) handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent it) {
        String mode = it == null ? null : it.getStringExtra("mode");
        if (mode == null) return;
        if (it.getStringExtra("prompt") != null) prompt.setText(it.getStringExtra("prompt"));
        if (it.getStringExtra("seconds") != null) seconds.setText(it.getStringExtra("seconds"));
        if (it.getStringExtra("steps") != null) steps.setText(it.getStringExtra("steps"));
        if (it.getStringExtra("threads") != null) threads.setText(it.getStringExtra("threads"));
        if (it.getStringExtra("seed") != null) seed.setText(it.getStringExtra("seed"));
        String prompts = it.getStringExtra("prompts");
        it.removeExtra("mode");
        if ("parity".equals(mode)) startParity();
        else if (prompts != null) startGenerate(prompts.split("\\|"));
        else startGenerate(new String[]{prompt.getText().toString()});
    }

    // ───────────────────────── actions ─────────────────────────
    private void startGenerate(String[] prompts) {
        if (busy) { log("busy - ignored"); return; }
        final Params p = readParams();
        if (p == null) return;
        run(() -> {
            List<Sa3Engine.Request> reqs = new ArrayList<>();
            for (String pr : prompts) {
                // "text@4.45" gives that prompt its own length, so one batch can mix DiT rungs.
                String text = pr.trim();
                float secs = p.seconds;
                int at = text.lastIndexOf('@');
                if (at >= 0) {
                    try {
                        secs = Float.parseFloat(text.substring(at + 1).trim());
                        text = text.substring(0, at).trim();
                    } catch (NumberFormatException ignored) { }
                }
                reqs.add(new Sa3Engine.Request(text, secs, p.seed));
            }
            log("thermal " + thermal());
            List<float[][]> clips;
            try (Sa3Engine eng = new Sa3Engine(modelDir, p.threads, this::log)) {
                clips = eng.generateBatch(reqs, p.steps, null);     // all prompts in ONE stage-major batch
            }
            String stamp = new SimpleDateFormat("HHmmss", Locale.US).format(new Date());
            for (int i = 0; i < clips.size(); i++) {
                String slug = reqs.get(i).prompt.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
                if (slug.length() > 40) slug = slug.substring(0, 40);
                File wav = new File(outDir, String.format(Locale.US, "sa3_%s_%s_s%d%s.wav",
                        stamp, slug.isEmpty() ? "uncond" : slug, p.seed, clips.size() > 1 ? "_" + (i + 1) : ""));
                float[][] audio = clips.get(i);
                Sa3Engine.writeWav(wav, audio, audio[0].length);
                lastWav = wav;
                log("saved " + wav.getAbsolutePath());
            }
            log("thermal " + thermal());
        });
    }

    private void startParity() {
        if (busy) { log("busy - ignored"); return; }
        final Params p = readParams();
        if (p == null) return;
        run(() -> {
            try (Sa3Engine eng = new Sa3Engine(modelDir, p.threads, this::log)) {
                eng.parity(p.threads);
            }
        });
    }

    private interface Job { void run() throws Exception; }

    private void run(Job job) {
        String missing = missingFiles();
        if (!missing.isEmpty()) { log("missing model files: " + missing + "  (push them to " + modelDir + ")"); return; }
        busy = true;
        setButtons(false);
        worker.execute(() -> {
            try {
                job.run();
            } catch (Throwable t) {
                StringWriter sw = new StringWriter();
                t.printStackTrace(new PrintWriter(sw));
                log("ERROR " + sw);
            } finally {
                busy = false;
                ui.post(() -> setButtons(true));
                log("── idle");
            }
        });
    }

    private void play() {
        stopPlayback();
        if (lastWav == null || !lastWav.isFile()) {
            File[] all = outDir.listFiles((d, n) -> n.endsWith(".wav"));
            if (all == null || all.length == 0) { log("nothing to play"); return; }
            java.util.Arrays.sort(all, (a, c) -> Long.compare(c.lastModified(), a.lastModified()));
            lastWav = all[0];
        }
        try {
            player = new MediaPlayer();
            player.setDataSource(lastWav.getAbsolutePath());
            player.setLooping(false);
            player.prepare();
            player.start();
            log("playing " + lastWav.getName());
        } catch (IOException e) {
            log("play failed: " + e);
        }
    }

    private void stopPlayback() {
        if (player != null) { player.release(); player = null; }
    }

    // ───────────────────────── params / status ─────────────────────────
    /** The numeric fields of the form; the prompt(s) come from the caller. */
    private static final class Params {
        float seconds;
        int steps, threads;
        long seed;
    }

    private Params readParams() {
        try {
            Params p = new Params();
            p.seconds = Float.parseFloat(seconds.getText().toString().trim());
            p.steps = Integer.parseInt(steps.getText().toString().trim());
            p.threads = Integer.parseInt(threads.getText().toString().trim());
            String s = seed.getText().toString().trim();
            p.seed = s.isEmpty() ? (long) (Math.random() * Integer.MAX_VALUE) : Long.parseLong(s);
            if (p.seconds <= 0 || p.seconds > 120 || p.steps < 1 || p.threads < 1) throw new NumberFormatException();
            return p;
        } catch (NumberFormatException e) {
            log("bad parameters (seconds 0-120, steps >= 1, threads >= 1)");
            return null;
        }
    }

    private String missingFiles() {
        try (Sa3Engine eng = new Sa3Engine(modelDir, 1, this::log)) {
            return eng.missingFiles();
        }
    }

    private void refreshStatus() {
        String missing = missingFiles();
        status.setText(missing.isEmpty() ? "Models ready in " + modelDir
                : "Missing: " + missing + "\nPush to " + modelDir + " (see sa3spike/README.md)");
        updateInfo();
    }

    private void updateInfo() {
        try {
            float s = Float.parseFloat(seconds.getText().toString().trim());
            int L = Sa3Engine.latents(s);
            int r = Sa3Engine.ditRung(L);
            info.setText(String.format(Locale.US, "L=%d latents -> DiT rung %d%s   |  %s", L, r,
                    r == L ? " (exact)" : String.format(Locale.US, " (%d%% padding)", 100 * (r - L) / r), Build.MODEL));
        } catch (RuntimeException e) {
            info.setText("seconds must be 0-120");
        }
    }

    private String thermal() {
        PowerManager pm = getSystemService(PowerManager.class);
        String h = Build.VERSION.SDK_INT >= 30 ? String.format(Locale.US, " headroom10s=%.2f", pm.getThermalHeadroom(10)) : "";
        return "status=" + pm.getCurrentThermalStatus() + h;
    }

    private void log(String s) {
        Log.i(TAG, s);
        try (FileWriter w = new FileWriter(new File(getExternalFilesDir(null), "sa3_runs.log"), true)) {
            w.write(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + "  " + s + "\n");
        } catch (IOException ignored) { }
        ui.post(() -> {
            logView.append(s + "\n");
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void setButtons(boolean on) {
        genBtn.setEnabled(on);
        parityBtn.setEnabled(on);
    }

    // ───────────────────────── UI ─────────────────────────
    private void buildUi() {
        int pad = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad + dp(24), pad, pad);

        TextView title = new TextView(this);
        title.setText("Stable Audio 3 small-sfx · LiteRT CPU spike");
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(12);
        root.addView(status);

        prompt = new EditText(this);
        prompt.setHint("prompt");
        prompt.setText(PRESETS[0]);
        prompt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        root.addView(prompt);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout presets = new LinearLayout(this);
        for (String pr : PRESETS) {
            Button pb = new Button(this);
            pb.setAllCaps(false);
            pb.setTextSize(11);
            pb.setText(pr.length() > 26 ? pr.substring(0, 26) + "…" : pr);
            pb.setOnClickListener(v -> prompt.setText(pr));
            presets.addView(pb);
        }
        hs.addView(presets);
        root.addView(hs);

        LinearLayout row = new LinearLayout(this);
        seconds = field(row, "seconds", "17.8", true);
        steps = field(row, "steps", "8", false);
        threads = field(row, "threads", "4", false);
        seed = field(row, "seed", "42", false);
        root.addView(row);
        seconds.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            public void onTextChanged(CharSequence s, int a, int c, int d) { }
            public void afterTextChanged(Editable e) { updateInfo(); }
        });

        info = new TextView(this);
        info.setTextSize(12);
        root.addView(info);

        LinearLayout btns = new LinearLayout(this);
        genBtn = button(btns, "Generate", v -> startGenerate(new String[]{prompt.getText().toString()}));
        parityBtn = button(btns, "Parity", v -> startParity());
        playBtn = button(btns, "Play last", v -> play());
        button(btns, "Stop", v -> stopPlayback());
        root.addView(btns);

        logScroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextSize(10);
        logView.setTextIsSelectable(true);
        logScroll.addView(logView);
        root.addView(logScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    private EditText field(LinearLayout row, String hint, String def, boolean decimal) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView l = new TextView(this);
        l.setText(hint);
        l.setTextSize(11);
        EditText e = new EditText(this);
        e.setText(def);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        col.addView(l);
        col.addView(e);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        return e;
    }

    private Button button(LinearLayout row, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        row.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
        return b;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onDestroy() {
        stopPlayback();
        worker.shutdownNow();
        super.onDestroy();
    }
}
