package com.nimbusbg.soundgen;

import com.google.ai.edge.litert.Accelerator;
import com.google.ai.edge.litert.CompiledModel;
import com.google.ai.edge.litert.LiteRtException;
import com.google.ai.edge.litert.TensorBuffer;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.BufferedOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stable Audio 3 small-sfx text-to-audio on the CPU through the official LiteRT rung models
 * (stabilityai/stable-audio-3-optimized, tflite/): T5Gemma encoder -> rung DiT (rectified-flow pingpong
 * sampler, cfg 1) -> SAME-S rung decoder -> 44.1 kHz stereo float audio.
 *
 * A Java port of the official scripts/sa3_tflite.py + rung_dit.py + rung_decoder.py, mirrored 1:1 by the
 * PC reference (sa3spike/pc_reference/sa3_port_ref.py) including the SplitMix64/Box-Muller noise, so
 * PARITY prints comparable numbers on both. Tensor names/shapes were dumped from the real files; buffers
 * are bound by NAME, never by position.
 *
 * A batch runs STAGE-MAJOR: each model is opened once, used for every request and closed before the
 * next one opens, so peak RAM is the largest single model and nothing heavy stays resident between
 * calls. NOT thread-safe: confine an instance to one thread.
 */
public final class Sa3Engine implements AutoCloseable {
    public interface Log { void line(String s); }

    public enum Stage { TEXT, DIFFUSION, DECODE }

    /**
     * Called on the generating thread as each unit of work starts. During DIFFUSION {@code step} is the
     * 1-based sampler step now starting, of {@code steps}; TEXT and DECODE are one unit per request and
     * report 0 of 0. {@code requestIndex} is 0-based.
     */
    public interface Progress {
        void onStage(Stage stage, int requestIndex, int requestCount, int step, int steps);
    }

    /** One clip: the same prompt, seconds and seed always render the same audio on a given device. */
    public static final class Request {
        public final String prompt;
        public final float seconds;
        public final long seed;

        public Request(String prompt, float seconds, long seed) {
            this.prompt = prompt;
            this.seconds = seconds;
            this.seed = seed;
        }
    }

    public static final int SR = 44100;
    static final int SPL = 4096, TOK = 256, DIM = 768, MEM = 64, CH = 256, GC = 6144;
    static final int[] DIT_RUNGS = {8, 48, 96, 192, 416, 704, 1056, 1292};
    static final int[] DEC_RUNGS = {2, 4, 8, 12, 16, 32, 64, 128, 256};
    static final int DEC_TRIM = 16, STITCH_TRIM = 8;   // as rung_decoder.py: step uses trim, stitch uses TRIM
    static final String T5 = "t5gemma/encoder_fp16.tflite", DIT = "sa3-sm-sfx/dit_w8a8.tflite",
            DEC = "same-s/dec_w8a8.tflite", TOKENIZER = "tokenizer.model";
    /** The model files, relative to the model directory. */
    public static final String[] FILES = {TOKENIZER, T5, DIT, DEC};

    private final File dir;
    private final int threads;
    private final Log log;
    private GemmaTokenizer tokenizer;
    private boolean closed;

    public Sa3Engine(File modelDir, int threads, Log log) {
        this.dir = modelDir;
        this.threads = threads;
        this.log = log;
    }

    /** Latent frames for a clip length: one latent is 4096 samples at 44.1 kHz. */
    public static int latents(float seconds) { return Math.max(1, (int) Math.ceil(seconds * SR / (double) SPL)); }

    /** The smallest DiT rung that holds L latents; a length between rungs pays for the whole rung. */
    public static int ditRung(int L) {
        for (int r : DIT_RUNGS) if (r >= L) return r;
        throw new IllegalArgumentException("length " + L + " exceeds the largest DiT rung (2 min)");
    }

    /** The {@link #FILES} absent from the model directory, space-separated; empty when all are there. */
    public String missingFiles() {
        StringBuilder sb = new StringBuilder();
        for (String f : FILES) if (!new File(dir, f).isFile()) sb.append(' ').append(f);
        return sb.toString().trim();
    }

