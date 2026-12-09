package com.nimbusbg.bgtts;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1:1 port of bgmtts2 0.4.1 {@code frontend/stress.py}: the input of the neural stress model (a
 * WordPiece encoding of each sentence plus per-word letters and vowel positions) and the text with a
 * grave accent after every stressed vowel once the model has chosen. Manual marks win. Stateless:
 * {@link #prepare} returns everything {@link #finish} needs.
 */
final class BgStress
{
    static final String GRAVE = "̀";
    private static final String MARKS = "̀́";
    private static final Pattern TOK = Py.re("[а-яА-ЯѝЍѐЀ" + MARKS + "]+");
    private static final String VOW = "аеиоуъюя";
    private static final String ALPHA = "абвгдежзийклмнопрстуфхцчшщъьюя";
    static final int MAX_LEN = 256;
    private static final Pattern SEGMENTS = Py.re("((?<=[.!?…])\\s+|\\n)");

    private final BgData data;
    private final BgText text;

    BgStress(BgData data, BgText text)
    {
        this.data = data;
        this.text = text;
    }

    /** The stress model's inputs for one sentence ({@code Nw} words of 2+ vowels). */
    static final class Features
    {
        long[] ids;
        long[] tokWord;
        long[] chars;      // Nw x L
        long[] vpos;       // Nw x V
        boolean[] vmask;   // Nw x V
        float[] cap;       // Nw
        int nw;
        int l;
        int v;
    }

    /** What finish() needs: per segment its separator, unmarked text, words and manual marks. */
    static final class Prepared
    {
        final List<String> seps = new ArrayList<>();
        final List<String> plains = new ArrayList<>();
        final List<List<int[]>> words = new ArrayList<>();          // {start, end}
        final List<List<Integer>> manual = new ArrayList<>();       // per word: index or null
        /** Per segment: the model input, or null when every word is marked already. */
        final List<Features> features = new ArrayList<>();
    }

    static String fold(String w)
    {
        return Py.lower(w).replace('ѝ', 'и').replace('ѐ', 'е');
    }

    static String unmark(String s)
    {
        return s.replace("̀", "").replace("́", "");
    }

    private static boolean isPunct(char c)
    {
        int cp = c;
        if ((33 <= cp && cp <= 47) || (58 <= cp && cp <= 64) || (91 <= cp && cp <= 96) || (123 <= cp && cp <= 126))
        {
            return true;
        }
        switch (Character.getType(c))
        {
            case Character.CONNECTOR_PUNCTUATION:
            case Character.DASH_PUNCTUATION:
            case Character.START_PUNCTUATION:
            case Character.END_PUNCTUATION:
            case Character.INITIAL_QUOTE_PUNCTUATION:
            case Character.FINAL_QUOTE_PUNCTUATION:
            case Character.OTHER_PUNCTUATION:
                return true;
            default:
                return false;
        }
    }

    /** stress.tokenize: WordPiece ids with the source offset of each piece (-1 for [CLS]/[SEP]). */
    List<long[]> tokenize(String s)
    {
        Map<String, Integer> vocab = data.vocab;
        List<int[]> chars = new ArrayList<>();   // {char, offset}
        for (int i = 0; i < s.length(); i++)
        {
            String d = Py.lower(Normalizer.normalize(String.valueOf(s.charAt(i)), Normalizer.Form.NFD));
            for (int j = 0; j < d.length(); j++)
            {
                chars.add(new int[]{d.charAt(j), i});
            }
        }
        List<List<int[]>> pre = new ArrayList<>();
        List<int[]> cur = new ArrayList<>();
        for (int[] di : chars)
        {
            char d = (char) di[0];
            if (Py.isSpace(d))
            {
                if (!cur.isEmpty())
                {
                    pre.add(cur);
                }
                cur = new ArrayList<>();
            }
            else if (isPunct(d))
            {
                if (!cur.isEmpty())
                {
                    pre.add(cur);
                }
                List<int[]> one = new ArrayList<>();
                one.add(di);
                pre.add(one);
                cur = new ArrayList<>();
            }
            else
            {
                cur.add(di);
            }
        }
        if (!cur.isEmpty())
        {
            pre.add(cur);
        }
        List<Long> ids = new ArrayList<>();
        List<Long> offs = new ArrayList<>();
        ids.add((long) vocab.get("[CLS]"));
        offs.add(-1L);
        long unk = vocab.get("[UNK]");
        for (List<int[]> p : pre)
        {
            StringBuilder sb = new StringBuilder();
            for (int[] di : p)
            {
                sb.append((char) di[0]);
            }
            String w = sb.toString();
            if (w.codePointCount(0, w.length()) > 100)
            {
                ids.add(unk);
                offs.add((long) p.get(0)[1]);
                continue;
            }
            List<long[]> out = new ArrayList<>();
            int start = 0;
            while (start < w.length())
            {
                int end = w.length();
                Integer hit = null;
                while (start < end)
                {
                    String sub = (start != 0 ? "##" : "") + w.substring(start, end);
                    hit = vocab.get(sub);
                    if (hit != null)
                    {
                        break;
                    }
                    end--;
                }
                if (hit == null)
                {
                    out.clear();
                    out.add(new long[]{unk, p.get(0)[1]});
                    break;
                }
                out.add(new long[]{hit, p.get(start)[1]});
                start = end;
            }
            for (long[] to : out)
            {
                ids.add(to[0]);
                offs.add(to[1]);
            }
        }
        while (ids.size() > MAX_LEN - 1)
        {
            ids.remove(ids.size() - 1);
            offs.remove(offs.size() - 1);
        }
        ids.add((long) vocab.get("[SEP]"));
        offs.add(-1L);
        List<long[]> res = new ArrayList<>();
        res.add(toArray(ids));
        res.add(toArray(offs));
        return res;
    }

    private static long[] toArray(List<Long> l)
    {
        long[] a = new long[l.size()];
        for (int i = 0; i < a.length; i++)
        {
            a[i] = l.get(i);
        }
        return a;
    }

    private static int vowels(String w)
    {
        int n = 0;
        for (int i = 0; i < w.length(); i++)
        {
            if (VOW.indexOf(w.charAt(i)) >= 0)
            {
                n++;
            }
        }
        return n;
    }

    /** stress._words: {start, end} of every word of 2+ vowels; cap in [2] (1/0). */
    private static List<int[]> words(String plain)
    {
        List<int[]> out = new ArrayList<>();
        Matcher m = TOK.matcher(plain);
        while (m.find())
        {
            String w = fold(m.group());
            if (vowels(w) >= 2)
            {
                out.add(new int[]{m.start(), m.end(), Character.isUpperCase(m.group().charAt(0)) ? 1 : 0});
            }
        }
        return out;
    }

    private static String decomp(String tok)
    {
        return tok.replace("ѝ", "и" + GRAVE).replace("Ѝ", "И" + GRAVE)
                .replace("ѐ", "е" + GRAVE).replace("Ѐ", "Е" + GRAVE);
    }

    /** stress._manual: {stressed vowel index or -1, vowel count}. */
    static int[] manual(String tok)
    {
        int n = 0;
        int idx = -1;
        String f = fold(tok);
        for (int i = 0; i < f.length(); i++)
        {
            char ch = f.charAt(i);
            if (VOW.indexOf(ch) >= 0)
            {
                n++;
            }
            else if (MARKS.indexOf(ch) >= 0 && n != 0)
            {
                idx = n - 1;
            }
        }
        return new int[]{idx, n};
    }

    private Features feats(String plain, List<int[]> ws)
    {
        List<long[]> t = tokenize(Py.lower(plain));
        long[] offs = t.get(1);
        Features f = new Features();
        f.ids = t.get(0);
        f.tokWord = new long[offs.length];
        for (int i = 0; i < offs.length; i++)
        {
            long k = -1;
            if (offs[i] >= 0)
            {
                for (int j = 0; j < ws.size(); j++)
                {
                    if (ws.get(j)[0] <= offs[i] && offs[i] < ws.get(j)[1])
                    {
                        k = j;
                        break;
                    }
                }
            }
            f.tokWord[i] = k;
        }
        List<String> folded = new ArrayList<>();
        int l = 1;
        int v = 2;
        for (int[] w : ws)
        {
            String fw = fold(plain.substring(w[0], w[1]));
            folded.add(fw);
            l = Math.max(l, fw.length());
            v = Math.max(v, vowels(fw));
        }
        f.nw = ws.size();
        f.l = l;
        f.v = v;
        f.chars = new long[f.nw * l];
        f.vpos = new long[f.nw * v];
        f.vmask = new boolean[f.nw * v];
        f.cap = new float[f.nw];
        for (int j = 0; j < f.nw; j++)
        {
            String w = folded.get(j);
            for (int c = 0; c < w.length(); c++)
            {
                int a = ALPHA.indexOf(w.charAt(c));
                f.chars[j * l + c] = a >= 0 ? a + 2 : 1;
            }
            int p = 0;
            for (int c = 0; c < w.length(); c++)
            {
                if (VOW.indexOf(w.charAt(c)) >= 0)
                {
                    f.vpos[j * v + p] = c;
                    f.vmask[j * v + p] = true;
                    p++;
                }
            }
            f.cap[j] = ws.get(j)[2];
        }
        return f;
    }

    private static String numMark(String tok)
    {
        String f = fold(tok);
        Integer i = NumStress.get(f);
        if (i == null || manual(tok)[0] >= 0)
        {
            return tok;
        }
        List<Integer> pos = new ArrayList<>();
        for (int k = 0; k < f.length(); k++)
        {
            if (VOW.indexOf(f.charAt(k)) >= 0)
            {
                pos.add(k);
            }
        }
        if (i >= pos.size())
        {
            return tok;
        }
        int at = pos.get(i);
        return tok.substring(0, at + 1) + GRAVE + tok.substring(at + 1);
    }

    /** stress.prepare. */
    Prepared prepare(String input)
    {
        String t = text.normalizeText(input, BgText.NONE);
        t = Py.sub(TOK, t, m -> manual(m.group())[1] >= 2 ? decomp(m.group()) : m.group());
        t = Py.sub(TOK, t, m -> numMark(m.group()));
        List<String> parts = Py.splitKeep(SEGMENTS, t);
        Prepared p = new Prepared();
        for (int i = 0; i < parts.size(); i += 2)
        {
            String seg = parts.get(i);
            String sep = i + 1 < parts.size() ? parts.get(i + 1) : "";
            String plain = unmark(seg);
            List<int[]> ws = words(plain);
            List<Integer> man = new ArrayList<>();
            Matcher m = TOK.matcher(seg);
            boolean need = false;
            while (m.find())
            {
                int[] mi = manual(m.group());
                if (mi[1] >= 2)
                {
                    man.add(mi[0] >= 0 ? mi[0] : null);
                    need |= mi[0] < 0;
                }
            }
            p.seps.add(sep);
            p.plains.add(plain);
            p.words.add(ws);
            p.manual.add(man);
            p.features.add(need ? feats(plain, ws) : null);
        }
        return p;
    }

    /**
     * stress.finish: {@code preds.get(s)} is the model's vowel index per word of segment s (null when
     * the segment needed no model).
     */
    static String finish(Prepared p, List<int[]> preds)
    {
        StringBuilder out = new StringBuilder();
        for (int s = 0; s < p.plains.size(); s++)
        {
            String plain = p.plains.get(s);
            List<int[]> ws = p.words.get(s);
            List<Integer> man = p.manual.get(s);
            int[] ps = preds.get(s);
            StringBuilder res = new StringBuilder();
            int last = 0;
            int n = Math.min(ws.size(), man.size());   // Python's zip()
            for (int k = 0; k < n; k++)
            {
                int st = ws.get(k)[0];
                int en = ws.get(k)[1];
                int idx;
                if (man.get(k) != null)
                {
                    idx = man.get(k);
                }
                else if (ps != null)
                {
                    idx = ps[k];
                }
                else
                {
                    continue;
                }
                String f = fold(plain.substring(st, en));
                List<Integer> pos = new ArrayList<>();
                for (int c = 0; c < f.length(); c++)
                {
                    if (VOW.indexOf(f.charAt(c)) >= 0)
                    {
                        pos.add(c);
                    }
                }
                int kk = st + pos.get(Math.min(idx, pos.size() - 1));
                res.append(plain, last, kk + 1).append(GRAVE);
                last = kk + 1;
            }
            out.append(res).append(plain.substring(last)).append(p.seps.get(s));
        }
        return out.toString();
    }
}
