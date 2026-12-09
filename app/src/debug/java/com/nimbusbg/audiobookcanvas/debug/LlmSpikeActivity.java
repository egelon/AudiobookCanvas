package com.nimbusbg.audiobookcanvas.debug;

import com.nimbusbg.audiobookcanvas.util.DialogueSplitter;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.network.GptChatMessage;
import com.nimbusbg.audiobookcanvas.data.network.GptChatRequest;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TextFileRepository;
import com.nimbusbg.kittentts.KittenSupport;
import com.nimbusbg.llamaspike.LlamaSpike;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * DEBUG-ONLY spike: can a small on-device LLM (Gemma 4 E4B, Qwen 3.5 4B, any chat GGUF) do the
 * book extraction that currently needs gpt-6.2-sol? It sends the app's REAL extraction request
 * ({@link GptApiRepository#buildExtractChunkRequest} - same prompt, same strict schema) to
 * llama.cpp via {@code :llamaspike}, with the schema compiled to a grammar, and reports speed,
 * memory and how well the reply holds up (valid JSON, scene coverage, verbatim lines).
 *
 * <p>Models: push {@code *.gguf} files to
 * {@code /sdcard/Android/data/com.nimbusbg.audiobookcanvas/files/llm_models/}. Each becomes a
 * Load button; the chat template is the GGUF's own (jinja), so a new model needs no code. Prefer Q4_0: llama.cpp
 * repacks it for the ARM dot-product kernels. The PC lab scores Google's QAT Q4_0 of Gemma 4 E4B; push that file
 * as {@code gemma-4-E4B-it-qat-Q4_0.gguf} ({@code --es model qat}) for a like-for-like check, since another Q4_0
 * of the same model answers differently. Dropped (2026-12-03): Phi-4-mini 3.8B, as slow as Gemma on the phone and
 * far worse on the chain (sound timing, speakers; Bulgarian worst); Phi-3-mini-4k cannot hold a chain request.</p>
 *
 * <p>Own text: push UTF-8 {@code *.txt} files of RAW book text (one chunk per file) to
 * {@code files/llm_spike/input/}; test 4 runs them in name order, each with the previous file as
 * context and the cast found so far as the roster.</p>
 *
 * <p>Every chunk is first split into speech and narration segments, one per line (a paragraph
 * like speech-narration-speech becomes three lines), as production does. The splitter is the new
 * debug-only {@link DialogueSplitter} by default; the "Splitter" button or {@code --ez newparser
 * false} switches back to the app's own {@link TextFileRepository#processText} so the two can be
 * compared (its result files get the suffix {@code _appsplit}).</p>
 *
 * <p>Output: {@code files/llm_spike/<model>/<case>.json} (the reply), {@code .raw.txt},
 * {@code .prompt.txt} and {@code results.csv} (pull with adb); logcat tag {@value #TAG}.</p>
 *
 * <p>Hands-free: {@code adb shell am start -n
 * com.nimbusbg.audiobookcanvas/.debug.LlmSpikeActivity --es model qwen --es run en} loads the
 * first model whose file name contains {@code model} and runs {@code smoke|en|bg|files|all}, or
 * a no-parser run {@code raw_en|raw_bg|raw_files} (the model cuts speech/narration itself from a
 * reworded system prompt; {@code --ei aids 0..4} adds its aids). {@code --es run parser} alone
 * runs the splitter cases through both splitters. Optional: {@code --ei threads 6 --ei threads_batch 8 --ei ctx 16384
 * --ei max 8192 --ez thinking true --ez newparser false --es lang <iso>} (language hint for the
 * pushed files; the built-in samples carry their own).</p>
 *
 * <p>Splitter cases: the built-in {@link #PARSER_CASES} plus every {@code *.txt} case file (format:
 * {@link DialogueCases}) in the debug assets folder {@code parser_cases/} and in
 * {@code files/llm_spike/parser_cases/}.</p>
 */
public class LlmSpikeActivity extends AppCompatActivity
{
    private static final String TAG = "LlmSpike";
    private static final int SEED = 42;
    private static final float TEMPERATURE = 0.2f;

    private static final String SMOKE_SCHEMA = "{\"type\":\"object\",\"properties\":{\"characters\":{\"type\":\"array\","
            + "\"items\":{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},\"gender\":{\"type\":\"string\","
            + "\"enum\":[\"male\",\"female\",\"unknown\"]}},\"required\":[\"name\",\"gender\"],\"additionalProperties\":false}}},"
            + "\"required\":[\"characters\"],\"additionalProperties\":false}";

    // RAW book text, one paragraph per line. segment() splits it into the app's real lines.
    private static final String EN_CHUNK = String.join("\n",
            "The rain had not let up since noon, and by the time Mara Voss reached the harbour office her coat was soaked through.",
            "“You're late,” said Captain Ilya Brandt without looking up from the ledger.",
            "“The bridge was closed. I had to walk around by the mill.” She shook the water from her sleeves. “Is the Kestrel still sailing tonight?”",
            "“That depends on your brother.” He finally raised his eyes. “Tomas promised me the charts yesterday. I have seen neither the charts nor Tomas.”",
            "Mara felt her stomach tighten. Tomas had never missed a delivery in his life.",
            "“He'll come,” she said, more firmly than she felt.",
            "“He had better.” Brandt closed the ledger with a snap. “I am not taking forty souls past the Needle Rocks on guesswork.”",
            "The door banged open and a boy of perhaps ten tumbled in, breathless, clutching a leather tube to his chest.",
            "“Miss Voss! Miss Voss, he said to give you this and to tell you not to wait for him!”",
            "“Who said, Pip? Where is my brother?”",
            "“At the old lighthouse. There were two men with him.” The boy swallowed. “He didn't look like he wanted to be there, miss.”",
            "An hour later the lighthouse rose out of the dark like a broken tooth. Mara left the lantern shuttered and climbed the last of the path by feel.",
            "Voices drifted down from the gallery, low and unhurried.",
            "“You have been very patient with us, Mr. Voss,” a woman was saying. “I do hope you will not make me regret it.”",
            "“I gave you what you asked for,” Tomas answered. His voice was hoarse. “Let me go home, Madame Corvin.”",
            "“Soon,” the woman said, and laughed softly. “Very soon.”");

    private static final String BG_CHUNK = String.join("\n",
            "Дъждът не беше спрял от обед и когато Мара Велева стигна до пристанищната канцелария, палтото ѝ беше подгизнало.",
            "— Закъсня — каза капитан Илия Брандов, без да вдига поглед от тефтера.",
            "— Мостът беше затворен. Трябваше да заобиколя покрай воденицата. — Тя изтръска водата от ръкавите си. — „Ветрушка“ ще отплава ли тази вечер?",
            "— Зависи от брат ти. — Той най-сетне вдигна очи. — Томас ми обеща картите вчера. Не съм видял нито картите, нито Томас.",
            "Мара усети как стомахът ѝ се свива. Томас никога през живота си не беше пропускал доставка.",
            "— Ще дойде — каза тя по-твърдо, отколкото се чувстваше.",
            "— Дано. — Брандов затвори тефтера с плясък. — Няма да прекарам четирийсет души покрай Иглените скали наслуки.",
            "Вратата се отвори с трясък и вътре влетя момче на около десет години, задъхано, притиснало кожен калъф до гърдите си.",
            "— Госпожице Велева! Госпожице Велева, той каза да ви дам това и да ви предам да не го чакате!",
            "— Кой каза, Пепи? Къде е брат ми?",
            "— При стария фар. С него имаше двама мъже. — Момчето преглътна. — Не изглеждаше да е там по своя воля, госпожице.",
            "След час фарът се издигна от мрака като счупен зъб. Мара остави фенера закрит и изкачи последната част от пътеката пипнешком.",
            "Отгоре, от галерията, долитаха гласове — тихи и спокойни.",
            "— Бяхте много търпелив с нас, господин Велев — казваше една жена. — Надявам се да не ме накарате да съжалявам.",
            "— Дадох ви каквото поискахте — отвърна Томас. Гласът му беше дрезгав. — Пуснете ме да се прибера, мадам Корвин.",
            "— Скоро — каза жената и се засмя тихо. — Съвсем скоро.");

    private final ExecutorService spikeExecutor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Gson pretty = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private LinearLayout controls;
    private LinearLayout results;
    private TextView status;
    private TextView live;
    private final List<Button> runButtons = new ArrayList<>();

    private LlamaSpike llm;            // touched ONLY on spikeExecutor
    private String modelName;
    private File outDir;
    private int threads = 6;
    /** Threads for reading the prompt; 0 = same as {@link #threads}. */
    private int threadsBatch = 0;
    private int contextTokens = 16384;
    private int maxTokens = 8192;
    private boolean thinking = false;
    /** No-parser runs only: 0 = reworded prompt alone, 1 = + a 'kind' field per entry, 2 = + worked examples. */
    private int splitAids = 0;
    /** true = the new {@link DialogueSplitter}; false = the app's {@link TextFileRepository#processText}. */
    private boolean newParser = true;
    /** Language hint for pushed files ({@code --es lang bg}); the built-in samples carry their own. */
    private String langHint;

    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        // A chunk takes minutes; a sleeping screen would throttle the cores.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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

        live = new TextView(this);
        live.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(live);

        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        root.addView(results);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        Intent intent = getIntent();
        threads = intent.getIntExtra("threads", threads);
        threadsBatch = intent.getIntExtra("threads_batch", threadsBatch);
        contextTokens = intent.getIntExtra("ctx", contextTokens);
        maxTokens = intent.getIntExtra("max", maxTokens);
        thinking = intent.getBooleanExtra("thinking", thinking);
        splitAids = intent.getIntExtra("aids", splitAids);
        newParser = intent.getBooleanExtra("newparser", newParser);
        langHint = intent.getStringExtra("lang");

        List<File> models = buildControls();
        autoRun(intent, models);
    }

    private File modelsRoot()
    {
        return new File(getExternalFilesDir(null), "llm_models");
    }

    private File inputRoot()
    {
        return new File(getExternalFilesDir(null), "llm_spike/input");
    }

    private List<File> buildControls()
    {
        List<File> models = new ArrayList<>();
        // Needs no model and no native code, so it is offered on every device.
        addRunButton("0. Text parser check (no model, instant)", this::runParserCheck);
        // libllamaspike.so is built for ARMv8.6 dotprod + i8mm, like the Kitten engine.
        if (!KittenSupport.isDeviceSupported(this))
        {
            status.setText("This device does not pass the CPU/RAM gate (arm64, dotprod + i8mm, 8 GB). "
                    + "The spike library would crash on load, so it stays unloaded.");
            return models;
        }
        File[] found = modelsRoot().listFiles((d, name) -> name.endsWith(".gguf")
                && !name.startsWith("mmproj") && !name.startsWith("mtp"));
        if (found != null)
        {
            Arrays.sort(found);
            models.addAll(Arrays.asList(found));
        }
        if (models.isEmpty())
        {
            status.setText("No .gguf model found.\n\nPush one with:\nadb push <model>.gguf "
                    + modelsRoot().getAbsolutePath() + "/\n\nthen reopen this screen.");
            return models;
        }
        status.setText("Models in " + modelsRoot() + "\nDevice: " + android.os.Build.MANUFACTURER + " "
                + android.os.Build.MODEL + ", cores=" + Runtime.getRuntime().availableProcessors()
                + "\nLoad a model, then run a test. One chunk takes minutes - keep this screen open.");

        Button threadsButton = new Button(this);
        threadsButton.setAllCaps(false);
        threadsButton.setText("Threads: " + threads + " (applies on next load)");
        threadsButton.setOnClickListener(v -> {
            threads = threads == 6 ? 8 : (threads == 8 ? 4 : 6);
            threadsButton.setText("Threads: " + threads + " (applies on next load)");
        });
        controls.addView(threadsButton);

        Button ctxButton = new Button(this);
        ctxButton.setAllCaps(false);
        ctxButton.setText("Context: " + contextTokens + " tokens (applies on next load)");
        ctxButton.setOnClickListener(v -> {
            contextTokens = contextTokens == 16384 ? 32768 : (contextTokens == 32768 ? 8192 : 16384);
            ctxButton.setText("Context: " + contextTokens + " tokens (applies on next load)");
        });
        controls.addView(ctxButton);

        Button thinkButton = new Button(this);
        thinkButton.setAllCaps(false);
        thinkButton.setText("Thinking: " + (thinking ? "on" : "off"));
        thinkButton.setOnClickListener(v -> {
            thinking = !thinking;
            thinkButton.setText("Thinking: " + (thinking ? "on" : "off"));
        });
        controls.addView(thinkButton);

        String[] parserNames = {"app parser (TextFileRepository.processText)", "new DialogueSplitter"};
        Button parserButton = new Button(this);
        parserButton.setAllCaps(false);
        parserButton.setText("Splitter: " + parserNames[newParser ? 1 : 0]);
        parserButton.setOnClickListener(v -> {
            newParser = !newParser;
            parserButton.setText("Splitter: " + parserNames[newParser ? 1 : 0]);
        });
        controls.addView(parserButton);

        for (File model : models)
        {
            addRunButton("Load " + model.getName(), () -> loadModel(model));
        }
        addRunButton("1. Smoke test (tiny schema, ~10 s)", this::runSmoke);
        addRunButton("2. Full extraction: English sample", () -> runChunks("en", new String[]{EN_CHUNK}));
        addRunButton("3. Full extraction: Bulgarian sample", () -> runChunks("bg", new String[]{BG_CHUNK}));
        addRunButton("4. Full extraction: pushed files (llm_spike/input/*.txt)", () -> runPushedFiles(false));
        String[] aidNames = {"reworded prompt only", "+ 'kind' field", "+ 'kind' field + worked examples",
                "+ 'kind' + examples + scene_start flag FIRST (no scene list)",
                "+ 'kind' + examples + scene_start flag LAST (no scene list)"};
        Button aidsButton = new Button(this);
        aidsButton.setAllCaps(false);
        aidsButton.setText("No-parser aids: " + aidNames[splitAids]);
        aidsButton.setOnClickListener(v -> {
            splitAids = (splitAids + 1) % aidNames.length;
            aidsButton.setText("No-parser aids: " + aidNames[splitAids]);
        });
        controls.addView(aidsButton);
        addRunButton("5. NO PARSER, model cuts the lines: English sample",
                () -> runChunks("raw_en", new String[]{EN_CHUNK}, true));
        addRunButton("6. NO PARSER, model cuts the lines: Bulgarian sample",
                () -> runChunks("raw_bg", new String[]{BG_CHUNK}, true));
        addRunButton("7. NO PARSER, model cuts the lines: pushed files", () -> runPushedFiles(true));
        addRunButton("8. Pass replay: pushed requests (llm_spike/replay/*.json)", this::runReplay);

        Button cancel = new Button(this);
        cancel.setAllCaps(false);
        cancel.setText("Cancel the running test");
        cancel.setOnClickListener(v -> LlamaSpike.cancel());
        controls.addView(cancel);
        return models;
    }

    /** {@code --es model <substring> --es run smoke|en|bg|files|all|raw_*}, or {@code --es run parser}: drive the spike from adb. */
    private void autoRun(Intent intent, List<File> models)
    {
        String wantModel = intent.getStringExtra("model");
        String run = intent.getStringExtra("run");
        if ("parser".equals(run))
        {
            runOnSpikeThread(() -> {
                runParserCheck();
                post("AUTORUN DONE");
            });
            return;
        }
        if (wantModel == null || models.isEmpty())
        {
            return;
        }
        File match = null;
        for (File m : models)
        {
            if (m.getName().toLowerCase(Locale.US).contains(wantModel.toLowerCase(Locale.US)))
            {
                match = m;
                break;
            }
        }
        if (match == null)
        {
            post("No model file name contains '" + wantModel + "'");
            return;
        }
        final File model = match;
        runOnSpikeThread(() -> {
            loadModel(model);
            if (run == null)
            {
                return;
            }
            boolean all = run.equals("all");
            if (all || run.equals("smoke"))
            {
                runSmoke();
            }
            if (all || run.equals("en"))
            {
                runChunks("en", new String[]{EN_CHUNK});
            }
            if (all || run.equals("bg"))
            {
                runChunks("bg", new String[]{BG_CHUNK});
            }
            if (all || run.equals("files"))
            {
                runPushedFiles(false);
            }
            // The no-parser runs are not part of "all": ask for them by name.
            if (run.equals("raw_en"))
            {
                runChunks("raw_en", new String[]{EN_CHUNK}, true);
            }
            if (run.equals("raw_bg"))
            {
                runChunks("raw_bg", new String[]{BG_CHUNK}, true);
            }
            if (run.equals("raw_files"))
            {
                runPushedFiles(true);
            }
            if (run.equals("replay"))
            {
                runReplay();
            }
            post("AUTORUN DONE");
        });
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
                main.post(() -> {
                    setButtonsEnabled(true);
                    live.setText("");
                });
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

    private void loadModel(File gguf)
    {
        if (llm != null)
        {
            llm.close();
            llm = null;
        }
        setLive("Loading " + gguf.getName() + " …");
        long t0 = SystemClock.elapsedRealtime();
        llm = LlamaSpike.load(gguf, contextTokens, threads, threadsBatch > 0 ? threadsBatch : threads);
        long loadMs = SystemClock.elapsedRealtime() - t0;

        modelName = gguf.getName().replace(".gguf", "");
        outDir = new File(getExternalFilesDir(null), "llm_spike/" + modelName);
        //noinspection ResultOfMethodCallIgnored
        outDir.mkdirs();
        post(String.format(Locale.US, "Loaded %s in %d ms (threads=%d, threads_batch=%d): %s %s",
                modelName, loadMs, threads, threadsBatch > 0 ? threadsBatch : threads, llm.modelInfo(), memory()));
        Log.i(TAG, LlamaSpike.systemInfo());
    }

    private void requireModel()
    {
        if (llm == null)
        {
            throw new IllegalStateException("load a model first");
        }
    }

    // ---- text parser check (no model) -------------------------------------------------

    private static DialogueSplitter.Segment s(String text)
    {
        return DialogueSplitter.Segment.speech(text);
    }

    private static DialogueSplitter.Segment n(String text)
    {
        return DialogueSplitter.Segment.narration(text);
    }

    // "Correct" = every speech run and every narration run is its own segment, a paragraph break
    // always ends a segment, and no character other than whitespace is added, dropped or moved.
    // A case = name, language code, raw text, expected segments: s(..) speech, n(..) narration.
    // The dash that opens a speech tag belongs to the narration segment (DialogueSplitter contract).
    // More cases go into case files, not here: see DialogueCases for the format.
    private static final DialogueCases.Case[] PARSER_CASES = {
            new DialogueCases.Case("curly: speech, narration, speech in one paragraph", "en",
                    "“The bridge was closed.” She shook the water from her sleeves. “Is the Kestrel sailing?”",
                    s("“The bridge was closed.”"), n("She shook the water from her sleeves."), s("“Is the Kestrel sailing?”")),
            new DialogueCases.Case("curly: nested single quotes and apostrophes", "en",
                    "“Don't say ‘never’ to me,” he said.",
                    s("“Don't say ‘never’ to me,”"), n("he said.")),
            new DialogueCases.Case("curly: paragraph break after a speech tag", "en",
                    "“He'll come,” she said.\nThe door banged open.",
                    s("“He'll come,”"), n("she said."), n("The door banged open.")),
            new DialogueCases.Case("curly: two narration paragraphs", "en",
                    "The lighthouse rose out of the dark.\nVoices drifted down from the gallery.",
                    n("The lighthouse rose out of the dark."), n("Voices drifted down from the gallery.")),
            new DialogueCases.Case("curly: speech running over two paragraphs (first has no closing mark)", "en",
                    "“I waited all day.\n“Then I went home.” She shrugged.",
                    s("“I waited all day."), s("“Then I went home.”"), n("She shrugged.")),
            new DialogueCases.Case("straight quotes: speech in the middle of a paragraph", "en",
                    "She turned. \"Who's there?\" No one answered.",
                    n("She turned."), s("\"Who's there?\""), n("No one answered.")),
            new DialogueCases.Case("straight quotes: paragraph opens with speech", "en",
                    "\"Run,\" he said. \"Now.\"",
                    s("\"Run,\""), n("he said."), s("\"Now.\"")),
            new DialogueCases.Case("em dash: speech, narration, speech", "bg",
                    "— Закъсня — каза капитанът. — Мостът беше затворен.",
                    s("— Закъсня"), n("— каза капитанът."), s("— Мостът беше затворен.")),
            new DialogueCases.Case("em dash: narration paragraph, then speech paragraph", "bg",
                    "Вратата се отвори с трясък.\n— Къде е брат ми?",
                    n("Вратата се отвори с трясък."), s("— Къде е брат ми?")),
            new DialogueCases.Case("em dash: narration that contains a dash", "bg",
                    "Отгоре долитаха гласове — тихи и спокойни.",
                    n("Отгоре долитаха гласове — тихи и спокойни.")),
            new DialogueCases.Case("em dash: speech with „quoted“ name", "bg",
                    "— „Ветрушка“ ще отплава ли тази вечер?",
                    s("— „Ветрушка“ ще отплава ли тази вечер?")),
            new DialogueCases.Case("em dash: a dash INSIDE the speech", "bg",
                    "— Чаках те цял ден — цял проклет ден — каза тя.",
                    s("— Чаках те цял ден — цял проклет ден"), n("— каза тя.")),
            new DialogueCases.Case("em dash: speech-opening paragraph, narration tail with a dash", "bg",
                    "— Скоро — каза жената и се засмя — тихо, почти нежно.",
                    s("— Скоро"), n("— каза жената и се засмя — тихо, почти нежно.")),
    };

    /** The built-in cases plus the case files in the debug assets and in {@code files/llm_spike/parser_cases/}. */
    private List<DialogueCases.Case> parserCases()
    {
        List<DialogueCases.Case> cases = new ArrayList<>(Arrays.asList(PARSER_CASES));
        try
        {
            String[] bundled = getAssets().list("parser_cases");
            if (bundled != null)
            {
                Arrays.sort(bundled);
                for (String name : bundled)
                {
                    if (name.endsWith(".txt"))
                    {
                        try (InputStream in = getAssets().open("parser_cases/" + name))
                        {
                            cases.addAll(DialogueCases.parse(readUtf8(in), name));
                        }
                    }
                }
            }
            File[] pushed = new File(getExternalFilesDir(null), "llm_spike/parser_cases")
                    .listFiles((d, name) -> name.endsWith(".txt"));
            if (pushed != null)
            {
                Arrays.sort(pushed);
                for (File f : pushed)
                {
                    cases.addAll(DialogueCases.parse(
                            new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), f.getName()));
                }
            }
        }
        catch (IOException | IllegalArgumentException e)
        {
            post("PARSER CASES: a case file could not be loaded; the cases read before it still run: " + e.getMessage());
        }
        return cases;
    }

    private static String readUtf8(InputStream in) throws IOException
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) > 0)
        {
            bytes.write(buffer, 0, read);
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * Runs every case through BOTH splitters and reports a pass count for each. Changes nothing.
     *
     * <p>New splitter: passes when its segments equal the expected ones exactly (text and
     * speech/narration kind) and it kept every character of the input. App parser: it reports no
     * kinds and drops the dash before a speech tag by design, so it passes when it cuts in the
     * same places (segments compared without whitespace, quotation marks and dashes).</p>
     */
    private void runParserCheck()
    {
        TextFileRepository appParser = new TextFileRepository(getApplication());
        List<DialogueCases.Case> cases = parserCases();
        int newPassed = 0;
        int appPassed = 0;
        for (DialogueCases.Case c : cases)
        {
            List<DialogueSplitter.Segment> got = DialogueSplitter.split(c.text, c.language);
            boolean lossless = DialogueSplitter.coversInput(c.text, got);
            boolean newOk = lossless && got.equals(c.expected);

            char[] marks = dialogueMarks(c.text);
            List<String> appGot = appParser.processText(c.text, marks[0], marks[1]);
            boolean appOk = appGot.size() == c.expected.size();
            for (int i = 0; appOk && i < appGot.size(); i++)
            {
                appOk = bare(appGot.get(i)).equals(bare(c.expected.get(i).text));
            }
            newPassed += newOk ? 1 : 0;
            appPassed += appOk ? 1 : 0;
            post("new " + (newOk ? "PASS" : "FAIL") + " | app " + (appOk ? "PASS" : "FAIL") + "  ["
                    + (c.language == null ? "-" : c.language) + "] " + c.name + (lossless ? "" : "  [TEXT CHANGED]"));
            if (!newOk || !appOk)
            {
                showText("   input:    " + c.text.replace("\n", " ⏎ ")
                        + "\n   expected: " + join(c.expected)
                        + (newOk ? "" : "\n   new got:  " + join(got)
                        + "\n   profile:  " + DialogueSplitter.profile(c.text, c.language))
                        + (appOk ? "" : "\n   app got:  " + bracket(appGot)));
            }
        }
        post("PARSER CHECK: new splitter " + newPassed + " of " + cases.size() + " cases pass, app parser "
                + appPassed + " of " + cases.size());
    }

    private static String join(List<DialogueSplitter.Segment> segments)
    {
        StringBuilder b = new StringBuilder();
        for (DialogueSplitter.Segment segment : segments)
        {
            b.append(segment).append(" ");
        }
        return b.toString().trim();
    }

    private static String bracket(List<String> segments)
    {
        StringBuilder b = new StringBuilder();
        for (String s : segments)
        {
            b.append("[").append(s).append("] ");
        }
        return b.toString().trim();
    }

    // ---- tests (spikeExecutor) ------------------------------------------------------

    private void runSmoke()
    {
        requireModel();
        String[] roles = {"system", "user"};
        String[] contents = {
                "You extract the people mentioned in a text. Reply with JSON only.",
                "\"We sail at dawn,\" said Captain Ilya Brandt. Mara Voss nodded, and her brother Tomas said nothing."};
        LlamaSpike.Result r = generate("smoke", roles, contents, SMOKE_SCHEMA, 256);
        boolean ok = parseObject(r.content) != null;
        report("smoke", r, ok ? "valid JSON" : "INVALID JSON", ok, -1, -1, false, -1, -1, -1);
        showText(r.content);
    }

    private void runPushedFiles(boolean modelSplits)
    {
        requireModel();
        File[] files = inputRoot().listFiles((d, name) -> name.endsWith(".txt"));
        if (files == null || files.length == 0)
        {
            post("No .txt files in " + inputRoot() + "\nPush chunks with: adb push chunk01.txt "
                    + inputRoot().getAbsolutePath() + "/");
            return;
        }
        Arrays.sort(files);
        String[] chunks = new String[files.length];
        for (int i = 0; i < files.length; i++)
        {
            try
            {
                chunks[i] = new String(Files.readAllBytes(files[i].toPath()), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n").trim();
            }
            catch (IOException e)
            {
                throw new IllegalStateException("cannot read " + files[i], e);
            }
        }
        runChunks(modelSplits ? "raw_files" : "files", chunks, modelSplits);
    }

    private File replayRoot()
    {
        return new File(getExternalFilesDir(null), "llm_spike/replay");
    }

    /**
     * Replays requests exported by the dev-PC lab (tools/llm_extraction/export_replay.py): one JSON per
     * request ({@code label, system, user, schema, max_tokens, seed}), run exactly as given — the
     * multi-pass prompts are built on the PC, so this measures the phone's speed and checks it gives the
     * same answers as the PC for the same prompt. Replies go to {@code <outDir>/replay/<label>.reply.json};
     * a request whose reply exists is skipped, so an interrupted run resumes.
     */
    private void runReplay()
    {
        requireModel();
        File[] files = replayRoot().listFiles((d, name) -> name.endsWith(".json"));
        if (files == null || files.length == 0)
        {
            post("No request files in " + replayRoot() + "\nPush them with: adb push <dir>/. "
                    + replayRoot().getAbsolutePath() + "/");
            return;
        }
        Arrays.sort(files);
        File out = new File(outDir, "replay");
        //noinspection ResultOfMethodCallIgnored
        out.mkdirs();
        long promptTok = 0, genTok = 0, promptMs = 0, genMs = 0;
        for (File f : files)
        {
            JsonObject req;
            try
            {
                req = JsonParser.parseString(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8))
                        .getAsJsonObject();
            }
            catch (IOException | RuntimeException e)
            {
                post("skip " + f.getName() + ": " + e);
                continue;
            }
            String label = req.get("label").getAsString();
            File target = new File(out, label + ".reply.json");
            if (target.exists())
            {
                continue;
            }
            String[] roles = {"system", "user"};
            String[] contents = {req.get("system").getAsString(), req.get("user").getAsString()};
            LlamaSpike.Result r = generate("replay_" + label, roles, contents, req.get("schema").toString(),
                    req.get("max_tokens").getAsInt(), req.get("seed").getAsInt());
            if ("cancelled".equals(r.stop))
            {
                // No reply file: a cancelled request is run again when the replay resumes.
                post(label + ": cancelled, not saved");
                return;
            }
            JsonObject rep = new JsonObject();
            rep.addProperty("label", label);
            rep.addProperty("content", r.content);
            rep.addProperty("stop", r.stop);
            rep.addProperty("prompt_tokens", r.promptTokens);
            rep.addProperty("gen_tokens", r.genTokens);
            rep.addProperty("prompt_ms", r.promptMs);
            rep.addProperty("gen_ms", r.genMs);
            rep.addProperty("threads", threads);
            rep.addProperty("threads_batch", threadsBatch > 0 ? threadsBatch : threads);
            rep.addProperty("ctx", contextTokens);
            write(target, pretty.toJson(rep));
            promptTok += r.promptTokens;
            genTok += r.genTokens;
            promptMs += r.promptMs;
            genMs += r.genMs;
            post(String.format(Locale.US, "%s: stop=%s, prompt %d tok %.0f tok/s, gen %d tok %.1f tok/s, %.0f s",
                    label, r.stop, r.promptTokens, r.promptTokensPerSec(), r.genTokens, r.genTokensPerSec(),
                    (r.promptMs + r.genMs) / 1000.0));
        }
        post(String.format(Locale.US, "REPLAY total: prompt %d tok in %.0f s, gen %d tok in %.0f s",
                promptTok, promptMs / 1000.0, genTok, genMs / 1000.0));
    }

    /**
     * The app's real per-chunk extraction, chunk after chunk: each call gets the previous chunk as
     * read-only context and the cast found so far as the roster (carry state is left blank).
     */
    private void runChunks(String caseName, String[] rawChunks)
    {
        runChunks(caseName, rawChunks, false);
    }

    /**
     * @param modelSplits false = production path (the app's parser pre-splits the text into lines);
     *                    true = NO parser: the model gets the raw text and a reworded system prompt
     *                    telling it to cut the speech/narration segments itself, in any language.
     */
    private void runChunks(String caseName, String[] rawChunks, boolean modelSplits)
    {
        requireModel();
        // The built-in samples know their language; pushed files take the optional --es lang hint.
        String lang = caseName.endsWith("en") ? "en" : caseName.endsWith("bg") ? "bg" : langHint;
        if (!modelSplits && !newParser)
        {
            caseName += "_appsplit";
        }
        String[] chunks = new String[rawChunks.length];
        for (int i = 0; i < rawChunks.length; i++)
        {
            chunks[i] = modelSplits ? rawChunks[i] : segment(rawChunks[i], lang);
        }
        Map<String, String> roster = new LinkedHashMap<>();
        for (int i = 0; i < chunks.length; i++)
        {
            String label = chunks.length == 1 ? caseName : String.format(Locale.US, "%s_%02d", caseName, i + 1);
            String prev = i == 0 ? null : chunks[i - 1];
            String rosterText = String.join("\n", roster.values());

            GptChatRequest request = GptApiRepository.buildExtractChunkRequest(prev, chunks[i], rosterText, null);
            List<GptChatMessage> messages = request.getMessages();
            String[] roles = new String[messages.size()];
            String[] contents = new String[messages.size()];
            for (int m = 0; m < roles.length; m++)
            {
                roles[m] = messages.get(m).getRole();
                contents[m] = messages.get(m).getContent();
                if (modelSplits && "system".equals(roles[m]))
                {
                    contents[m] = modelSplitPrompt(contents[m]);
                }
            }
            if (modelSplits && splitAids > 0)
            {
                label += "_aids" + splitAids;
            }
            LlamaSpike.Result r = generate(label, roles, contents,
                    schemaOf(request, modelSplits, modelSplits && splitAids >= 1, modelSplits && splitAids >= 3,
                            splitAids >= 4),
                    maxTokens);
            boolean usable = modelSplits
                    ? evaluateModelSplit(label, chunks[i], r, roster, lang)
                    : evaluateExtraction(label, chunks[i], r, roster);
            if (!usable || "cancelled".equals(r.stop))
            {
                return;
            }
        }
    }

    /**
     * Raw book text to the extractor's line format: one speech or narration segment per line. Uses
     * {@link DialogueSplitter}, or, with the splitter toggle off, the app's own parser with
     * dialogue marks guessed from the text (curly quotes, a paragraph-leading em dash as in
     * Bulgarian, else straight quotes).
     */
    private String segment(String raw, String lang)
    {
        List<String> segments = new ArrayList<>();
        if (newParser)
        {
            for (DialogueSplitter.Segment segment : DialogueSplitter.split(raw, lang))
            {
                segments.add(segment.text);
            }
        }
        else
        {
            char[] marks = dialogueMarks(raw);
            segments = new TextFileRepository(getApplication()).processText(raw, marks[0], marks[1]);
        }
        return String.join("\n", segments);
    }

    /** {opening, closing} dialogue mark guessed from the text, for the app's parser. */
    private static char[] dialogueMarks(String raw)
    {
        // Em dash first: Bulgarian text also uses „…“ for names, whose closing mark is '“'.
        if (raw.startsWith("—") || raw.contains("\n—"))
        {
            return new char[]{'—', '—'};
        }
        if (raw.indexOf('“') >= 0)
        {
            return new char[]{'“', '”'};
        }
        return new char[]{'"', '"'};
    }

    // The three production sentences that assume pre-split input lines, and their no-parser
    // rewordings. Nothing here names a language or a specific quotation style.
    private static final String[][] MODEL_SPLIT_REWORDING = {
            {"Split the CURRENT chunk into ordered, non-overlapping scenes that together cover every input line. ",
                    "Split the CURRENT chunk into ordered, non-overlapping scenes that together cover every entry of the "
                            + "'ner_block' you have already written. "},
            {"Number the current-chunk lines starting at 0 for the FIRST current-chunk line (do NOT count the previous chunk). ",
                    "Scene line numbers are positions in YOUR 'ner_block': its first entry is line 0, the next is line 1, "
                            + "and so on (the previous chunk is not counted). "},
            {"Produce line-by-line speaker attribution for the CURRENT chunk, exactly one entry per current-chunk line, "
                    + "in order. Each entry has 'line' (the input line copied verbatim), ",
                    "The CURRENT chunk is raw book text, in whatever language the book is written. Cut it yourself into "
                            + "SEGMENTS, in reading order, and produce exactly one entry per segment. A segment is one unbroken "
                            + "run of text voiced by a single voice: either narration, or the words one character speaks aloud. "
                            + "Start a new segment every time the text switches between narration and speech - even in the "
                            + "middle of a sentence or paragraph - every time the speaker changes, and at every paragraph break. "
                            + "So speech, then a speech tag such as 'she said', then more speech by the same character is THREE "
                            + "segments: speech, narration, speech. Recognise speech by the conventions of the book's own "
                            + "language and typography (any kind of quotation marks, a dash that opens the speech, and so on); "
                            + "the same mark used as ordinary punctuation does not start speech. Each entry has 'line' (the "
                            + "segment's text copied verbatim, character for character, keeping its own quotation marks or "
                            + "dash; never reword, translate, shorten, merge, skip or repeat text - all the 'line' values "
                            + "joined in order must reproduce the whole current chunk), "},
    };

    private static final String SPLIT_ANCHOR = "does not start speech. Each entry has 'line' (";

    private static final String KIND_WORDING = "Each entry has 'kind' ('speech' when the segment is words a character "
            + "says aloud, 'narration' for everything else, speech tags such as 'she said' included; a segment is never "
            + "both - if it would be, cut it into two), 'line' (";

    // Two typographies on purpose, so the example teaches the cut and not one quotation style.
    private static final String EXAMPLE_WORDING = "EXAMPLES (illustration only, never copy them into the output). "
            + "The paragraph [\"Stay here,\" said Anna, closing the door. \"I will be back.\"] becomes three entries: "
            + "speech [\"Stay here,\"] by Anna; narration [said Anna, closing the door.] by Narrator; speech "
            + "[\"I will be back.\"] by Anna. In a book that opens speech with a dash, the paragraph "
            + "[– Stay here – said Anna. – I will be back.] becomes: speech [– Stay here] by Anna; narration "
            + "[– said Anna.] by Narrator; speech [– I will be back.] by Anna. ";

    /**
     * The production system prompt with only the pre-split-lines sentences reworded, plus the
     * optional aids selected by {@link #splitAids} (1 = the 'kind' field, 2 = also worked examples).
     */
    private String modelSplitPrompt(String system)
    {
        system = rewordForModelSplit(system);
        if (splitAids >= 1)
        {
            String aided = (splitAids >= 2 ? EXAMPLE_WORDING : "") + KIND_WORDING;
            system = system.replace(SPLIT_ANCHOR, "does not start speech. " + aided);
        }
        if (splitAids >= 3)
        {
            for (String[] swap : SCENE_FLAG_REWORDING)
            {
                if (!system.contains(swap[0]))
                {
                    throw new IllegalStateException("extraction prompt no longer contains: " + swap[0]);
                }
                system = system.replace(swap[0], swap[1]);
            }
            if (splitAids >= 4)
            {
                // Aid 4: same flag, written LAST in the entry, so the text is cut and copied first.
                system = system.replace(SCENE_FLAG_REWORDING[4][1],
                        "Each entry ENDS with 'scene_start', written LAST after all its other fields (null, or the "
                                + "scene object described under [scenes] when this segment opens a new scene). Each "
                                + "entry begins with 'kind' (");
            }
        }
        return system;
    }

    // Aid 3: no scene list and no line numbers. A scene is declared on the segment that opens it,
    // so the model never has to count its own entries. Applied AFTER the rewording and aids above.
    private static final String[][] SCENE_FLAG_REWORDING = {
            {"with four sections: 'book_profile', 'cast', 'scene_breakdown' and 'ner_block'.",
                    "with three sections: 'book_profile', 'cast' and 'ner_block'."},
            {"[scene_breakdown] Split the CURRENT chunk into ordered, non-overlapping scenes that together cover every "
                    + "entry of the 'ner_block' you have already written. ",
                    "[scenes] There is NO separate scene list and there are NO line numbers. Scenes are marked inside "
                            + "'ner_block': every entry has 'scene_start', which is either null or a scene object. Put the "
                            + "scene object on the FIRST segment of each scene and null on every other segment; a scene "
                            + "lasts until the next entry whose 'scene_start' is not null. The very first entry of the "
                            + "chunk ALWAYS carries a scene object. "},
            {MODEL_SPLIT_REWORDING[1][1], ""},
            {"Each scene has 'start_line' and 'end_line' (0-based, INCLUSIVE, within the current chunk; a one-line scene has "
                    + "start_line == end_line), 'valence'",
                    "Each scene object has 'valence'"},
            {"Each entry has 'kind' (",
                    "Each entry has 'scene_start' (null, or the scene object described under [scenes] when this segment "
                            + "opens a new scene), 'kind' ("},
    };

    private static String rewordForModelSplit(String system)
    {
        for (String[] swap : MODEL_SPLIT_REWORDING)
        {
            if (!system.contains(swap[0]))
            {
                // The production prompt changed: reword the new sentence here rather than test a stale one.
                throw new IllegalStateException("extraction prompt no longer contains: " + swap[0]);
            }
            system = system.replace(swap[0], swap[1]);
        }
        return system;
    }

    /**
     * The bare JSON Schema inside the request's OpenAI {@code response_format} wrapper.
     * {@code nerFirst} moves {@code ner_block} ahead of {@code scene_breakdown}: when the model cuts
     * the lines itself, scenes can only number lines that are already written.
     */
    private static String schemaOf(GptChatRequest request, boolean nerFirst, boolean kindField, boolean sceneFlag,
                                   boolean sceneFlagLast)
    {
        JsonObject format = new Gson().toJsonTree(request).getAsJsonObject().getAsJsonObject("response_format");
        JsonObject wrapper = format.getAsJsonObject("json_schema");
        JsonObject schema = (wrapper.has("schema") ? wrapper.get("schema") : wrapper).getAsJsonObject();
        if (sceneFlag)
        {
            // The scene object (minus its line range) moves into each ner entry as a nullable
            // FIRST property; the top-level scene list is removed.
            JsonObject rootProps = schema.getAsJsonObject("properties");
            JsonObject scene = rootProps.getAsJsonObject("scene_breakdown").getAsJsonObject("items");
            rootProps.remove("scene_breakdown");
            schema.add("required", without(schema.getAsJsonArray("required"), "scene_breakdown"));
            scene.getAsJsonObject("properties").remove("start_line");
            scene.getAsJsonObject("properties").remove("end_line");
            scene.add("required", without(scene.getAsJsonArray("required"), "start_line", "end_line"));

            JsonArray either = new JsonArray();
            either.add(JsonParser.parseString("{\"type\":\"null\"}"));
            either.add(scene);
            JsonObject sceneStart = new JsonObject();
            sceneStart.add("anyOf", either);

            JsonObject item = rootProps.getAsJsonObject("ner_block").getAsJsonObject("items");
            JsonObject itemProps = new JsonObject();
            JsonArray required = new JsonArray();
            if (!sceneFlagLast)
            {
                itemProps.add("scene_start", sceneStart);
                required.add("scene_start");
            }
            for (Map.Entry<String, JsonElement> e : item.getAsJsonObject("properties").entrySet())
            {
                itemProps.add(e.getKey(), e.getValue());
            }
            required.addAll(item.getAsJsonArray("required"));
            if (sceneFlagLast)
            {
                itemProps.add("scene_start", sceneStart);
                required.add("scene_start");
            }
            item.add("properties", itemProps);
            item.add("required", required);
            nerFirst = false;
        }
        if (kindField)
        {
            // 'kind' goes FIRST in each entry, so the model commits to speech/narration before the text.
            JsonObject item = schema.getAsJsonObject("properties").getAsJsonObject("ner_block").getAsJsonObject("items");
            JsonObject kind = JsonParser.parseString("{\"type\":\"string\",\"enum\":[\"speech\",\"narration\"]}").getAsJsonObject();
            JsonObject itemProps = new JsonObject();
            itemProps.add("kind", kind);
            for (Map.Entry<String, JsonElement> e : item.getAsJsonObject("properties").entrySet())
            {
                itemProps.add(e.getKey(), e.getValue());
            }
            item.add("properties", itemProps);
            JsonArray required = new JsonArray();
            required.add("kind");
            required.addAll(item.getAsJsonArray("required"));
            item.add("required", required);
        }
        if (nerFirst)
        {
            JsonObject properties = schema.getAsJsonObject("properties");
            JsonObject reordered = new JsonObject();
            for (String key : new ArrayList<>(properties.keySet()))
            {
                if (key.equals("scene_breakdown"))
                {
                    reordered.add("ner_block", properties.get("ner_block"));
                }
                if (!key.equals("ner_block"))
                {
                    reordered.add(key, properties.get(key));
                }
            }
            schema.add("properties", reordered);
        }
        return schema.toString();
    }

    private static JsonArray without(JsonArray names, String... drop)
    {
        JsonArray kept = new JsonArray();
        for (JsonElement e : names)
        {
            if (!java.util.Arrays.asList(drop).contains(e.getAsString()))
            {
                kept.add(e);
            }
        }
        return kept;
    }

    /** One completion with a live token counter; saves the reply, raw text and rendered prompt. */
    private LlamaSpike.Result generate(String label, String[] roles, String[] contents, String schema, int maxTok)
    {
        return generate(label, roles, contents, schema, maxTok, SEED);
    }

    private LlamaSpike.Result generate(String label, String[] roles, String[] contents, String schema, int maxTok,
                                       int seed)
    {
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        final long[] clock = {SystemClock.elapsedRealtime(), 0, 0};   // start, last UI update, generation start
        LlamaSpike.Result r = llm.generate(roles, contents, schema, thinking, maxTok, TEMPERATURE, seed,
                (promptDone, promptTotal, generated, piece) -> {
                    long now = SystemClock.elapsedRealtime();
                    if (piece != null)
                    {
                        stream.write(piece, 0, piece.length);
                        if (clock[2] == 0)
                        {
                            clock[2] = now;
                        }
                    }
                    if (now - clock[1] >= 700)
                    {
                        clock[1] = now;
                        if (piece == null)
                        {
                            setLive(String.format(Locale.US, "[%s] reading prompt %d / %d tokens (%.0f s)",
                                    label, promptDone, promptTotal, (now - clock[0]) / 1000.0));
                        }
                        else
                        {
                            String text = new String(stream.toByteArray(), StandardCharsets.UTF_8);
                            double tps = generated * 1000.0 / Math.max(1, now - clock[2]);
                            setLive(String.format(Locale.US, "[%s] %d tokens, %.1f tok/s, %.0f s\n…%s", label,
                                    generated, tps, (now - clock[0]) / 1000.0,
                                    text.substring(Math.max(0, text.length() - 400))));
                        }
                    }
                    return true;
                });
        String suffix = thinking ? "_think" : "";
        write(new File(outDir, label + suffix + ".json"), prettyOrSame(r.content));
        write(new File(outDir, label + suffix + ".raw.txt"), r.raw);
        write(new File(outDir, label + suffix + ".prompt.txt"), r.prompt);
        return r;
    }

    // ---- scoring --------------------------------------------------------------------

    /** Scores one extraction reply, folds its cast into {@code roster}; false = unusable reply. */
    private boolean evaluateExtraction(String label, String chunk, LlamaSpike.Result r, Map<String, String> roster)
    {
        String[] lines = chunk.split("\n", -1);
        JsonObject root = parseObject(r.content);
        if (root == null || !root.has("cast") || !root.has("scene_breakdown") || !root.has("ner_block"))
        {
            report(label, r, "INVALID or incomplete JSON (stop=" + r.stop + ")", false, -1, -1, false, lines.length, -1, -1);
            showText(tail(r.raw, 600));
            return false;
        }
        JsonArray cast = root.getAsJsonArray("cast");
        JsonArray scenes = root.getAsJsonArray("scene_breakdown");
        JsonArray ner = root.getAsJsonArray("ner_block");

        StringBuilder castText = new StringBuilder();
        for (JsonElement e : cast)
        {
            JsonObject c = e.getAsJsonObject();
            String name = str(c, "canonical_name");
            roster.put(name, name + " | " + str(c, "gender") + " | " + str(c, "age"));
            castText.append("\n   ").append(name).append(" (").append(str(c, "gender")).append(", ")
                    .append(str(c, "age")).append(", ").append(str(c, "role")).append(") aliases=")
                    .append(c.has("aliases") ? c.get("aliases") : "[]");
        }

        // Scenes must tile the chunk's lines: start at 0, no gap or overlap, end on the last line.
        boolean coverOk = scenes.size() > 0;
        int expect = 0;
        StringBuilder sceneText = new StringBuilder();
        for (JsonElement e : scenes)
        {
            JsonObject s = e.getAsJsonObject();
            int start = s.get("start_line").getAsInt();
            int end = s.get("end_line").getAsInt();
            if (start != expect || end < start)
            {
                coverOk = false;
            }
            expect = end + 1;
            sceneText.append("\n   lines ").append(start).append("-").append(end).append(": ")
                    .append(str(s, "description")).append(" | cues ").append(cueKeys(s));
        }
        if (expect != lines.length)
        {
            coverOk = false;
        }

        int verbatim = 0;
        StringBuilder nerText = new StringBuilder();
        for (int i = 0; i < ner.size(); i++)
        {
            JsonObject n = ner.get(i).getAsJsonObject();
            String line = str(n, "line");
            if (i < lines.length && line.equals(lines[i]))
            {
                verbatim++;
            }
            nerText.append("\n   ").append(str(n, "canonical_name")).append(" [").append(str(n, "mood")).append("]: ")
                    .append(line.length() > 70 ? line.substring(0, 70) + "…" : line);
        }

        String verdict = String.format(Locale.US,
                "valid JSON, cast %d, scenes %d (cover %s), lines %d → attributed %d, verbatim %d",
                cast.size(), scenes.size(), coverOk ? "OK" : "BROKEN", lines.length, ner.size(), verbatim);
        report(label, r, verdict, true, cast.size(), scenes.size(), coverOk, lines.length, ner.size(), verbatim);
        showText("CAST" + castText + "\nSCENES" + sceneText + "\nLINES" + nerText);
        return true;
    }

    /**
     * Scores a no-parser reply, where the model cut the segments itself. Three questions: did it
     * reproduce the text (nothing reworded, dropped or repeated), did it cut in the right places
     * (compared with a reference split), and do its scenes tile its own segments.
     *
     * <p>The reference is {@link DialogueSplitter}; with the splitter toggle off it is the app's
     * parser applied one paragraph at a time, which inherits that parser's known mistakes (dashes
     * inside speech, straight quotes). Either way the count shows agreement with a deterministic
     * split, not proven correctness.</p>
     */
    private boolean evaluateModelSplit(String label, String chunk, LlamaSpike.Result r, Map<String, String> roster,
                                       String lang)
    {
        JsonObject root = parseObject(r.content);
        boolean sceneFlags = splitAids >= 3;
        if (root == null || !root.has("cast") || !root.has("ner_block")
                || (!sceneFlags && !root.has("scene_breakdown")))
        {
            report(label, r, "INVALID or incomplete JSON (stop=" + r.stop + ")", false, -1, -1, false, -1, -1, -1);
            showText(tail(r.raw, 600));
            return false;
        }
        JsonArray cast = root.getAsJsonArray("cast");
        JsonArray ner = root.getAsJsonArray("ner_block");
        JsonArray scenes = sceneFlags ? scenesFromFlags(ner) : root.getAsJsonArray("scene_breakdown");

        StringBuilder castText = new StringBuilder();
        for (JsonElement e : cast)
        {
            JsonObject c = e.getAsJsonObject();
            String name = str(c, "canonical_name");
            roster.put(name, name + " | " + str(c, "gender") + " | " + str(c, "age"));
            castText.append("\n   ").append(name).append(" (").append(str(c, "gender")).append(", ")
                    .append(str(c, "age")).append(")");
        }

        // Cut positions are measured in the text with whitespace and dialogue marks removed, so a
        // dash or quote placed on either side of a cut does not count as a different cut.
        java.util.Set<Integer> modelCuts = new java.util.HashSet<>();
        StringBuilder joined = new StringBuilder();
        StringBuilder nerText = new StringBuilder();
        for (JsonElement e : ner)
        {
            JsonObject n = e.getAsJsonObject();
            String line = str(n, "line");
            joined.append(bare(line));
            modelCuts.add(joined.length());
            if (n.has("scene_start") && n.get("scene_start").isJsonObject())
            {
                JsonObject s = n.getAsJsonObject("scene_start");
                nerText.append("\n ── SCENE: ").append(str(s, "description")).append(" | pov '")
                        .append(str(s, "pov_character")).append("' | cues ").append(cueKeys(s));
            }
            nerText.append("\n   ").append(str(n, "canonical_name"))
                    .append(n.has("kind") ? " (" + str(n, "kind") + ")" : "").append(": ").append(line);
        }
        boolean reproduced = joined.toString().equals(bare(chunk));

        java.util.Set<Integer> referenceCuts = new java.util.HashSet<>();
        int offset = 0;
        if (newParser)
        {
            for (DialogueSplitter.Segment segment : DialogueSplitter.split(chunk, lang))
            {
                offset += bare(segment.text).length();
                referenceCuts.add(offset);
            }
        }
        else
        {
            char[] marks = dialogueMarks(chunk);
            TextFileRepository parser = new TextFileRepository(getApplication());
            for (String paragraph : chunk.split("\n"))
            {
                for (String segment : parser.processText(paragraph, marks[0], marks[1]))
                {
                    offset += bare(segment).length();
                    referenceCuts.add(offset);
                }
            }
        }
        int matching = 0;
        for (Integer cut : modelCuts)
        {
            if (referenceCuts.contains(cut))
            {
                matching++;
            }
        }

        boolean coverOk = scenes.size() > 0;
        int expect = 0;
        StringBuilder sceneText = new StringBuilder();
        for (JsonElement e : scenes)
        {
            JsonObject s = e.getAsJsonObject();
            int start = s.get("start_line").getAsInt();
            int end = s.get("end_line").getAsInt();
            if (start != expect || end < start)
            {
                coverOk = false;
            }
            expect = end + 1;
            sceneText.append("\n   segments ").append(start).append("-").append(end).append(": ").append(str(s, "description"));
        }
        if (expect != ner.size())
        {
            coverOk = false;
        }

        String verdict = String.format(Locale.US,
                "NO PARSER: text reproduced %s, model made %d segments vs %d in the reference, %d cuts agree; "
                        + "cast %d, scenes %d (cover %s)",
                reproduced ? "YES" : "NO", ner.size(), referenceCuts.size(), matching,
                cast.size(), scenes.size(), coverOk ? "OK" : "BROKEN");
        // CSV columns reused: lines = reference segments, ner_lines = model segments, verbatim = agreeing cuts.
        report(label, r, verdict, true, cast.size(), scenes.size(), coverOk, referenceCuts.size(), ner.size(), matching);
        showText("CAST" + castText + "\nSCENES" + sceneText + "\nSEGMENTS" + nerText);
        return true;
    }

    /**
     * Scene ranges derived from per-segment {@code scene_start} flags: a scene runs from its
     * flagged segment to the one before the next flag. If the first segment carries no flag the
     * first range starts late, so the cover check fails, as it should.
     */
    private static JsonArray scenesFromFlags(JsonArray ner)
    {
        JsonArray scenes = new JsonArray();
        JsonObject open = null;
        for (int i = 0; i < ner.size(); i++)
        {
            JsonObject n = ner.get(i).getAsJsonObject();
            if (n.has("scene_start") && n.get("scene_start").isJsonObject())
            {
                if (open != null)
                {
                    open.addProperty("end_line", i - 1);
                }
                open = n.getAsJsonObject("scene_start").deepCopy();
                open.addProperty("start_line", i);
                scenes.add(open);
            }
        }
        if (open != null)
        {
            open.addProperty("end_line", ner.size() - 1);
        }
        return scenes;
    }

    /** Text without whitespace, quotation marks or dashes. */
    private static String bare(String s)
    {
        return s.replaceAll("[\\s\"“”„«»—–-]", "");
    }

    private static String cueKeys(JsonObject scene)
    {
        List<String> keys = new ArrayList<>();
        if (scene.has("sound_cues") && scene.get("sound_cues").isJsonArray())
        {
            for (JsonElement cue : scene.getAsJsonArray("sound_cues"))
            {
                keys.add(str(cue.getAsJsonObject(), "key"));
            }
        }
        return keys.toString();
    }

    private static String str(JsonObject o, String key)
    {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static JsonObject parseObject(String json)
    {
        try
        {
            JsonElement e = JsonParser.parseString(json);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private String prettyOrSame(String json)
    {
        JsonObject o = parseObject(json);
        return o == null ? json : pretty.toJson(o);
    }

    private static String tail(String s, int n)
    {
        return s.length() <= n ? s : "…" + s.substring(s.length() - n);
    }

    // ---- reporting --------------------------------------------------------------------

    private void report(String label, LlamaSpike.Result r, String verdict, boolean jsonOk, int cast, int scenes,
                        boolean coverOk, int lines, int ner, int verbatim)
    {
        String mem = memory();
        String line = String.format(Locale.US,
                "[%s%s] prompt %d tok in %.1f s (%.0f tok/s), reply %d tok in %.1f s (%.1f tok/s), stop=%s %s\n   → %s",
                label, thinking ? " +thinking" : "", r.promptTokens, r.promptMs / 1000.0, r.promptTokensPerSec(),
                r.genTokens, r.genMs / 1000.0, r.genTokensPerSec(), r.stop, mem, verdict);
        post(line);

        File csv = new File(outDir, "results.csv");
        boolean header = !csv.exists();
        try (PrintWriter w = new PrintWriter(new FileWriter(csv, true)))
        {
            if (header)
            {
                w.println("model,threads,ctx,thinking,device,case,prompt_tokens,gen_tokens,prompt_ms,gen_ms,"
                        + "prompt_tps,gen_tps,stop,json_ok,cast,scenes,scene_cover_ok,lines,ner_lines,verbatim,memory");
            }
            w.println(String.format(Locale.US, "%s,%d,%d,%b,%s %s,%s,%d,%d,%d,%d,%.1f,%.2f,%s,%b,%d,%d,%b,%d,%d,%d,\"%s\"",
                    modelName, threads, contextTokens, thinking, android.os.Build.MANUFACTURER, android.os.Build.MODEL,
                    label, r.promptTokens, r.genTokens, r.promptMs, r.genMs, r.promptTokensPerSec(),
                    r.genTokensPerSec(), r.stop, jsonOk, cast, scenes, coverOk, lines, ner, verbatim, mem));
        }
        catch (IOException e)
        {
            Log.w(TAG, "CSV append failed", e);
        }
    }

    private static void write(File file, String text)
    {
        try (FileOutputStream out = new FileOutputStream(file))
        {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException e)
        {
            Log.w(TAG, "write failed: " + file, e);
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

    private void setLive(String message)
    {
        main.post(() -> live.setText(message));
    }

    private void post(String message)
    {
        Log.i(TAG, message);
        main.post(() -> {
            TextView tv = new TextView(this);
            tv.setText(message);
            tv.setTextIsSelectable(true);
            int pad = (int) (8 * getResources().getDisplayMetrics().density);
            tv.setPadding(0, pad, 0, 0);
            results.addView(tv);
        });
    }

    /** Detail block: on screen in small type, and to logcat line by line. */
    private void showText(String text)
    {
        for (String l : text.split("\n"))
        {
            Log.i(TAG, l);
        }
        main.post(() -> {
            TextView tv = new TextView(this);
            tv.setText(text);
            tv.setTextSize(12);
            tv.setTextIsSelectable(true);
            results.addView(tv);
        });
    }

    @Override
    protected void onDestroy()
    {
        super.onDestroy();
        LlamaSpike.cancel();
        spikeExecutor.execute(() -> {
            if (llm != null)
            {
                llm.close();
                llm = null;
            }
        });
        spikeExecutor.shutdown();
    }
}