    /** Nothing heavy is resident between calls; this drops the tokenizer and refuses further work. */
    @Override
    public void close() {
        closed = true;
        tokenizer = null;
    }

    // ───────────────────────── batch generation ─────────────────────────
    /**
     * Renders every request, stage-major. Returns, per request and in order, {@code [2][round(seconds *
     * 44100)]} floats (stereo, nominally within -1..1). Each request draws its noise from its own
     * {@code Noise(seed)} - x0, then one draw per step - so a clip does not depend on its batch.
     */
    public List<float[][]> generateBatch(List<Request> requests, int steps, Progress progress) throws Exception {
        if (closed) throw new IllegalStateException("engine is closed");
        if (steps < 1) throw new IllegalArgumentException("steps must be >= 1");
        final int count = requests.size();
        final List<float[][]> clips = new ArrayList<>(count);
        if (count == 0) return clips;
        // Every length is checked here, before the first (largest) model is opened.
        final int[] lens = new int[count];
        for (int i = 0; i < count; i++) {
            Request r = requests.get(i);
            if (!(r.seconds > 0)) throw new IllegalArgumentException("request " + i + ": seconds must be > 0");
            lens[i] = latents(r.seconds);
            ditRung(lens[i]);
        }
        log.line(String.format(Locale.US, "── generate  %d clip(s)  steps=%d  threads=%d", count, steps, threads));
        for (int i = 0; i < count; i++) {
            Request r = requests.get(i);
            log.line(String.format(Locale.US, "  #%d  \"%s\"  %.2fs  L=%d (DiT rung %d)  seed=%d",
                    i + 1, r.prompt, r.seconds, lens[i], ditRung(lens[i]), r.seed));
        }
        long tAll = System.nanoTime();

        // 1. T5Gemma: every prompt
        Stats.resetPeak();
        long t0 = System.nanoTime();
        final int[][] toks = new int[count][];
        for (int i = 0; i < count; i++) toks[i] = tokenizer().encode(requests.get(i).prompt);
        final float[][] t5h = new float[count][], t5m = new float[count][TOK];
        try (TextEncoder enc = new TextEncoder(threads)) {
            for (int i = 0; i < count; i++) {
                if (progress != null) progress.onStage(Stage.TEXT, i, count, 0, 0);
                t5h[i] = enc.encode(toks[i], t5m[i]);
            }
        }
        double t5ms = ms(t0);
        log.line(String.format(Locale.US, "[1/3] T5Gemma  %d prompt(s)  %.0f ms   %s", count, t5ms, Stats.mem()));

        // 2. DiT: every clip, each on its own rung
        Stats.resetPeak();
        t0 = System.nanoTime();
        final float[][] lats = new float[count][];
        final float[] sig = schedule(steps);
        double loadMs, sampleMs;
        try (Dit dit = new Dit(threads)) {
            loadMs = ms(t0);
            long ts = System.nanoTime();
            for (int i = 0; i < count; i++) {
                Request r = requests.get(i);
                final int L = lens[i];
                Noise noise = new Noise(r.seed);
                float[] x = noise.gauss(CH * L);
                dit.bind(L, t5h[i], t5m[i], r.seconds);
                long tClip = System.nanoTime();
                StringBuilder per = new StringBuilder();
                for (int s = 0; s < steps; s++) {
                    if (progress != null) progress.onStage(Stage.DIFFUSION, i, count, s + 1, steps);
                    long tStep = System.nanoTime();
                    float tc = sig[s], tn = sig[s + 1];
                    float[] v = dit.forward(x, tc);
                    float[] den = new float[x.length];
                    for (int k = 0; k < x.length; k++) den[k] = x[k] - tc * v[k];
                    if (s < steps - 1 && tn > 0) {
                        float[] n = noise.gauss(CH * L);
                        for (int k = 0; k < x.length; k++) x[k] = (1 - tn) * den[k] + tn * n[k];
                    } else {
                        x = den;
                    }
                    per.append(String.format(Locale.US, "%.0f ", ms(tStep)));
                }
                if (!finite(x)) throw new IllegalStateException("DiT produced NaN/Inf latents (request " + i + ")");
                lats[i] = x;
                t5h[i] = null;
                double clipMs = ms(tClip);
                log.line(String.format(Locale.US, "  #%d  DiT sample %.0f ms (%.0f ms/step: %s)",
                        i + 1, clipMs, clipMs / steps, per.toString().trim()));
            }
            sampleMs = ms(ts);
        }
        log.line(String.format(Locale.US, "[2/3] DiT  load %.0f ms  sample %.0f ms   %s", loadMs, sampleMs, Stats.mem()));

        // 3. Decoder: every clip
        Stats.resetPeak();
        t0 = System.nanoTime();
        double audioSeconds = 0;
        try (Decoder dec = new Decoder(threads)) {
            for (int i = 0; i < count; i++) {
                if (progress != null) progress.onStage(Stage.DECODE, i, count, 0, 0);
                Request r = requests.get(i);
                final int L = lens[i];
                long tClip = System.nanoTime();
                float[] lat = lats[i];
                int decL = L % 2 == 0 ? L : L + 1;             // SAME-S needs even L: repeat the last latent
                float[] dl = lat;
                if (decL != L) {
                    dl = new float[CH * decL];
                    for (int c = 0; c < CH; c++) {
                        System.arraycopy(lat, c * L, dl, c * decL, L);
                        dl[c * decL + L] = lat[c * L + L - 1];
                    }
                }
                float[][] full = dec.decode(dl, decL);
                lats[i] = null;
                int n = Math.min((int) Math.round(r.seconds * SR), L * SPL);
                float[][] audio = {Arrays.copyOf(full[0], n), Arrays.copyOf(full[1], n)};
                double peak = 0, rms = 0;
                for (float[] ch : audio) for (float v : ch) { peak = Math.max(peak, Math.abs(v)); rms += v * (double) v; }
                rms = Math.sqrt(rms / (2.0 * n));
                log.line(String.format(Locale.US, "  #%d  decode %.0f ms   peak %.3f rms %.4f", i + 1, ms(tClip), peak, rms));
                clips.add(audio);
                audioSeconds += r.seconds;
            }
        }
        double decMs = ms(t0);
        log.line(String.format(Locale.US, "[3/3] Decoder  %.0f ms   %s", decMs, Stats.mem()));

        double total = ms(tAll) / 1000.0;
        log.line(String.format(Locale.US, "done  %.2f s wall -> %.2f s audio -> %.2fx realtime   (T5 %.0f | DiT load %.0f + sample %.0f | dec %.0f ms)",
                total, audioSeconds, audioSeconds / total, t5ms, loadMs, sampleMs, decMs));
        return clips;
    }

