package com.nimbusbg.bgtts;

import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * 1:1 port of the audio steps of bgmtts2 0.4.1 {@code tts.py} that run after the voice model:
 * durations to frames, the de-esser, the per-voice loudness gain and the sentence-edge trim with
 * its end pause. Pure Java, deterministic. (The pause gate, the time-stretch and the EQ are off in
 * the Python defaults and are not ported.)
 */
final class BgDsp
{
    static final int SR = 24000;
    /** tts.GAIN: brings each voice to about -19 LUFS. */
    private static final double[] GAIN_DB = {5.1, 2.5, -0.1, 2.0, -0.2};
    private static final Pattern TRAILING_QUOTES = Py.re("[\\\"»“”'\\s]+$");

    private BgDsp()
    {
    }

    /**
     * tts._frames: frames (25 ms) per token from the predicted durations, cumulative rounding,
     * the first token at most 4 frames, a plain word gap at most {@code wordGap} frames.
     */
    static int[] frames(long[] ids, float[] dur, double speed, int wordGap, long space, java.util.Set<Long> punct)
    {
        int l = ids.length;
        int[] d = new int[l];
        double acc = 0;
        double prev = 0;
        for (int i = 0; i < l; i++)
        {
            acc += (double) dur[i] / speed;
            double cum = Math.rint(acc);   // numpy rounds half to even
            d[i] = (int) Math.max(1.0, cum - prev);
            prev = cum;
        }
        d[0] = Math.min(d[0], 4);
        for (int i = 1; i < l; i++)
        {
            if (ids[i] == space && !punct.contains(ids[i - 1]) && (i + 1 >= l || !punct.contains(ids[i + 1])))
            {
                d[i] = Math.min(d[i], wordGap);
            }
        }
        long sum = 0;
        for (int i = 0; i < l; i++)
        {
            d[i] = Math.max(d[i], 0);
            sum += d[i];
        }
        if (sum == 0)
        {
            d[0] = 1;
        }
        return d;
    }

    /** y[n] = p * y[n-1] + u[n] from zero state. */
    private static double[] iir1(double[] u, double p)
    {
        double[] y = new double[u.length];
        double acc = 0;
        for (int n = 0; n < u.length; n++)
        {
            acc = p * acc + u[n];
            y[n] = acc;
        }
        return y;
    }

    /** Direct-form biquad from zero state (1 + a1 z^-1 + a2 z^-2 in the denominator). */
    private static double[] biquad(double[] x, double b0, double b1, double b2, double a1, double a2)
    {
        double[] y = new double[x.length];
        double x1 = 0;
        double x2 = 0;
        double y1 = 0;
        double y2 = 0;
        for (int n = 0; n < x.length; n++)
        {
            double v = b0 * x[n] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1;
            x1 = x[n];
            y2 = y1;
            y1 = v;
            y[n] = v;
        }
        return y;
    }

    private static double[] reverse(double[] a)
    {
        double[] r = new double[a.length];
        for (int i = 0; i < a.length; i++)
        {
            r[i] = a[a.length - 1 - i];
        }
        return r;
    }

    /** tts.de_ess with its defaults (6 dB above 4.5 kHz, ratio 0.35), zero-phase. */
    static float[] deEss(float[] in)
    {
        final double db = 6.0;
        final double hz = 4500.0;
        final double ratio = 0.35;
        if (in.length < 64)
        {
            return in;
        }
        int n = in.length;
        double[] x = new double[n];
        for (int i = 0; i < n; i++)
        {
            x[i] = in[i];
        }
        double w = Math.tan(Math.PI * hz / SR);
        double q = Math.sqrt(0.5);
        double nrm = 1 / (1 + w / q + w * w);
        double a1 = 2 * (w * w - 1) * nrm;
        double a2 = (1 - w / q + w * w) * nrm;
        double[] hb = reverse(biquad(reverse(biquad(x, nrm, -2 * nrm, nrm, a1, a2)), nrm, -2 * nrm, nrm, a1, a2));
        double al = Math.exp(-1 / (0.004 * SR));
        double[] e1 = new double[n];
        double[] e2 = new double[n];
        for (int i = 0; i < n; i++)
        {
            e1[i] = hb[i] * hb[i];
            e2[i] = x[i] * x[i];
        }
        double[] num = smooth(e1, al);
        double[] den = smooth(e2, al);
        double hi = Math.min(0.95, ratio + 0.3);
        float[] out = new float[n];
        for (int i = 0; i < n; i++)
        {
            double r = num[i] / (den[i] + 1e-9);
            double t = Math.max(0, Math.min(1, (r - ratio) / (hi - ratio)));
            out[i] = (float) (x[i] - (1 - Math.pow(10, -db * t * t * (3 - 2 * t) / 20)) * hb[i]);
        }
        return out;
    }

