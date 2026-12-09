package com.nimbusbg.bgtts;

import android.content.res.AssetManager;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * bgmtts2 0.4.1 ("Глас БГ", MIT): Bulgarian text-to-speech with five voices, on the phone's CPU.
 * Text → normalisation → neural stress marks → IPA → {@code text.onnx} (durations + hidden states)
 * → {@code decoder.onnx} (24 kHz audio) → de-esser, loudness gain, sentence trim + end pause.
 * A 1:1 port of the Python package's {@code TTS.synth} at its defaults (speed 1.0, word gap 1).
 *
 * <p>NOT thread-safe: confine an instance to one thread. {@link #close()} frees the three ONNX
 * sessions.</p>
 */
public final class BgTtsEngine implements Closeable
{
    public static final int SAMPLE_RATE = BgDsp.SR;

    /** The model's voice names, index = its voice input: three women, two men. */
    public static final List<String> VOICES = Collections.unmodifiableList(Arrays.asList(
            "woman", "man", "woman2", "man2", "woman3"));

    /** The ONNX graphs a model folder must hold (the full-precision set: 45 MB voice + 18 MB stress). */
    public static final List<String> MODEL_FILES = Collections.unmodifiableList(Arrays.asList(
            "text.onnx", "decoder.onnx", "stress_small.onnx"));

    private static final Pattern VTAG = Py.re("\\[\\s*(мъж2|жена2|жена3|man2|woman2|woman3|мъжки|мъж|man|женски|жена"
            + "|woman)\\s*\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern WS = Py.re("\\s+");
    private static final Pattern SENTENCE = Py.re("[^.!?…]+[.!?…]*[\\\"»“”]?\\s*");
    private static final int WORD_GAP = 1;

    private final BgData data;
    private final BgNormalizer normalizer;
    private final BgText text;
    private final BgStress stress;
    private OnnxModel textModel;
    private OnnxModel decoder;
    private OnnxModel stressModel;
    private final long space;
    private final Set<Long> punct = new HashSet<>();

    BgTtsEngine(BgData data, OnnxModel textModel, OnnxModel decoder, OnnxModel stressModel)
    {
        this.data = data;
        this.normalizer = new BgNormalizer(data);
        this.text = new BgText(data, normalizer);
        this.stress = new BgStress(data, text);
        this.textModel = textModel;
        this.decoder = decoder;
        this.stressModel = stressModel;
        this.space = data.symbols.get(' ');
        for (char c : ".,!?;:—…\"'«»“”–()".toCharArray())
        {
            Integer id = data.symbols.get(c);
            if (id != null)
            {
                punct.add((long) id);
            }
        }
    }

    /** True when {@code dir} holds every file of {@link #MODEL_FILES}, non-empty. */
    public static boolean looksLikeModelDir(File dir)
    {
        if (dir == null || !dir.isDirectory())
        {
            return false;
        }
        for (String f : MODEL_FILES)
        {
            File file = new File(dir, f);
            if (!file.isFile() || file.length() == 0)
            {
                return false;
            }
        }
        return true;
    }

    /** Loads the data tables shipped in this module's assets (about 1.5 MB of text; load once). */
    public static BgData loadData(AssetManager assets) throws IOException
    {
        return BgData.load(name -> assets.open(BgData.ASSET_DIR + "/" + name));
    }

    /**
     * Loads the three graphs from {@code dir} on the APK's ONNX Runtime. Throws when the device is
     * unsupported ({@link BgTtsSupport}), a file is missing, or ONNX Runtime refuses a graph.
     */
    public static BgTtsEngine load(File dir, int threads, BgData data)
    {
        return load(dir, threads, data, NativeOnnxModel.FACTORY);
    }

    /** {@link #load(File, int, BgData)} on any ONNX implementation (a PC harness, tests). */
    public static BgTtsEngine load(File dir, int threads, BgData data, OnnxModel.Factory factory)
    {
        if (!looksLikeModelDir(dir))
        {
            throw new IllegalArgumentException("not a bgmtts2 model folder: " + dir);
        }
        OnnxModel t = null;
        OnnxModel d = null;
        OnnxModel s = null;
        try
        {
            t = factory.open(new File(dir, MODEL_FILES.get(0)).getAbsolutePath(), threads);
            d = factory.open(new File(dir, MODEL_FILES.get(1)).getAbsolutePath(), threads);
            s = factory.open(new File(dir, MODEL_FILES.get(2)).getAbsolutePath(), threads);
            return new BgTtsEngine(data, t, d, s);
        }
        catch (RuntimeException e)
        {
            for (OnnxModel m : new OnnxModel[]{t, d, s})
            {
                if (m != null)
                {
                    m.close();
                }
            }
            throw e;
        }
    }

    /** tts._voice: index of a voice name (English or Bulgarian), or -1. */
    public static int voiceIndex(String name)
    {
        if (name == null)
        {
            return -1;
        }
        String n = name.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        switch (n)
        {
            case "man":
            case "мъж":
            case "мъжки":
            case "male":
            case "m":
                return 1;
            case "woman":
            case "жена":
            case "женски":
            case "female":
            case "f":
                return 0;
            case "woman2":
            case "жена2":
            case "f2":
                return 2;
            case "man2":
            case "мъж2":
            case "m2":
                return 3;
            case "woman3":
            case "жена3":
            case "f3":
                return 4;
            default:
                return -1;
        }
    }

    /**
     * {@code text} with every voice tag ({@code [мъж]}, {@code [woman2]}, …) reduced to its bare word, so
     * {@link #synthesize} speaks the whole text in ONE voice. For text the caller did not write (a book's
     * line): a bracketed "[man]" in it must never switch the character's voice.
     */
    public static String withoutVoiceTags(String text)
    {
        return text == null ? null : Py.sub(VTAG, text, m -> " " + m.group(1) + " ");
    }

    /** The text with a grave accent after every stressed vowel (TTS.stress_text). */
    public String stressText(String input)
    {
        BgStress.Prepared p = stress.prepare(input);
        List<int[]> preds = new ArrayList<>();
        for (BgStress.Features f : p.features)
        {
            preds.add(f == null ? null : predict(f));
        }
        return BgStress.finish(p, preds);
    }

    private int[] predict(BgStress.Features f)
    {
        int t = f.ids.length;
        long[] att = new long[t];
        Arrays.fill(att, 1L);
        OnnxModel.Tensor[] out = stressModel.run(
                new String[]{"ids", "att", "tok_word", "chars", "vpos", "vmask", "cap"},
                new OnnxModel.Tensor[]{
                        OnnxModel.Tensor.ofLongs(f.ids, 1, t),
                        OnnxModel.Tensor.ofLongs(att, 1, t),
                        OnnxModel.Tensor.ofLongs(f.tokWord, 1, t),
                        OnnxModel.Tensor.ofLongs(f.chars, f.nw, f.l),
                        OnnxModel.Tensor.ofLongs(f.vpos, f.nw, f.v),
                        OnnxModel.Tensor.ofBools(f.vmask, f.nw, f.v),
                        OnnxModel.Tensor.ofFloats(f.cap, f.nw)},
                new String[]{"logits"});
        float[] lg = out[0].floats;
        int[] k = new int[f.nw];
        for (int w = 0; w < f.nw; w++)
        {
            int best = 0;
            for (int v = 1; v < f.v; v++)
            {
                if (lg[w * f.v + v] > lg[w * f.v + best])
                {
                    best = v;
                }
            }
            k[w] = best;
        }
        return k;
    }

    /** The IPA the voice model reads for already-stressed text (TTS.ipa without the stress pass). */
    String ipa(String stressedText)
    {
        return text.textToIpa(stressedText);
    }

    /** tts._sentences: sentences of at least 20 characters (shorter ones join the next). */
    static List<String> sentences(String text)
    {
        String s = Py.strip(Py.sub(WS, text, " "));
        List<String> out = new ArrayList<>();
        String cur = "";
        Matcher m = SENTENCE.matcher(s);
        while (m.find())
        {
            cur = Py.strip(cur + " " + m.group());
            if (cur.length() >= 20)
            {
                out.add(cur);
                cur = "";
            }
        }
        if (!cur.isEmpty())
        {
            out.add(cur);
        }
        return out;
    }

    /** One synthesis job: a sentence and its voice. */
    static final class Job
    {
        final String sentence;
        final int voice;

        Job(String sentence, int voice)
        {
            this.sentence = sentence;
            this.voice = voice;
        }
    }

    /** The sentences TTS.synth voices, with their voices (voice tags in the text switch it). */
    List<Job> jobs(String input, int voice)
    {
        List<Object[]> segs = new ArrayList<>();
        int v = voice;
        int last = 0;
        Matcher m = VTAG.matcher(input);
        while (m.find())
        {
            segs.add(new Object[]{v, input.substring(last, m.start())});
            v = voiceIndex(m.group(1));
            last = m.end();
        }
        segs.add(new Object[]{v, input.substring(last)});
        List<Job> jobs = new ArrayList<>();
        for (Object[] seg : segs)
        {
            String s = (String) seg[1];
            if (Py.strip(s).isEmpty())
            {
                continue;
            }
            String alone = BgNormalizer.aloneText(s);
            if (alone != null && !alone.isEmpty())
            {
                s = alone;
            }
            s = stressText(Py.strip(s));
            for (String x : sentences(s))
            {
                jobs.add(new Job(x, (Integer) seg[0]));
            }
        }
        return jobs;
    }

    /** Symbol ids of one stressed sentence: 0, then each IPA char the model knows ('-' read as a space). */
    long[] symbolIds(String stressedSentence)
    {
        String ipa = text.textToIpa(stressedSentence).replace("-", " ");
        List<Long> ids = new ArrayList<>();
        ids.add(0L);
        for (int i = 0; i < ipa.length(); i++)
        {
            Integer id = data.symbols.get(ipa.charAt(i));
            if (id != null)
            {
                ids.add((long) id);
            }
        }
        long[] a = new long[ids.size()];
        for (int i = 0; i < a.length; i++)
        {
            a[i] = ids.get(i);
        }
        return a;
    }

    /**
     * Synthesizes {@code text} with voice {@code voice} (an index into {@link #VOICES}) to 24 kHz mono
     * float audio. Every sentence ends with its pause (0.65 s; 0.8 s after ? and !; 1.05 s after …).
     */
    public float[] synthesize(String input, int voice)
    {
        if (voice < 0 || voice >= VOICES.size())
        {
            throw new IllegalArgumentException("voice index " + voice);
        }
        List<float[]> parts = new ArrayList<>();
        int total = 0;
        for (Job job : jobs(input, voice))
        {
            float[] w = sentence(job.sentence, job.voice);
            parts.add(w);
            total += w.length;
        }
        float[] out = new float[total];
        int at = 0;
        for (float[] p : parts)
        {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    /** tts._sentence at speed 1.0 with the default end pause. */
    private float[] sentence(String s, int vi)
    {
        long[] ids = symbolIds(s);
        int l = ids.length;
        long[] voice = {vi};
        OnnxModel.Tensor[] te = textModel.run(new String[]{"tokens", "voice"},
                new OnnxModel.Tensor[]{OnnxModel.Tensor.ofLongs(ids, 1, l), OnnxModel.Tensor.ofLongs(voice, 1)},
                new String[]{"dur", "h", "t_en"});
        int[] d = BgDsp.frames(ids, te[0].floats, 1.0, WORD_GAP, space, punct);
        int t = 0;
        for (int x : d)
        {
            t += x;
        }
        float[] aln = new float[l * t];
        int frame = 0;
        for (int i = 0; i < l; i++)
        {
            for (int j = 0; j < d[i]; j++)
            {
                aln[i * t + frame++] = 1f;
            }
        }
        OnnxModel.Tensor[] wav = decoder.run(new String[]{"h", "t_en", "aln", "voice"},
                new OnnxModel.Tensor[]{te[1], te[2], OnnxModel.Tensor.ofFloats(aln, 1, l, t),
                        OnnxModel.Tensor.ofLongs(voice, 1)},
                new String[]{"wav"});
        float[] w = BgDsp.gain(BgDsp.deEss(wav[0].floats), vi);
        w = Arrays.copyOf(w, Math.max(0, w.length - 50));
        return BgDsp.pauseFit(w, s, 1.0, null);
    }

    @Override
    public void close()
    {
        for (OnnxModel m : new OnnxModel[]{textModel, decoder, stressModel})
        {
            if (m != null)
            {
                m.close();
            }
        }
        textModel = null;
        decoder = null;
        stressModel = null;
    }

    /** For tests: the frontend pieces without the graphs. */
    static BgTtsEngine frontendOnly(BgData data)
    {
        return new BgTtsEngine(data, null, null, null);
    }

    Map<Character, Integer> symbols()
    {
        return data.symbols;
    }
}