    // ───────────────────────── PARITY (same lines as sa3_port_ref.py parity) ─────────────────────────
    /**
     * Deterministic single forwards for comparison with the PC reference. Besides the log lines it
     * writes parity_dit_v.f32 and parity_dec.f32 into the existing folder {@code <modelDir>/../out}.
     */
    public void parity(int threads) throws Exception {
        if (closed) throw new IllegalStateException("engine is closed");
        log.line("── parity (compare with the PC reference)");
        Stats.resetPeak();
        int[] toks = tokenizer().encode("Heavy rain on a tin roof, distant thunder");
        StringBuilder sb = new StringBuilder("  tokens: [");
        for (int i = 0; i < toks.length; i++) sb.append(i == 0 ? "" : ", ").append(toks[i]);
        log.line(sb.append(']').toString());
        float[] m = new float[TOK];
        long t0 = System.nanoTime();
        float[] h;
        try (TextEncoder enc = new TextEncoder(threads)) {
            h = enc.encode(toks, m);
        }
        log.line(stats("t5_hidden", h) + String.format(Locale.US, "   (%.0f ms)", ms(t0)));
        int L = 96;
        t0 = System.nanoTime();
        try (Dit dit = new Dit(threads)) {
            dit.bind(L, h, m, 10f);
            log.line(String.format(Locale.US, "  dit load %.0f ms", ms(t0)));
            log.line(stats("gcond(10,0.5)", dit.gcond(0.5f)));
            float[] x = new float[CH * L];
            for (int i = 0; i < x.length; i++) x[i] = (float) Math.sin(0.01 * i);
            t0 = System.nanoTime();
            float[] v = dit.forward(x, 0.5f);
            log.line(stats("dit_v(s96,t=0.5)", v) + String.format(Locale.US, "   (%.0f ms)", ms(t0)));
            dump("parity_dit_v.f32", v);
        }
        float[] lat = new float[CH * 64];
        for (int i = 0; i < lat.length; i++) lat[i] = (float) (0.5 * Math.cos(0.003 * i));
        try (Decoder dec = new Decoder(threads)) {
            t0 = System.nanoTime();
            float[][] y = dec.run(lat, 64, 64);
            float[] flat = new float[2 * y[0].length];
            System.arraycopy(y[0], 0, flat, 0, y[0].length);
            System.arraycopy(y[1], 0, flat, y[0].length, y[1].length);
            log.line(stats("dec(s64)", flat) + String.format(Locale.US, "   (%.0f ms)", ms(t0)));
            dump("parity_dec.f32", flat);
        }
        log.line(stats("noise(seed=42,first 8)", new Noise(42).gauss(8)));
        log.line("  " + Stats.mem());
    }

