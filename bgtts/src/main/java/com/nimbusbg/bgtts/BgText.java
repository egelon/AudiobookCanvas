package com.nimbusbg.bgtts;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1:1 port of bgmtts2 0.4.1 {@code frontend/text.py}, {@code g2p_bg.py} and {@code g2p_en.py}: text
 * (already stress-marked) to the IPA string the voice model reads, and the {@code normalize_text}
 * pass the stress model's input is prepared with.
 *
 * <p>Two deliberate differences, both where Python raises instead of reading the text: a letter the
 * Bulgarian G2P has no sound for (Russian {@code ы}, {@code ё}, Ukrainian {@code і} …) is skipped, and
 * a Latin word that never turns into Cyrillic (an accented letter such as {@code café}, which sends
 * Python into endless recursion) is left silent.</p>
 */
final class BgText
{
    static final String ACUTE = "́";
    static final String GRAVE = "̀";
    static final String PRIMARY = "ˈ";
    static final String PALATAL = "ʲ";
    static final String PUNCTUATION = " .,!?;:-—…\"'()";
    static final String VOWEL_LETTERS = "аеиоуъюяѝ";
    private static final int MAX_EN_DEPTH = 4;

    private static final Map<String, String> PUNCT_MAP = BgNormalizer.map("„", "\"", "“", "\"",
            "”", "\"", "«", "\"", "»", "\"", "‘", "'", "’", "'", "–", "—",
            "‐", "-", "‑", "-");
    private static final Pattern TOKEN_RE = Py.re("(?P<en_tag>\\[en\\](?P<en_body>.*?)\\[/en\\])"
                    + "|(?P<bg>[+Ѐ-ӿ][+Ѐ-ӿ̀́]*)"
                    + "|(?P<en>[A-Za-zÀ-ɏ][A-Za-zÀ-ɏ̀-ͯ]*(?:['’][A-Za-z]+)*)"
                    + "|(?P<num>\\d+)|(?P<space>\\s+)|(?P<other>.)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final BgData data;
    private final BgNormalizer normalizer;

    BgText(BgData data, BgNormalizer normalizer)
    {
        this.data = data;
        this.normalizer = normalizer;
    }

    /** A stress source: index of the stressed vowel of a word, or null. */
    interface StressFn
    {
        Integer stress(String word);
    }

    /** text._FixedStress.lookup (the default stress_fn): the normalizer's own words only. */
    static final StressFn FIXED = word -> {
        String w = stressDictNormalize(word);
        Integer i = NumStress.get(w);
        if (i != null)
        {
            return i;
        }
        return vowelCountPlain(w) == 1 ? 0 : null;
    };

    static final StressFn NONE = word -> null;

    /** stress_dict.normalize. */
    static String stressDictNormalize(String word)
    {
        String w = Normalizer.normalize(Py.lower(word), Normalizer.Form.NFD);
        w = w.replace(GRAVE, "").replace(ACUTE, "");
        w = Normalizer.normalize(w, Normalizer.Form.NFC);
        return w.replace('ѐ', 'е').replace('ѝ', 'и').replace("`", "").replace("+", "");
    }

    private static int vowelCountPlain(String w)
    {
        int n = 0;
        for (int i = 0; i < w.length(); i++)
        {
            if ("аеиоуъюя".indexOf(w.charAt(i)) >= 0)
            {
                n++;
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- items

    private static final class Item
    {
        final String kind;
        final String val;

        Item(String kind, String val)
        {
            this.kind = kind;
            this.val = val;
        }

        boolean is(String k, String v)
        {
            return kind.equals(k) && val.equals(v);
        }
    }

    private static final String[] ONES = {"нула", "едно", "две", "три", "четири", "пет", "шест", "седем", "осем", "девет"};
    private static final String[] TEENS = {"десет", "единайсет", "дванайсет", "тринайсет", "четиринайсет", "петнайсет",
            "шестнайсет", "седемнайсет", "осемнайсет", "деветнайсет"};
    private static final String[] TENS = {"", "", "двайсет", "трийсет", "четирсет", "педесет", "шейсет", "седемдесет",
            "осемдесет", "деведесет"};
    private static final String[] HUNDREDS = {"", "сто", "двеста", "триста", "четри стотин", "пет стотин",
            "шест стотин", "седем стотин", "осем стотин", "девет стотин"};

    /** text.number_to_bg of int(digits). */
    static String numberToBg(String digits)
    {
        int z = 0;
        while (z < digits.length() - 1 && Character.digit(digits.charAt(z), 10) == 0)
        {
            z++;
        }
        String d = digits.substring(z);
        if (d.length() > 4 || Py.toInt(d) > 9999)
        {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < d.length(); i++)
            {
                out.add(ONES[Character.digit(d.charAt(i), 10)]);
            }
            return String.join(" ", out);
        }
        int n = (int) Py.toInt(d);
        if (n == 0)
        {
            return ONES[0];
        }
        int th = n / 1000;
        int rest = n % 1000;
        int h = rest / 100;
        rest = rest % 100;
        int t = rest / 10;
        int u = rest % 10;
        List<String> parts = new ArrayList<>();
        if (th != 0)
        {
            parts.add(th == 1 ? "хиляда" : ONES[th] + " хиляди");
        }
        if (h != 0)
        {
            parts.add(HUNDREDS[h]);
        }
        if (t == 1)
        {
            parts.add(TEENS[u]);
        }
        else
        {
            if (t != 0)
            {
                parts.add(TENS[t]);
            }
            if (u != 0)
            {
                parts.add(ONES[u]);
            }
        }
        if (parts.size() > 1)
        {
            parts.add(parts.size() - 1, "и");
        }
        return String.join(" ", parts);
    }

    /** text._normalize: the normalizer's expand, then ѝ / ѐ split into letter + grave. */
    private String normalize(String text)
    {
        text = normalizer.expand(Normalizer.normalize(text, Normalizer.Form.NFC));
        return text.replace("ѝ", "и" + GRAVE).replace("Ѝ", "И" + GRAVE)
                .replace("ѐ", "е" + GRAVE).replace("Ѐ", "Е" + GRAVE);
    }

    private static List<Item> items(String text, boolean enMode)
    {
        List<Item> items = new ArrayList<>();
        Matcher m = TOKEN_RE.matcher(text);
        while (m.find())
        {
            String g = m.group();
            if (m.group("entag") != null)
            {
                if (!enMode)
                {
                    items.addAll(items(m.group("enbody"), true));
                    continue;
                }
                other(items, g);
            }
            else if (enMode && (m.group("bg") != null || m.group("en") != null || m.group("num") != null))
            {
                items.add(new Item("en", g));
            }
            else if (m.group("num") != null)
            {
                items.addAll(items(numberToBg(g), false));
            }
            else if (m.group("space") != null)
            {
                items.add(new Item("space", " "));
            }
            else if (m.group("bg") != null)
            {
                items.add(new Item("bg", g));
            }
            else if (m.group("en") != null)
            {
                items.add(new Item("en", g));
            }
            else
            {
                other(items, g);
            }
        }
        return items;
    }

    private static void other(List<Item> items, String g)
    {
        String ch = PUNCT_MAP.containsKey(g) ? PUNCT_MAP.get(g) : g;
        items.add(PUNCTUATION.contains(ch) && !ch.equals(" ") ? new Item("punct", ch) : new Item("space", " "));
    }

    /** text.parse_stress_marks: (plain word, stressed vowel index or null); throws on a malformed mark. */
    static Object[] parseStressMarks(String word)
    {
        StringBuilder plain = new StringBuilder();
        Integer idx = null;
        boolean pendingPlus = false;
        int nVowels = 0;
        for (int i = 0; i < word.length(); i++)
        {
            char ch = word.charAt(i);
            if (ch == '+')
            {
                if (pendingPlus)
                {
                    throw new IllegalArgumentException("more than one stress mark");
                }
                pendingPlus = true;
            }
            else if (ch == '́' || ch == '̀')
            {
                if (plain.length() == 0 || VOWEL_LETTERS.indexOf(lowerChar(plain.charAt(plain.length() - 1))) < 0)
                {
                    throw new IllegalArgumentException("stress mark after non-vowel");
                }
                if (idx != null)
                {
                    throw new IllegalArgumentException("more than one stress mark");
                }
                idx = nVowels - 1;
            }
            else
            {
                boolean isVowel = VOWEL_LETTERS.indexOf(lowerChar(ch)) >= 0;
                if (pendingPlus)
                {
                    if (!isVowel)
                    {
                        throw new IllegalArgumentException("'+' must precede a vowel");
                    }
                    if (idx != null)
                    {
                        throw new IllegalArgumentException("more than one stress mark");
                    }
                    idx = nVowels;
                    pendingPlus = false;
                }
                plain.append(ch);
                nVowels += isVowel ? 1 : 0;
            }
        }
        if (pendingPlus)
        {
            throw new IllegalArgumentException("'+' must precede a vowel");
        }
        return new Object[]{plain.toString(), idx};
    }

    /** Python ch.lower() of one char (only ever compared against Cyrillic letters). */
    private static char lowerChar(char c)
    {
        String l = Py.lower(String.valueOf(c));
        return l.length() == 1 ? l.charAt(0) : '\0';
    }

    static int vowelCount(String word)
    {
        String w = Py.lower(word);
        int n = 0;
        for (int i = 0; i < w.length(); i++)
        {
            if (VOWEL_LETTERS.indexOf(w.charAt(i)) >= 0)
            {
                n++;
            }
        }
        return n;
    }

    private static String markWord(String word, Integer idx)
    {
        if (idx == null)
        {
            return word;
        }
        int k = -1;
        for (int i = 0; i < word.length(); i++)
        {
            if (VOWEL_LETTERS.indexOf(lowerChar(word.charAt(i))) >= 0)
            {
                k++;
                if (k == idx)
                {
                    return word.substring(0, i + 1) + GRAVE + word.substring(i + 1);
                }
            }
        }
        return word;
    }

    private static String unmarkPlus(String s)
    {
        return s.replace("+", "").replace(ACUTE, "").replace(GRAVE, "");
    }

    private String convert(String text, StressFn stressFn, boolean ipa, int depth)
    {
        List<Item> items = items(normalize(text), false);
        List<List<String>> chunks = new ArrayList<>();
        List<Object[]> plan = new ArrayList<>();   // {"en", Integer} or {"text", String}
        int k = 0;
        while (k < items.size())
        {
            Item it = items.get(k);
            if (it.kind.equals("en"))
            {
                List<String> words = new ArrayList<>();
                words.add(it.val);
                int j = k + 1;
                while (j + 1 < items.size() && items.get(j).kind.equals("space") && items.get(j + 1).kind.equals("en"))
                {
                    words.add(items.get(j + 1).val);
                    j += 2;
                }
                plan.add(new Object[]{"en", chunks.size()});
                chunks.add(words);
                k = j;
                continue;
            }
            if (it.kind.equals("bg"))
            {
                String raw = it.val;
                String plain;
                Integer idx;
                try
                {
                    Object[] p = parseStressMarks(raw);
                    plain = (String) p[0];
                    idx = (Integer) p[1];
                }
                catch (IllegalArgumentException e)
                {
                    plain = unmarkPlus(raw);
                    idx = null;
                }
                String word = Py.lower(plain);
                int n = vowelCount(word);
                Item nxt = k + 1 < items.size() ? items.get(k + 1) : null;
                Item nxt2 = k + 2 < items.size() ? items.get(k + 2) : null;
                if (idx == null && n > 1)
                {
                    idx = stressFn.stress(plain);
                    if (idx != null && !(0 <= idx && idx < n))
                    {
                        idx = null;
                    }
                }
                else if (idx == null && (word.equals("по") || word.equals("най")) && nxt != null
                        && nxt.is("punct", "-") && nxt2 != null && nxt2.kind.equals("bg"))
                {
                    idx = 0;
                }
                String following = null;
                if (n == 0 && nxt != null && nxt.is("space", " ") && nxt2 != null && nxt2.kind.equals("bg"))
                {
                    following = unmarkPlus(nxt2.val);
                }
                plan.add(new Object[]{"text", ipa ? g2pBg(word, idx, following) : markWord(plain, idx)});
            }
            else
            {
                plan.add(new Object[]{"text", it.val});
            }
            k++;
        }
        StringBuilder res = new StringBuilder();
        if (!ipa)
        {
            for (Object[] p : plan)
            {
                res.append(p[0].equals("en") ? String.join(" ", chunks.get((Integer) p[1])) : (String) p[1]);
            }
            return Normalizer.normalize(Py.collapse(res.toString()), Normalizer.Form.NFC);
        }
        List<String> enIpa = new ArrayList<>();
        for (List<String> c : chunks)
        {
            enIpa.add(depth >= MAX_EN_DEPTH ? "" : g2pEn(String.join(" ", c), depth));
        }
        for (Object[] p : plan)
        {
            res.append(p[0].equals("en") ? enIpa.get((Integer) p[1]) : (String) p[1]);
        }
        return Py.collapse(res.toString());
    }

    /** text.text_to_ipa with the default stress (marks in the text + the normalizer's words). */
    String textToIpa(String text)
    {
        return convert(text, FIXED, true, 0);
    }

    /** text.normalize_text(text, stress=True, mark='grave', stress_fn=fn). */
    String normalizeText(String text, StressFn fn)
    {
        return convert(text, fn, false, 0);
    }

    // ---------------------------------------------------------------- g2p_bg

    private static final Map<Character, String> VOWEL = new HashMap<>();
    private static final Map<Character, String> CONS = new HashMap<>();
    private static final Map<String, String> DIGRAPHS = BgNormalizer.map("дж", "dʒ", "дз", "dz");
    private static final Map<String, String> DEVOICE = BgNormalizer.map("b", "p", "d", "t", "ɡ", "k", "v", "f",
            "z", "s", "ʒ", "ʃ", "dz", "ts", "dʒ", "tʃ");
    private static final Map<String, String> VOICE = new HashMap<>();
    private static final Set<String> VOICED_OBS = new HashSet<>(DEVOICE.keySet());
    private static final Set<String> VOICELESS_OBS = new HashSet<>();
    private static final Set<String> OBSTRUENTS = new HashSet<>();
    private static final Set<String> FRONT = new HashSet<>(Arrays.asList("ɛ", "i"));

    static
    {
        String[][] v = {{"а", "a"}, {"е", "ɛ"}, {"и", "i"}, {"ѝ", "i"}, {"о", "ɔ"}, {"у", "u"},
                {"ъ", "ɤ"}, {"ю", "u"}, {"я", "a"}};
        for (String[] p : v)
        {
            VOWEL.put(p[0].charAt(0), p[1]);
        }
        String[][] c = {{"б", "b"}, {"в", "v"}, {"г", "ɡ"}, {"д", "d"}, {"ж", "ʒ"}, {"з", "z"}, {"й", "j"},
                {"к", "k"}, {"л", "l"}, {"м", "m"}, {"н", "n"}, {"п", "p"}, {"р", "r"}, {"с", "s"}, {"т", "t"},
                {"ф", "f"}, {"х", "x"}, {"ц", "ts"}, {"ч", "tʃ"}, {"ш", "ʃ"}};
        for (String[] p : c)
        {
            CONS.put(p[0].charAt(0), p[1]);
        }
        for (Map.Entry<String, String> e : DEVOICE.entrySet())
        {
            VOICE.put(e.getValue(), e.getKey());
        }
        VOICELESS_OBS.addAll(VOICE.keySet());
        VOICELESS_OBS.add("x");
        OBSTRUENTS.addAll(VOICED_OBS);
        OBSTRUENTS.addAll(VOICELESS_OBS);
    }

    /** One segment: symbol, is it a vowel, palatalised, stressed. */
    private static final class Seg
    {
        String sym;
        final boolean vowel;
        boolean pal;
        final boolean stressed;

        Seg(String sym, boolean vowel, boolean stressed)
        {
            this.sym = sym;
            this.vowel = vowel;
            this.stressed = stressed;
        }
    }

    /** g2p_bg.g2p_bg (word already lower-case). */
    static String g2pBg(String word, Integer stressIdx, String nextWord)
    {
        String w = Py.lower(word);
        if (stressIdx == null && w.indexOf('ѝ') >= 0)
        {
            int vi = 0;
            for (int i = 0; i < w.length(); i++)
            {
                char ch = w.charAt(i);
                if (VOWEL_LETTERS.indexOf(ch) >= 0)
                {
                    if (ch == 'ѝ')
                    {
                        stressIdx = vi;
                        break;
                    }
                    vi++;
                }
            }
        }
        List<Seg> segs = new ArrayList<>();
        int vi = 0;
        int i = 0;
        while (i < w.length())
        {
            char ch = w.charAt(i);
            String two = i + 2 <= w.length() ? w.substring(i, i + 2) : null;
            if (two != null && DIGRAPHS.containsKey(two))
            {
                segs.add(new Seg(DIGRAPHS.get(two), false, false));
                i += 2;
                continue;
            }
            if (VOWEL_LETTERS.indexOf(ch) >= 0)
            {
                boolean stressed = stressIdx != null && vi == stressIdx;
                vi++;
                if (ch == 'ю' || ch == 'я')
                {
                    Seg prev = segs.isEmpty() ? null : segs.get(segs.size() - 1);
                    if (prev != null && !prev.vowel && !prev.sym.equals("j") && i > 0 && w.charAt(i - 1) != 'ь')
                    {
                        prev.pal = true;
                    }
                    else
                    {
                        segs.add(new Seg("j", false, false));
                    }
                }
                segs.add(new Seg(VOWEL.get(ch), true, stressed));
            }
            else if (ch == 'ь')
            {
                if (!segs.isEmpty() && !segs.get(segs.size() - 1).vowel)
                {
                    segs.get(segs.size() - 1).pal = true;
                }
                else
                {
                    segs.add(new Seg("j", false, false));
                }
            }
            else if (ch == 'щ')
            {
                segs.add(new Seg("ʃ", false, false));
                segs.add(new Seg("t", false, false));
            }
            else if (CONS.containsKey(ch))
            {
                segs.add(new Seg(CONS.get(ch), false, false));
            }
            // else: Python raises ValueError; a letter with no Bulgarian sound is skipped here.
            i++;
        }
        String nxt = null;
        if (nextWord != null && !nextWord.isEmpty())
        {
            String low = Py.lower(nextWord);
            String first = low.length() >= 2 ? low.substring(0, 2) : low;
            String d = DIGRAPHS.get(first);
            nxt = d != null && !d.isEmpty() ? d : CONS.getOrDefault(first.charAt(0), "");
            nxt = first.charAt(0) == 'щ' ? "ʃ" : nxt;
            nxt = OBSTRUENTS.contains(nxt) ? nxt : "";
        }
        for (int s = segs.size() - 1; s >= 0; s--)
        {
            Seg seg = segs.get(s);
            String sym = seg.sym;
            if (!seg.vowel && OBSTRUENTS.contains(sym))
            {
                if (nxt == null || VOICELESS_OBS.contains(nxt))
                {
                    sym = DEVOICE.getOrDefault(sym, sym);
                }
                else if (VOICED_OBS.contains(nxt) && !nxt.equals("v"))
                {
                    sym = VOICE.getOrDefault(sym, sym);
                }
                seg.sym = sym;
            }
            nxt = !seg.vowel && OBSTRUENTS.contains(sym) ? sym : "";
        }
        StringBuilder out = new StringBuilder();
        for (int k = 0; k < segs.size(); k++)
        {
            Seg seg = segs.get(k);
            if (seg.vowel)
            {
                out.append(seg.stressed ? PRIMARY : "").append(seg.sym);
                continue;
            }
            String sym = seg.sym;
            if (sym.equals("l") && !seg.pal)
            {
                Seg follow = k + 1 < segs.size() ? segs.get(k + 1) : null;
                if (!(follow != null && follow.vowel && FRONT.contains(follow.sym)))
                {
                    sym = "ɫ";
                }
            }
            out.append(sym).append(seg.pal ? PALATAL : "");
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- g2p_en

    private static final String[][] TR = {{"sh", "ш"}, {"ch", "ч"}, {"zh", "ж"}, {"ts", "ц"}, {"ya", "я"}, {"yu", "ю"},
            {"ph", "ф"}, {"th", "т"}, {"oo", "у"}, {"ee", "и"}, {"ck", "к"}, {"qu", "кв"}, {"a", "а"}, {"b", "б"},
            {"c", "к"}, {"d", "д"}, {"e", "е"}, {"f", "ф"}, {"g", "г"}, {"h", "х"}, {"i", "и"}, {"j", "дж"}, {"k", "к"},
            {"l", "л"}, {"m", "м"}, {"n", "н"}, {"o", "о"}, {"p", "п"}, {"q", "к"}, {"r", "р"}, {"s", "с"}, {"t", "т"},
            {"u", "у"}, {"v", "в"}, {"w", "у"}, {"x", "кс"}, {"y", "и"}, {"z", "з"}};
    private static final Pattern SPLIT = Py.re("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=\\d)"
            + "|(?<=\\d)(?=[A-Za-z])");
    private static final Pattern CAPS_2_5 = Py.re("[A-Z]{2,5}");

    private static String translit(String s)
    {
        s = Py.lower(s);
        for (String[] p : TR)
        {
            s = s.replace(p[0], p[1]);
        }
        return s;
    }

    String enWord(String w, int depth)
    {
        Map<String, String> t = data.enBg;
        String k = Py.lower(w);
        if (t.containsKey(k))
        {
            return t.get(k);
        }
        if (k.endsWith("'s") && t.containsKey(k.substring(0, k.length() - 2)))
        {
            return t.get(k.substring(0, k.length() - 2)) + "с";
        }
        if (CAPS_2_5.matcher(w).matches())
        {
            return BgNormalizer.spellLatin(w);
        }
        List<String> parts = depth != 0 ? Collections.singletonList(w) : Arrays.asList(SPLIT.split(w, -1));
        if (parts.size() > 1)
        {
            List<String> out = new ArrayList<>();
            for (String x : parts)
            {
                out.add(enWord(x, 1));
            }
            return String.join(" ", out);
        }
        return translit(w);
    }

    private String g2pEn(String text, int depth)
    {
        List<String> out = new ArrayList<>();
        for (String w : text.split(" ", -1))
        {
            out.add(enWord(w, 0));
        }
        return convert(String.join(" ", out), FIXED, true, depth + 1);
    }
}