    /** de_ess's sm(): one-pole smoothing forward, then backward. */
    private static double[] smooth(double[] e, double al)
    {
        double[] a = new double[e.length];
        for (int i = 0; i < e.length; i++)
        {
            a[i] = e[i] * (1 - al);
        }
        double[] f = reverse(iir1(a, al));
        for (int i = 0; i < f.length; i++)
        {
            f[i] *= (1 - al);
        }
        return reverse(iir1(f, al));
    }

    /** tts._gain: the voice's loudness gain, the peak kept at or below 0.97. */
    static float[] gain(float[] w, int voice)
    {
        float g = (float) Math.pow(10, GAIN_DB[voice] / 20);
        float[] out = new float[w.length];
        float peak = 0;
        for (int i = 0; i < w.length; i++)
        {
            out[i] = w[i] * g;
            peak = Math.max(peak, Math.abs(out[i]));
        }
        if (peak > 0.97f)
        {
            float k = 0.97f / peak;
            for (int i = 0; i < out.length; i++)
            {
                out[i] *= k;
            }
        }
        return out;
    }

    /** End pause in seconds by the sentence's last mark (tts._END_PAUSE, default 0.65 s). */
    static double endPause(String sentence)
    {
        String s = Py.sub(TRAILING_QUOTES, sentence, "");
        String mark = Py.tail(s, 1);
        switch (mark)
        {
            case "?":
            case "!":
                return 0.8;
            case "…":
                return 1.05;
            default:
                return 0.65;
        }
    }

    /**
     * tts._pause_fit: trims the model's leading/trailing silence to 60 ms and adds the end pause
     * ({@code pause} seconds when not null, else by the sentence's end mark), scaled by the speed.
     */
    static float[] pauseFit(float[] w, String sentence, double speed, Double pause)
    {
        final int b = 240;
        int nb = w.length / b;
        if (nb < 3)
        {
            return w.clone();
        }
        float peak = 0;
        for (float v : w)
        {
            peak = Math.max(peak, Math.abs(v));
        }
        double[] e = new double[nb];
        for (int i = 0; i < nb; i++)
        {
            float s = 0;
            for (int j = 0; j < b; j++)
            {
                float v = w[i * b + j];
                s += v * v;
            }
            float rms = (float) Math.sqrt(s / b);
            e[i] = rms * rms;
        }
        int first = -1;
        int last = -1;
        for (int i = 0; i < nb; i++)
        {
            double before = i > 0 ? e[i - 1] : 0;
            double after = i + 1 < nb ? e[i + 1] : 0;
            double win = Math.sqrt((before / 2 + e[i] + after / 2) / 2);
            if (win > 0.01 * peak)
            {
                if (first < 0)
                {
                    first = i;
                }
                last = i;
            }
        }
        if (first < 0)
        {
            return w.clone();
        }
        final int keep = 1440;
        int a = Math.max(0, first * b - keep);
        int z = Math.min(w.length, (last + 1) * b + keep);
        double sec = pause == null ? endPause(sentence) : Math.max(0.0, pause);
        int pad = (int) Math.rint(sec * SR / speed);
        float[] out = Arrays.copyOf(Arrays.copyOfRange(w, a, z), (z - a) + pad);
        return out;
    }
}