    // ───────────────────────── models ─────────────────────────
    private GemmaTokenizer tokenizer() throws IOException {
        if (tokenizer == null) tokenizer = new GemmaTokenizer(new File(dir, TOKENIZER));
        return tokenizer;
    }

    private CompiledModel open(String rel, int threads) throws LiteRtException {
        String path = new File(dir, rel).getAbsolutePath();
        CompiledModel.Options o = new CompiledModel.Options(Accelerator.CPU);
        o.setCpuOptions(new CompiledModel.CpuOptions(threads, null, path + ".xnnwc"));
        return CompiledModel.create(path, o);
    }

    /** T5Gemma text encoder, opened once for a whole batch. */
    private final class TextEncoder implements AutoCloseable {
        static final String SIG = "serving_default";
        final CompiledModel m;
        final Map<String, TensorBuffer> in = new HashMap<>(), out = new HashMap<>();

        TextEncoder(int threads) throws LiteRtException {
            m = open(T5, threads);
            try {
                in.put("args_0", m.createInputBuffer("args_0", SIG));    // ids
                in.put("args_1", m.createInputBuffer("args_1", SIG));    // mask
                out.put("output_0", m.createOutputBuffer("output_0", SIG));
            } catch (LiteRtException | RuntimeException e) {
                close();
                throw e;
            }
        }

        /** ids -> T5Gemma last hidden [1,256,768]; fills mask (1 for real tokens). Truncates at 256 tokens. */
        float[] encode(int[] toks, float[] maskOut) throws LiteRtException {
            int[] ids = new int[TOK], mask = new int[TOK];
            for (int i = 0; i < Math.min(TOK, toks.length); i++) { ids[i] = toks[i]; mask[i] = 1; maskOut[i] = 1f; }
            in.get("args_0").writeInt(ids);
            in.get("args_1").writeInt(mask);
            m.run(in, out, SIG);
            float[] h = out.get("output_0").readFloat();
            if (h.length != TOK * DIM) throw new IllegalStateException("T5 output size " + h.length);
            return h;
        }

        @Override public void close() {
            for (TensorBuffer b : in.values()) b.close();
            for (TensorBuffer b : out.values()) b.close();
            m.close();
        }
    }

    /**
     * RungDiT port: smallest rung R >= L, pad keys masked out of self-attention (exact at length L).
     * Opened once for a batch; {@link #bind} points it at one request. Buffers are created per rung
     * signature on first use and kept until close.
     */
    private final class Dit implements AutoCloseable {
        final CompiledModel m;
        /** rung R -> {inputs, outputs} of signature "s"+R. */
        final Map<Integer, Map<String, TensorBuffer>[]> rungs = new HashMap<>();
        final Map<String, TensorBuffer> gIn = new HashMap<>(), gOut = new HashMap<>();
        /** t -> gcond for the BOUND request only (gcond also depends on its seconds). */
        final Map<Float, float[]> gcCache = new HashMap<>();
        int L, R;
        String sig;
        float seconds;
        Map<String, TensorBuffer> in, out;

        Dit(int threads) throws LiteRtException {
            m = open(DIT, threads);
            try {
                gIn.put("args_0", m.createInputBuffer("args_0", "gcond"));   // seconds
                gIn.put("args_1", m.createInputBuffer("args_1", "gcond"));   // t
                gOut.put("output_0", m.createOutputBuffer("output_0", "gcond"));
            } catch (LiteRtException | RuntimeException e) {
                close();
                throw e;
            }
        }

        /** Selects the request to sample: every conditioning input of its rung is rewritten. */
        @SuppressWarnings("unchecked")
        void bind(int L, float[] t5h, float[] t5m, float seconds) throws LiteRtException {
            this.L = L;
            this.R = ditRung(L);
            this.sig = "s" + R;
            this.seconds = seconds;
            gcCache.clear();
            Map<String, TensorBuffer>[] b = rungs.get(R);
            if (b == null) {
                b = new Map[]{new HashMap<>(), new HashMap<>()};
                rungs.put(R, b);                                 // registered first, so close() frees a partial set
                // args_0 x[1,256,R]  args_1 gc[1,6144]  args_2 t5h[1,256,768]  args_3 t5m[1,256]
                // args_4 seconds[1]  args_5 local_add_cond[1,257,R]  args_6 attn_mask[1,1,1,64+R]
                for (int a = 0; a <= 6; a++) b[0].put("args_" + a, m.createInputBuffer("args_" + a, sig));
                b[1].put("output_0", m.createOutputBuffer("output_0", sig));
            }
            in = b[0];
            out = b[1];
            float[] am = new float[MEM + R];
            for (int k = MEM + L; k < am.length; k++) am[k] = -1e9f;
            in.get("args_6").writeFloat(am);
            in.get("args_5").writeFloat(new float[257 * R]);
            in.get("args_4").writeFloat(new float[]{seconds});
            in.get("args_2").writeFloat(t5h);
            in.get("args_3").writeFloat(t5m);
        }

        float[] gcond(float t) throws LiteRtException {
            float[] gc = gcCache.get(t);
            if (gc == null) {
                gIn.get("args_0").writeFloat(new float[]{seconds});
                gIn.get("args_1").writeFloat(new float[]{t});
                m.run(gIn, gOut, "gcond");
                gc = gOut.get("output_0").readFloat();
                if (gc.length != GC) throw new IllegalStateException("gcond output size " + gc.length);
                gcCache.put(t, gc);
            }
            return gc;
        }

        /** x[256*L] -> velocity[256*L]. */
        float[] forward(float[] x, float t) throws LiteRtException {
            float[] xp = new float[CH * R];
            for (int c = 0; c < CH; c++) System.arraycopy(x, c * L, xp, c * R, L);
            in.get("args_0").writeFloat(xp);
            in.get("args_1").writeFloat(gcond(t));
            m.run(in, out, sig);
            float[] vp = out.get("output_0").readFloat();
            if (vp.length != CH * R) throw new IllegalStateException("DiT output size " + vp.length);
            float[] v = new float[CH * L];
            for (int c = 0; c < CH; c++) System.arraycopy(vp, c * R, v, c * L, L);
            return v;
        }

        @Override public void close() {
            for (Map<String, TensorBuffer>[] b : rungs.values())
                for (Map<String, TensorBuffer> mp : b) for (TensorBuffer t : mp.values()) t.close();
            for (TensorBuffer t : gIn.values()) t.close();
            for (TensorBuffer t : gOut.values()) t.close();
            m.close();
        }
    }

    /** RungDecoder port (SAME-S): exact rung, or lossless overlap tiling on the rung with least total work. */
    private final class Decoder implements AutoCloseable {
        static final String IN = "serving_default_args_0:0", OUT = "StatefulPartitionedCall:0";
        final CompiledModel m;
        final Map<Integer, Map<String, TensorBuffer>[]> bufs = new HashMap<>();

        Decoder(int threads) throws LiteRtException { m = open(DEC, threads); }

        /** lat[256*L] (window [st, st+L) of a [256*total] array) on rung `size` -> [2][L*4096]. */
        @SuppressWarnings("unchecked")
        float[][] run(float[] latAll, int total, int size, int st, int L) throws LiteRtException {
            float[] in = new float[CH * size];
            for (int c = 0; c < CH; c++)
                for (int l = 0; l < size; l++)
                    in[c * size + l] = latAll[c * total + st + Math.min(l, L - 1)];   // pad by repeating last
            Map<String, TensorBuffer>[] b = bufs.get(size);
            if (b == null) {
                b = new Map[]{new HashMap<>(), new HashMap<>()};
                b[0].put(IN, m.createInputBuffer(IN, "s" + size));
                b[1].put(OUT, m.createOutputBuffer(OUT, "s" + size));
                bufs.put(size, b);
            }
            b[0].get(IN).writeFloat(in);
            m.run(b[0], b[1], "s" + size);
            float[] y = b[1].get(OUT).readFloat();
            int per = size * SPL;
            if (y.length != 2 * per) throw new IllegalStateException("decoder output size " + y.length);
            float[][] o = new float[2][L * SPL];
            System.arraycopy(y, 0, o[0], 0, L * SPL);
            System.arraycopy(y, per, o[1], 0, L * SPL);
            return o;
        }

        float[][] run(float[] lat, int L, int size) throws LiteRtException { return run(lat, L, size, 0, L); }

        int nwin(int L, int C) {
            if (L <= C) return 1;
            int step = C - 2 * DEC_TRIM;
            if (step <= 0) return Integer.MAX_VALUE;
            int n = 0, last = -1;
            for (int s = 0; s < L - C; s += step) { n++; last = s; }
            if (last != L - C) n++;
            return n;
        }

        int best(int L) {
            long bestCost = Long.MAX_VALUE; int bestN = Integer.MAX_VALUE, bestR = -1;
            for (int R : DEC_RUNGS) {
                long cost; int n;
                if (R == L) { cost = R; n = 1; }
                else if (R < L && R - 2 * DEC_TRIM > 0) { n = nwin(L, R); cost = (long) n * R; }
                else continue;
                if (cost < bestCost || (cost == bestCost && (n < bestN || (n == bestN && R < bestR)))) {
                    bestCost = cost; bestN = n; bestR = R;
                }
            }
            if (bestR > 0) return bestR;
            for (int R : DEC_RUNGS) if (R >= L) return R;
            return DEC_RUNGS[DEC_RUNGS.length - 1];
        }

        float[][] decode(float[] lat, int L) throws LiteRtException {
            int C = best(L);
            if (L <= C) return run(lat, L, C);
            int step = C - 2 * DEC_TRIM;
            java.util.List<Integer> starts = new java.util.ArrayList<>();
            for (int s = 0; s < L - C; s += step) starts.add(s);
            if (starts.isEmpty() || starts.get(starts.size() - 1) != L - C) starts.add(L - C);
            float[][] outA = new float[2][L * SPL];
            for (int k = 0; k < starts.size(); k++) {
                int s = starts.get(k);
                float[][] y = run(lat, L, C, s, C);
                int lo = k == 0 ? 0 : STITCH_TRIM, hi = s + C >= L ? C : C - STITCH_TRIM;
                for (int ch = 0; ch < 2; ch++)
                    System.arraycopy(y[ch], lo * SPL, outA[ch], (s + lo) * SPL, (hi - lo) * SPL);
            }
            return outA;
        }

        @Override public void close() {
            for (Map<String, TensorBuffer>[] b : bufs.values())
                for (Map<String, TensorBuffer> mp : b) for (TensorBuffer t : mp.values()) t.close();
            m.close();
        }
    }

    // ───────────────────────── sampler helpers ─────────────────────────
    /** LogSNR pingpong schedule (tflite_pipeline.build_pingpong_schedule, sigma_max = 1). */
    public static float[] schedule(int steps) {
        float[] s = new float[steps + 1];
        for (int i = 0; i <= steps; i++) {
            float t = i == steps ? 0f : (float) (i * (-1.0 / steps) + 1.0);
            float logsnr = 2.0f - t * 8.2f;
            float v = (float) (1.0 / (1.0 + Math.exp(logsnr)));
            s[i] = t <= 0 ? 0f : t >= 1 ? 1f : v;
        }
        s[0] = 1f;
        return s;
    }

    /** SplitMix64 + Box-Muller - identical to sa3_port_ref.Noise so seeds match the PC. */
    public static final class Noise {
        private long s;
        public Noise(long seed) { s = seed; }
        private long next() {
            s += 0x9E3779B97F4A7C15L;
            long z = s;
            z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            return z ^ (z >>> 31);
        }
        public float[] gauss(int n) {
            float[] o = new float[n];
            for (int i = 0; i < n; i++) {
                double u1 = ((next() >>> 11) + 1) * 0x1.0p-53, u2 = (next() >>> 11) * 0x1.0p-53;
                o[i] = (float) (Math.sqrt(-2.0 * Math.log(u1)) * Math.cos(2.0 * Math.PI * u2));
            }
            return o;
        }
    }

    // ───────────────────────── misc ─────────────────────────
    /** 16-bit stereo 44.1 kHz WAV of the first {@code frames} frames of {@code audio[2][]} (clipped to -1..1). */
    public static void writeWav(File f, float[][] audio, int frames) throws IOException {
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f), 1 << 16))) {
            int data = frames * 4;
            o.writeBytes("RIFF"); o.writeInt(Integer.reverseBytes(36 + data)); o.writeBytes("WAVEfmt ");
            o.writeInt(Integer.reverseBytes(16)); o.writeShort(Short.reverseBytes((short) 1));
            o.writeShort(Short.reverseBytes((short) 2)); o.writeInt(Integer.reverseBytes(SR));
            o.writeInt(Integer.reverseBytes(SR * 4)); o.writeShort(Short.reverseBytes((short) 4));
            o.writeShort(Short.reverseBytes((short) 16)); o.writeBytes("data"); o.writeInt(Integer.reverseBytes(data));
            for (int i = 0; i < frames; i++)
                for (int c = 0; c < 2; c++) {
                    float v = Math.max(-1f, Math.min(1f, audio[c][i]));
                    o.writeShort(Short.reverseBytes((short) Math.rint(v * 32767.0)));
                }
        }
    }

    private static String stats(String name, float[] a) {
        double sum = 0, abs = 0;
        for (float v : a) { sum += v; abs += Math.abs(v); }
        StringBuilder f = new StringBuilder();
        for (int i = 0; i < Math.min(6, a.length); i++) f.append(i == 0 ? "" : ", ").append(String.format(Locale.US, "%.6f", a[i]));
        return String.format(Locale.US, "  %s: n=%d sum=%.6f abs=%.6f first=[%s]", name, a.length, sum, abs, f);
    }

    /** Raw little-endian float32 dump into <files>/out for offline comparison with the PC reference. */
    private void dump(String name, float[] a) throws IOException {
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(a.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.asFloatBuffer().put(a);
        try (FileOutputStream o = new FileOutputStream(new File(new File(dir.getParentFile(), "out"), name))) {
            o.write(bb.array());
        }
    }

    private static boolean finite(float[] a) {
        for (float v : a) if (Float.isNaN(v) || Float.isInfinite(v)) return false;
        return true;
    }

    private static double ms(long t0) { return (System.nanoTime() - t0) / 1e6; }

    /** Process memory from /proc/self/status; peak (VmHWM) reset per stage via clear_refs. */
    private static final class Stats {
        static void resetPeak() {
            try (FileOutputStream o = new FileOutputStream("/proc/self/clear_refs")) { o.write("5".getBytes()); }
            catch (IOException ignored) { }
        }
        static String mem() {
            long rss = -1, hwm = -1;
            try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/status"))) {
                for (String l; (l = r.readLine()) != null; ) {
                    if (l.startsWith("VmRSS:")) rss = kb(l);
                    else if (l.startsWith("VmHWM:")) hwm = kb(l);
                }
            } catch (IOException ignored) { }
            return String.format(Locale.US, "RSS %d MB / peak %d MB", rss / 1024, hwm / 1024);
        }
        private static long kb(String l) { return Long.parseLong(l.replaceAll("[^0-9]", "")); }
    }
}
