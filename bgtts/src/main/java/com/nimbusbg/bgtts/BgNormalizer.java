package com.nimbusbg.bgtts;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1:1 port of bgmtts2 0.4.1 {@code frontend/normalize.py}: numbers, dates, times, money, units,
 * phone numbers, abbreviations, Roman numerals and acronyms written out as Bulgarian words.
 *
 * <p>Every pattern is the Python one, compiled by {@link Py#re}. One deliberate difference: Python
 * reads any integer, while its tables stop at milliards (a number of 10^12 or more crashes the
 * Python normalizer); here such a number is read digit by digit.</p>
 */
final class BgNormalizer
{
    static final String GRAVE = "̀";
    private static final String V = "аеиоуъюя";

    private final BgData data;

    BgNormalizer(BgData data)
    {
        this.data = data;
    }

    // ---------------------------------------------------------------- numbers

    private static final Map<String, String[]> ONES = new HashMap<>();

    static
    {
        ONES.put("m", new String[]{"нула", "един", "два", "три", "четири", "пет", "шест", "седем", "осем", "девет"});
        ONES.put("f", new String[]{"нула", "една", "две", "три", "четири", "пет", "шест", "седем", "осем", "девет"});
        ONES.put("n", new String[]{"нула", "едно", "две", "три", "четири", "пет", "шест", "седем", "осем", "девет"});
    }

    private static final String[] TEENS = {"десет", "единайсет", "дванайсет", "тринайсет", "четиринайсет",
            "петнайсет", "шестнайсет", "седемнайсет", "осемнайсет", "деветнайсет"};
    private static final String[] TENS = {"", "", "двайсет", "трийсет", "четирсет", "педесет", "шейсет",
            "седемдесет", "осемдесет", "деведесет"};
    private static final String[] HUNDREDS = {"", "сто", "двеста", "триста", "четри стотин", "пет стотин",
            "шест стотин", "седем стотин", "осем стотин", "девет стотин"};

    private static List<String> below1000(long n, String g)
    {
        int h = (int) (n / 100);
        int rest = (int) (n % 100);
        int t = rest / 10;
        int u = rest % 10;
        List<String> parts = new ArrayList<>();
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
                parts.add(ONES.get(g)[u]);
            }
        }
        return parts;
    }

    private static String join(List<String> in)
    {
        List<String> parts = new ArrayList<>();
        for (String p : in)
        {
            if (!p.isEmpty())
            {
                parts.add(p);
            }
        }
        if (parts.size() > 1)
        {
            parts.add(parts.size() - 1, "и");
        }
        return String.join(" ", parts);
    }

    static String cardinal(long n, String g)
    {
        if (n == 0)
        {
            return "нула";
        }
        if (n < 0)
        {
            return "минус " + cardinal(-n, g);
        }
        if (n >= 1_000_000_000_000L)
        {
            return digits(Long.toString(n));
        }
        List<String> groups = new ArrayList<>();
        long[] sizes = {1_000_000_000L, 1_000_000L, 1_000L};
        String[] one = {"един милиард", "един милион", "хиляда"};
        String[] many = {"милиарда", "милиона", "хиляди"};
        String[] gg = {"m", "m", "f"};
        for (int i = 0; i < 3; i++)
        {
            long k = n / sizes[i];
            n = n % sizes[i];
            if (k != 0)
            {
                groups.add(k == 1 ? one[i] : join(below1000(k, gg[i])) + " " + many[i]);
            }
        }
        List<String> low = below1000(n, g);
        if (low.isEmpty() && groups.size() > 1 && groups.get(groups.size() - 1).contains(" и "))
        {
            return String.join(" ", groups);
        }
        if (!groups.isEmpty() && low.size() > 1)
        {
            List<String> all = new ArrayList<>(groups);
            all.add(join(low));
            return String.join(" ", all);
        }
        List<String> all = new ArrayList<>(groups);
        all.addAll(low);
        return join(all);
    }

    static String cardinal(long n)
    {
        return cardinal(n, "n");
    }

    /** A digit string too long for the tables: one digit name each. */
    private static String digits(String s)
    {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < s.length(); i++)
        {
            out.add(ONES.get("n")[Character.digit(s.charAt(i), 10)]);
        }
        return String.join(" ", out);
    }

    /** cardinal() of a digit string of any length. */
    private static String cardinalOf(String digitsText, String g)
    {
        String d = Py.strip(digitsText, "0");
        if (d.length() > 12)
        {
            return digits(digitsText);
        }
        return cardinal(Py.toInt(digitsText), g);
    }

    private static final String[] ORD_ONES = {"", "първ", "втор", "трет", "четвърт", "пет", "шест", "седм", "осм", "девет"};
    private static final String[] ORD_TEENS = {"десет", "единайст", "дванайст", "тринайст", "четиринайст", "петнайст",
            "шестнайст", "седемнайст", "осемнайст", "деветнайст"};
    private static final Map<String, String> ORD_END = map("m", "и", "f", "а", "n", "о", "pl", "и");
    private static final String[] ORD_TENS = {"", "", "двайсет", "трийсет", "четиридесет", "петдесет", "шейсет",
            "седемдесет", "осемдесет", "деветдесет"};

    private static String ordWord(String stem, String g)
    {
        if (stem.equals("трет"))
        {
            return map("m", "трети", "f", "трета", "n", "трето", "pl", "трети").get(g);
        }
        return stem + ORD_END.get(g);
    }

    static String decade(long n)
    {
        String w = cardinal(n);
        if (w.endsWith(" стотин"))
        {
            String head = w.substring(0, w.length() - " стотин".length());
            int sp = head.lastIndexOf(' ');
            String num = sp < 0 ? head : head.substring(sp + 1);
            head = sp < 0 ? "" : head.substring(0, sp);
            num = num.equals("четри") ? "четири" : num;
            return (head.isEmpty() ? "" : head + " ") + num + "стотин";
        }
        String[][] pairs = {{"четирсет", "четиридесет"}, {"педесет", "петдесет"}, {"деведесет", "деветдесет"}};
        for (String[] p : pairs)
        {
            if (w.endsWith(p[0]))
            {
                return w.substring(0, w.length() - p[0].length()) + p[1];
            }
        }
        return w;
    }

    static String ordinal(long n, String g)
    {
        if (n <= 0 || n > 9999)
        {
            return cardinal(n);
        }
        int th = (int) (n / 1000);
        int rest = (int) (n % 1000);
        int h = rest / 100;
        rest = rest % 100;
        int t = rest / 10;
        int u = rest % 10;
        List<String> head = new ArrayList<>();
        if (th != 0)
        {
            head.add(th == 1 ? "хиляда" : ONES.get("f")[th] + " хиляди");
        }
        if (rest == 0 && h == 0)
        {
            return (th == 1 ? "" : ONES.get("f")[th])
                    + map("m", "хиляден", "f", "хилядна", "n", "хилядно", "pl", "хилядни").get(g);
        }
        if (rest == 0)
        {
            String[] stems = {"", "стот", "двестот", "тристот", "четиристот", "петстот", "шестстот", "седемстот",
                    "осемстот", "деветстот"};
            head.add(stems[h] + map("m", "ен", "f", "на", "n", "но", "pl", "ни").get(g));
            return join(head);
        }
        if (h != 0)
        {
            head.add(HUNDREDS[h]);
        }
        String last;
        if (t == 1)
        {
            last = ORD_TEENS[u] + ORD_END.get(g);
        }
        else if (u == 0)
        {
            last = ORD_TENS[t] + ORD_END.get(g);
        }
        else
        {
            if (t != 0)
            {
                head.add(TENS[t]);
            }
            last = ordWord(ORD_ONES[u], g);
        }
        head.add(last);
        return join(head);
    }

    private static String ordinalOf(String digitsText, String g)
    {
        return Py.strip(digitsText, "0").length() > 12 ? digits(digitsText) : ordinal(Py.toInt(digitsText), g);
    }

    // ---------------------------------------------------------------- letters and acronyms

    static final Map<String, String> LETTER = map("А", "а", "Б", "бе", "В", "ве", "Г", "ге", "Д", "де", "Е", "е",
            "Ж", "же", "З", "зе", "И", "и", "Й", "й", "К", "ка", "Л", "ле", "М", "ме", "Н", "не", "О", "о", "П", "пе",
            "Р", "ре", "С", "се", "Т", "те", "У", "у", "Ф", "фе", "Х", "ха", "Ц", "це", "Ч", "че", "Ш", "ше",
            "Щ", "ще", "Ъ", "ъ", "Ю", "ю", "Я", "я");

    private static final Set<String> ONSETS = new HashSet<>(Arrays.asList((
            "б бд бл бр в вб вг вгл вгн вгр вд вдл вж вз взр вк вкл вл вм вн вп впл впр вр вс всл всм вст вт втв "
                    + "втр вц вч вш г гв гл гм гн гр д дв дж дз дл дн др ж жв жл жр з зв здр зл зм зн зр й к кв кл "
                    + "км кн кр кс л м мл мн мр н нр п пл пн пр пс пт пч р с сб сбл сбр св свл свр сг сгл сгр сд "
                    + "сдр ск скв скл скр сл см смр сн сп спл спр ср ст стр сф сх схв схр сц сч т тв тл тр ф фл фр х "
                    + "хв хвр хл хр ц цв цр ч чл чр ш шв шк шл шм шп щ щр").split(" ")));

    static
    {
        ONSETS.add("");
    }

    private static final Pattern NOT_V_START = Py.re("[^" + V + "]*");
    private static final Pattern NOT_V_END = Py.re("[^" + V + "]*$");
    private static final Pattern NOT_V_RUN = Py.re("[^" + V + "]+");
    private static final Pattern V_RUN = Py.re("[" + V + "]{2,}");

    static boolean readable(String acr)
    {
        String w = Py.lower(acr);
        if (w.length() < 3 || !anyOf(w, V))
        {
            return false;
        }
        Matcher m = NOT_V_START.matcher(w);
        m.lookingAt();
        String first = m.group();
        Matcher e = NOT_V_END.matcher(w);
        e.find();
        if (!ONSETS.contains(first) || e.group().length() > 2)
        {
            return false;
        }
        Matcher r = NOT_V_RUN.matcher(w.substring(first.length()));
        while (r.find())
        {
            if (r.group().length() > 2)
            {
                return false;
            }
        }
        Matcher vr = V_RUN.matcher(w);
        while (vr.find())
        {
            String x = vr.group();
            if (distinct(x) < x.length())
            {
                return false;
            }
        }
        return !(w.length() == 3 && V.indexOf(w.charAt(0)) >= 0 && V.indexOf(w.charAt(1)) < 0
                && V.indexOf(w.charAt(2)) < 0);
    }

    static final Map<String, String> LATIN_LETTER = map("A", "ей", "B", "би", "C", "си", "D", "ди", "E", "и", "F", "еф",
            "G", "джи", "H", "ейч", "I", "ай", "J", "джей", "K", "кей", "L", "ел", "M", "ем", "N", "ен", "O", "о",
            "P", "пи", "Q", "кю", "R", "ар", "S", "ес", "T", "ти", "U", "ю", "V", "ви", "W", "да̀бълю",
            "X", "екс", "Y", "уа̀й", "Z", "зет");
    private static final Map<String, String> LATIN_ACRONYMS = map("OK", "окѐй");
    private static final Set<String> LATIN_CAPS_WORDS = new HashSet<>(Arrays.asList("STOP", "SALE", "HELP", "WOW",
            "LOVE", "GAME", "OVER", "FREE", "OPEN", "CLOSED", "EXIT", "BOSS", "PUSH", "PULL", "YES", "NEW", "HELLO",
            "THE", "END", "SORRY", "PLEASE", "POLICE", "TAXI", "HOTEL"));

    private static final Pattern LATIN_CONS3 = Py.re("[^aeiouy\\d]{3}");
    private static final Pattern DIGIT = Py.re("\\d");

    static boolean latinReadable(String acr)
    {
        String w = Py.lower(acr);
        int vowels = 0;
        for (int i = 0; i < w.length(); i++)
        {
            if ("aeiouy".indexOf(w.charAt(i)) >= 0)
            {
                vowels++;
            }
        }
        return w.length() >= 4 && vowels >= 2 && !LATIN_CONS3.matcher(w).find() && !DIGIT.matcher(w).find();
    }

    private static final Pattern SPELL_LATIN = Py.re("([A-Z]+)(\\d*)");

    static String spellLatin(String word)
    {
        Matcher m = SPELL_LATIN.matcher(word);
        if (!m.matches())
        {
            // Python raises here (AttributeError on None); never reached by the frontend's own patterns.
            throw new IllegalArgumentException("not a Latin acronym: " + word);
        }
        String letters = m.group(1);
        String digits = m.group(2);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < letters.length(); i++)
        {
            names.add(LATIN_LETTER.get(String.valueOf(letters.charAt(i))));
        }
        if (digits.isEmpty())
        {
            String last = names.get(names.size() - 1);
            if (!last.contains(GRAVE))
            {
                int v = lastVowel(last);
                names.set(names.size() - 1, last.substring(0, v + 1) + GRAVE + last.substring(v + 1));
            }
        }
        else
        {
            names.add(cardinalOf(digits, "m"));
        }
        return String.join(" ", names);
    }

    // ---------------------------------------------------------------- Roman numerals and Latin

    private static final String ROMAN_RE = "X{0,3}(?:IX|IV|V?I{0,3})";
    private static final Pattern ROMAN_FULL = Py.re(ROMAN_RE);
    private static final Set<String> ROMAN_FEM = set("глава", "част", "книга", "серия", "песен", "сцена", "картина",
            "точка", "година", "световна", "олимпиада");
    private static final Set<String> ROMAN_NEUT = set("действие", "издание", "поле", "ниво", "място");
    private static final Set<String> ROMAN_UNIT = set("глава", "част", "том", "книга", "клас", "действие", "песен",
            "раздел");

    static int romanValue(String s)
    {
        int sum = 0;
        for (int i = 0; i < s.length(); i++)
        {
            int x = romanDigit(s.charAt(i));
            sum += (i + 1 < s.length() && x < romanDigit(s.charAt(i + 1))) ? -x : x;
        }
        return sum;
    }

    private static int romanDigit(char c)
    {
        switch (c)
        {
            case 'I':
                return 1;
            case 'V':
                return 5;
            case 'X':
                return 10;
            default:
                throw new IllegalArgumentException("roman digit " + c);
        }
    }

    private static String romanGender(String prev, String nxt)
    {
        String p = Py.lower(prev);
        String n = Py.lower(Py.strip(nxt));
        if (ROMAN_FEM.contains(p) || ROMAN_FEM.contains(n))
        {
            return "f";
        }
        if (ROMAN_NEUT.contains(p) || ROMAN_NEUT.contains(n))
        {
            return "n";
        }
        if (n.length() >= 3 && "ая".indexOf(n.charAt(n.length() - 1)) >= 0 && !n.startsWith("век"))
        {
            return "f";
        }
        return "m";
    }

    private static final Pattern CYR_X_ROMAN = Py.re("(?<![\\w+])[ХXIV]*Х[ХXIV]*(?![\\w+])");
    private static final Pattern ROMAN = Py.re("((?:[А-Яа-я]+\\s+)?)(?<![\\w+])(?=[IVX])(" + ROMAN_RE
            + ")(?![\\w+])(\\s+[А-Яа-я]+)?");
    private static final Pattern CYR_WORD = Py.re("[А-Яа-я]+");
    private static final Pattern ROMAN_NAME_BEFORE = Py.re("(?:^|[\\s„“\\\"«(])[А-Я][а-я]+\\s$");
    private static final Pattern ROMAN_CENTURY_AFTER = Py.re("\\s+(?:век|в\\.)");
    private static final Pattern LATIN_ACR = Py.re("(?<![\\w+\\-])(?:[A-Z]{2,6}\\d{0,3}|[A-Z]\\d{1,3}|WiFi)(?![\\w+])");
    private static final Pattern DASH_LATIN = Py.re("(?<=[\\u0300а-я])-([A-Z])(?![\\w+])");

    private String expandLatin(String text0)
    {
        String text = Py.sub(CYR_X_ROMAN, text0, m -> {
            String r = m.group().replace('Х', 'X');
            return ROMAN_FULL.matcher(r).matches() && m.group().length() >= 2 ? r : m.group();
        });
        final String t1 = text;
        text = Py.sub(ROMAN, t1, m -> {
            if (m.group(2) == null || m.group(2).isEmpty())
            {
                return m.group();
            }
            String w = m.group(2);
            String prev = m.group(1) == null ? "" : m.group(1);
            String nxt = m.group(3) == null ? "" : m.group(3);
            Matcher pw = CYR_WORD.matcher(prev);
            String last = "";
            while (pw.find())
            {
                last = pw.group();
            }
            if (w.length() == 1 && !(ROMAN_NAME_BEFORE.matcher(t1.substring(0, m.start(2))).find()
                    || ROMAN_UNIT.contains(Py.lower(last))
                    || ROMAN_UNIT.contains(Py.lower(Py.strip(nxt)))
                    || ROMAN_CENTURY_AFTER.matcher(t1.substring(m.end(2))).lookingAt()))
            {
                return m.group();
            }
            return prev + ordinal(romanValue(w), romanGender(last, nxt)) + nxt;
        });
        text = Py.sub(LATIN_ACR, text, m -> {
            String w = m.group();
            if (LATIN_ACRONYMS.containsKey(w))
            {
                return LATIN_ACRONYMS.get(w);
            }
            String t = data.acronymsLatin.get(w);
            if (t != null && !t.isEmpty())
            {
                return t;
            }
            if (LATIN_CAPS_WORDS.contains(w) || latinReadable(w))
            {
                return Py.lower(w);
            }
            return spellLatin(w);
        });
        return Py.sub(DASH_LATIN, text, m -> " " + spellLatin(m.group(1)));
    }

    // ---------------------------------------------------------------- abbreviations and units

    private static final Object[][] ABBR = {
            {Py.re("\\bт\\.\\s?е\\."), "тоест"},
            {Py.re("\\bт\\.\\s?нар\\."), "така наречен"},
            {Py.re("\\bи\\s?т\\.\\s?н\\."), "и така нататък"},
            {Py.re("\\bи\\s?др\\."), "и други"},
            {Py.re("\\bпр\\.\\s?н\\.\\s?е\\."), "преди новата ера"},
            {Py.re("\\bсл\\.\\s?Хр\\."), "след Христа"},
            {Py.re("\\bпр\\.\\s?Хр\\."), "преди Христа"},
            {Py.re("\\b[дД]-р\\b"), "доктор"},
            {Py.re("\\bпроф\\."), "професор"},
            {Py.re("\\bдоц\\."), "доцент"},
            {Py.re("\\bинж\\."), "инженер"},
            {Py.re("\\bул\\."), "улица"},
            {Py.re("\\bбул\\."), "булевард"},
            {Py.re("\\bгр\\."), "град"},
            {Py.re("\\bс\\.(?=\\s+[А-Я])"), "село"},
            {Py.re("\\bобл\\."), "област"},
            {Py.re("\\bмлн\\."), "милиона"},
            {Py.re("\\bмлрд\\."), "милиарда"},
            {Py.re("\\bхил\\."), "хиляди"},
            {Py.re("\\bвкл\\."), "включително"},
            {Py.re("\\bнапр\\."), "например"},
            {Py.re("\\bстр\\."), "страница"},
            {Py.re("\\bчл\\."), "член"},
            {Py.re("\\bал\\."), "алинея"},
            {Py.re("\\bет\\.(?=\\s)"), "етаж"},
            {Py.re("\\bап\\.(?=\\s)"), "апартамент"},
            {Py.re("\\bбл\\.(?=\\s)"), "блок"},
            {Py.re("\\bвх\\.(?=\\s)"), "вход"},
            {Py.re("№\\s?"), "номер "},
    };

    private static final String[] M2 = {"квадратен метър", "квадратни метра", "m"};
    private static final String[] KM2 = {"квадратен километър", "квадратни километра", "m"};
    private static final String[] CM2 = {"квадратен сантиметър", "квадратни сантиметра", "m"};
    private static final String[] M3 = {"кубичен метър", "кубични метра", "m"};
    private static final String[] CM3 = {"кубичен сантиметър", "кубични сантиметра", "m"};
    private static final String[] KMH = {"километър в час", "километра в час", "m"};
    private static final String[] MS = {"метър в секунда", "метра в секунда", "m"};
    private static final String[] GR = {"грам", "грама", "m"};
    private static final String[] KW = {"киловат", "киловата", "m"};
    private static final String[] KWH = {"киловатчас", "киловатчаса", "m"};

    /** normalize._UNIT, in the Python dict's order (the alternation is sorted by length from it). */
    private static final LinkedHashMap<String, String[]> UNIT = new LinkedHashMap<>();

    static
    {
        unit("%", "процент", "процента", "m");
        unit("лв.", "лев", "лева", "m");
        unit("лв", "лев", "лева", "m");
        unit("€", "евро", "евро", "n");
        unit("евро", "евро", "евро", "n");
        unit("$", "долар", "долара", "m");
        unit("км", "километър", "километра", "m");
        unit("кг", "килограм", "килограма", "m");
        unit("м", "метър", "метра", "m");
        unit("см", "сантиметър", "сантиметра", "m");
        unit("мм", "милиметър", "милиметра", "m");
        unit("г.", "година", "години", "f");
        unit("ч.", "часа", "часа", "m");
        unit("мин.", "минута", "минути", "f");
        unit("°C", "градус", "градуса", "m");
        unit("°", "градус", "градуса", "m");
        unit("млн.", "милион", "милиона", "m");
        unit("млрд.", "милиард", "милиарда", "m");
        UNIT.put("м²", M2);
        UNIT.put("м2", M2);
        UNIT.put("кв. м.", M2);
        UNIT.put("кв.м.", M2);
        UNIT.put("кв. м", M2);
        UNIT.put("кв.м", M2);
        UNIT.put("км²", KM2);
        UNIT.put("км2", KM2);
        UNIT.put("кв. км", KM2);
        UNIT.put("кв.км", KM2);
        UNIT.put("см²", CM2);
        UNIT.put("см2", CM2);
        UNIT.put("м³", M3);
        UNIT.put("м3", M3);
        UNIT.put("куб. м", M3);
        UNIT.put("куб.м", M3);
        UNIT.put("см³", CM3);
        UNIT.put("см3", CM3);
        UNIT.put("км/ч", KMH);
        UNIT.put("km/h", KMH);
        UNIT.put("м/с", MS);
        UNIT.put("м/сек", MS);
        unit("л", "литър", "литра", "m");
        unit("мл", "милилитър", "милилитра", "m");
        UNIT.put("гр.", GR);
        UNIT.put("гр", GR);
        unit("мг", "милиграм", "милиграма", "m");
        unit("ха", "хектар", "хектара", "m");
        unit("дка", "декар", "декара", "m");
        UNIT.put("кВт", KW);
        UNIT.put("kW", KW);
        UNIT.put("кВтч", KWH);
        UNIT.put("kWh", KWH);
        unit("сек.", "секунда", "секунди", "f");
    }

    private static void unit(String u, String sing, String plur, String g)
    {
        UNIT.put(u, new String[]{sing, plur, g});
    }

    /** normalize._UNIT_ALONE: unit -> (singular, plural), in the comprehension's order. */
    private static final LinkedHashMap<String, String[]> UNIT_ALONE = new LinkedHashMap<>();

    static
    {
        Object[][] groups = {
                {"квадратни метри", new String[]{"м²", "м2", "кв. м.", "кв.м.", "кв. м", "кв.м"}},
                {"квадратни километри", new String[]{"км²", "км2", "кв. км", "кв.км"}},
                {"квадратни сантиметри", new String[]{"см²", "см2"}},
                {"кубични метри", new String[]{"м³", "м3", "куб. м", "куб.м"}},
                {"кубични сантиметри", new String[]{"см³", "см3"}},
                {"километри в час", new String[]{"км/ч", "km/h"}},
                {"метри в секунда", new String[]{"м/с", "м/сек"}},
                {"киловати", new String[]{"кВт", "kW"}},
                {"киловатчаса", new String[]{"кВтч", "kWh"}},
        };
        for (Object[] g : groups)
        {
            for (String u : (String[]) g[1])
            {
                UNIT_ALONE.put(u, new String[]{UNIT.get(u)[0], (String) g[0]});
            }
        }
    }

    private static final Map<String, String[]> CENTS = new HashMap<>();

    static
    {
        CENTS.put("лв.", new String[]{"стотинка", "стотинки", "f"});
        CENTS.put("лв", new String[]{"стотинка", "стотинки", "f"});
        CENTS.put("€", new String[]{"цент", "цента", "m"});
        CENTS.put("евро", new String[]{"цент", "цента", "m"});
        CENTS.put("$", new String[]{"цент", "цента", "m"});
    }

    private static final String[] MONTHS = {"януари", "февруари", "март", "април", "май", "юни", "юли", "август",
            "септември", "октомври", "ноември", "декември"};

    boolean isWord(String w)
    {
        return data.knownWords.contains(w);
    }

    static String spellAcronym(String word)
    {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < word.length(); i++)
        {
            String c = String.valueOf(word.charAt(i));
            String n = LETTER.get(c);
            names.add(n != null ? n : Py.lower(c));
        }
        String last = names.get(names.size() - 1);
        int v = lastVowel(last);
        if (v >= 0)
        {
            names.set(names.size() - 1, last.substring(0, v + 1) + GRAVE + last.substring(v + 1));
        }
        return String.join(" ", names);
    }

    /** normalize._num: int() of a number written with space / no-break-space groups. */
    private static String numDigits(String s)
    {
        return s.replace(" ", "").replace(" ", "");
    }

    private static final Pattern END_DOT_NEXT = Py.re("\\s+[А-ЯA-Z]");

    private static String endDot(Matcher m, String text)
    {
        return m.group(2).endsWith(".") && END_DOT_NEXT.matcher(text.substring(m.end())).lookingAt() ? "." : "";
    }

    private static String frac(String frac)
    {
        String rest = lstrip0(frac);
        List<String> out = new ArrayList<>(Collections.nCopies(frac.length() - rest.length(), "нула"));
        if (!rest.isEmpty())
        {
            out.add(cardinalOf(rest, "n"));
        }
        return String.join(" ", out);
    }

    private static boolean thousands(String whole, String mark, String frac)
    {
        return mark.equals(".") && frac.length() == 3 && whole.length() <= 3 && !whole.startsWith("0");
    }

    private static final Pattern MONEY_CENTS = Py.re("(.+)[.,](\\d{2})");
    private static final Pattern DEC_FULL = Py.re("(\\d+)([.,])(\\d+)");

    private static String withUnit(String nTxt, String unit)
    {
        String[] u = UNIT.get(unit);
        String sing = u[0];
        String plur = u[1];
        String g = u[2];
        Matcher mo = MONEY_CENTS.matcher(nTxt);
        boolean moOk = mo.matches();
        if (CENTS.containsKey(unit) && moOk && !mo.group(2).equals("00"))
        {
            String wholeTxt = numDigits(mo.group(1));
            long c = Py.toInt(mo.group(2));
            String[] cc = CENTS.get(unit);
            String cents = cardinal(c, cc[2]) + " " + (c == 1 ? cc[0] : cc[1]);
            if (Py.strip(wholeTxt, "0").isEmpty())
            {
                return cents;
            }
            return cardinalOf(wholeTxt, g) + " " + (isOne(wholeTxt) ? sing : plur) + " и " + cents;
        }
        Matcher dec = DEC_FULL.matcher(nTxt);
        boolean decOk = dec.matches();
        if (decOk && thousands(dec.group(1), dec.group(2), dec.group(3)))
        {
            nTxt = dec.group(1) + dec.group(3);
        }
        else if (decOk && Py.strip(dec.group(3), "0").isEmpty())
        {
            nTxt = dec.group(1);
        }
        else if (nTxt.contains(",") || nTxt.contains("."))
        {
            int cut = firstOf(nTxt, ".,");
            String whole = nTxt.substring(0, cut);
            String f = nTxt.substring(cut + 1);
            return cardinalOf(numDigits(whole), "n") + " цяло и " + frac(f) + " " + plur;
        }
        String n = numDigits(nTxt);
        if (unit.equals("млн.") || unit.equals("млрд."))
        {
            return cardinalOf(n, "m") + " " + (isOne(n) ? sing : plur);
        }
        return cardinalOf(n, g) + " " + (isOne(n) ? sing : plur);
    }

    private static boolean isOne(String digitsText)
    {
        return Py.strip(digitsText, "0").length() <= 12 && Py.toInt(digitsText) == 1;
    }

    private static String mins(long mi)
    {
        return mi == 1 ? " минута" : " минути";
    }

    private static String date(String d, String m, String y)
    {
        String out = ordinalOf(d, "m") + " " + MONTHS[(int) Py.toInt(m) - 1];
        if (y != null && !y.isEmpty())
        {
            out += " " + ordinalOf(y, "f") + " година";
        }
        return out;
    }

    // ---------------------------------------------------------------- phone numbers and "+"

    private static final String NUM = "\\d{1,3}(?:[  ]\\d{3})+|\\d+";
    private static final Pattern PHONE = Py.re("(?<![\\w+])(\\+359|0\\d{1,3})((?:[ \\u00a0\\-/]\\d{2,4}){1,4})(?![\\w])"
            + "|(?<![\\w+])(0[89]\\d{8})(?!\\w)");
    private static final Pattern PHONE_SEP = Py.re("[ \\u00a0\\-/]");

    private static String phoneGroup(String g)
    {
        String rest = lstrip0(g);
        List<String> out = new ArrayList<>(Collections.nCopies(g.length() - rest.length(), "нула"));
        if (!rest.isEmpty())
        {
            out.add(cardinalOf(rest, "n"));
        }
        return String.join(" ", out);
    }

    private static String phone(Matcher m)
    {
        List<String> groups = new ArrayList<>();
        if (m.group(3) != null)
        {
            String d = m.group(3);
            groups.add(d.substring(0, 4));
            groups.add(d.substring(4, 7));
            groups.add(d.substring(7));
        }
        else
        {
            groups.add(m.group(1));
            String body = Py.strip(m.group(2), "  -/");
            groups.addAll(Arrays.asList(PHONE_SEP.split(body, -1)));
            int digits = 0;
            for (String g : groups)
            {
                if (!g.startsWith("+"))
                {
                    digits += g.length();
                }
            }
            if (digits < 8)
            {
                return m.group();
            }
        }
        List<String> words = new ArrayList<>();
        for (String g : groups)
        {
            words.add(g.startsWith("+") ? "плюс " + cardinalOf(g.substring(1), "n") : phoneGroup(g));
        }
        return String.join(", ", words);
    }

    private static final String CYR = "А-Яа-яЀ-ЏѐѝЍ";
    private static final String CYR_V = "аеиоуъюяАЕИОУЪЮЯ";
    private static final Pattern BACKTICK = Py.re("`(?=[" + CYR_V + "])");
    private static final Pattern PLUS = Py.re("\\+");
    private static final Pattern WORD_OR_PLUS = Py.re("[\\w+]");
    private static final Pattern CYR_CHAR = Py.re("[" + CYR + "]");

    private static String plus(String text0)
    {
        final String text = Py.sub(BACKTICK, text0, "+");
        return Py.sub(PLUS, text, m -> {
            String a = m.start() == 0 ? "" : text.substring(m.start() - 1, m.start());
            String b = m.end() >= text.length() ? "" : text.substring(m.end(), m.end() + 1);
            if (!b.isEmpty() && CYR_V.contains(b)
                    && (a.isEmpty() || !WORD_OR_PLUS.matcher(a).lookingAt() || CYR_CHAR.matcher(a).lookingAt()))
            {
                return "+";
            }
            if (CYR_CHAR.matcher(a).lookingAt() || CYR_CHAR.matcher(b).lookingAt())
            {
                return "";
            }
            return " плюс ";
        });
    }

    // ---------------------------------------------------------------- _expand_bg

    private static final Pattern EQ = Py.re("\\s*=\\s*");
    private static final Pattern AT = Py.re("\\s*@\\s*");
    private static final Pattern HASH = Py.re("#");
    private static final Pattern DATE = Py.re("\\b(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})(?:\\s?(?:г\\.|год\\.))?");
    private static final Pattern RDATE = Py.re("\\b(\\d{1,2})\\.([IVXХ]{1,4})\\.(\\d{4})(?:\\s?(?:г\\.|год\\.))?");
    private static final Pattern DAY_MONTH = Py.re("\\b(\\d{1,2})\\s+(" + String.join("|", MONTHS)
            + ")(?:\\s+(\\d{4})(?:\\s?(?:г\\.|година))?)?");
    private static final String Y = "(1\\d{3}|20\\d{2})";
    private static final Pattern YEAR_RANGE = Py.re("(?i)\\b" + Y + "(\\s*(?:-|–|—|и|или|до)\\s*)" + Y
            + "\\s?(?:г\\.|год\\.)");
    private static final Pattern YEARS_RANGE = Py.re("(?i)\\b(годин(?:и|ите)\\s+)" + Y + "(\\s*(?:-|–|—|и|или|до)\\s*)"
            + Y + "\\b");
    private static final Pattern YEAR_G = Py.re("\\b(\\d{3,4})\\s?г\\.");
    private static final Pattern YEAR_WORD = Py.re("\\b(\\d{3,4})(\\s+година)");
    private static final Pattern WORD_YEAR = Py.re("(?i)\\b(годин(?:а|ата|и|ите)\\s+)(\\d{3,4})\\b");
    private static final Pattern PREP_YEAR = Py.re("(?i)\\b((?:през|в|във|от|до|след|преди|около|към|между)\\s+)"
            + "(1\\d{3}|20\\d{2})(?=\\s*(?:[.,;:!?)\\]»“”—–]|$))");
    private static final Pattern PREZ_YEAR = Py.re("(?i)\\b(през\\s+)(1\\d{3}|20\\d{2})\\b(?!-)(?!\\s*(?:%|души|човека|"
            + "души|километра|метра|лв|лева|евро|долара|години|часа|дни|пъти))");
    private static final Pattern DECADE = Py.re("\\b(\\d{2,4})-те\\b");
    private static final Pattern CLOCK = Py.re("\\b(\\d{1,2}):(\\d{2})(?:\\s?ч\\.)?");
    private static final Pattern CLOCK_DOT = Py.re("(?<![\\w.,])(\\d{1,2})[.,](\\d{2})(\\s?ч\\.|\\s+час(?:а|ът)\\b)");
    private static final Pattern ORD = Py.re("\\b(\\d+)-(ният|ния|ти|ви|ри|ми|ия|ият|я|ят|ра|та|ва|ма|во|то|мо|ро|ен|на"
            + "|но|ни|и|а|о)\\b");
    private static final Pattern UNIT_RE = Py.re("(?<![\\w.,])((?:" + NUM + ")(?:[.,]\\d+)?)\\s?("
            + alternation(UNIT.keySet()) + ")(?=[\\s.,;:!?)/]|$)");
    private static final Pattern CURRENCY_FIRST = Py.re("(?<![\\w.,])(€|\\$)\\s?((?:" + NUM + ")(?:[.,]\\d+)?)");
    private static final Pattern UNIT_ALONE_RE = Py.re("(?:(/)\\s?|(?<![\\w.,]))(" + alternation(UNIT_ALONE.keySet())
            + ")(?=[\\s.,;:!?)/]|$)");
    private static final Pattern NA_ZA_BEFORE = Py.re("(?:^|\\s)[НнЗз]а\\s+$");
    private static final Pattern DEC = Py.re("(?<![\\w.,])(" + NUM + ")([.,])(\\d+)\\b(?![.,]\\d)");
    private static final Pattern NA_BEFORE = Py.re("(?i)(?:^|\\s)на\\s+$");
    private static final Pattern INT = Py.re("(?<![\\w.,])(" + NUM + ")(?![\\w])");
    private static final Pattern SCALE_CURRENCY = Py.re("\\b(милиона|милиарда|хиляди|милион|милиард|хиляда)\\s?"
            + "(лв\\.|лв\\b|€|\\$)");
    private static final Pattern CYR_ACR = Py.re("(?<![\\w+\\u0300\\u0301])[А-ЯЍ]{2,6}(?![\\w+\\u0300\\u0301])");

    String expandBg(String text)
    {
        text = Py.sub(PHONE, text, BgNormalizer::phone);
        text = plus(text);
        text = Py.sub(EQ, text, " равно ");
        text = Py.sub(AT, text, " кльомба ");
        text = Py.sub(HASH, text, " диез ");
        text = Py.sub(DATE, text, m -> {
            long mo = Py.toInt(m.group(2));
            return 1 <= mo && mo <= 12 ? date(m.group(1), m.group(2), m.group(3)) : m.group();
        });
        text = Py.sub(RDATE, text, m -> {
            String mon = m.group(2).replace('Х', 'X');
            if (!ROMAN_FULL.matcher(mon).matches())
            {
                return m.group();
            }
            int v = romanValue(mon);
            if (!(1 <= v && v <= 12))
            {
                return m.group();
            }
            return date(m.group(1), String.valueOf(v), m.group(3));
        });
        text = Py.sub(DAY_MONTH, text, m -> ordinalOf(m.group(1), "m") + " " + m.group(2)
                + (m.group(3) != null ? " " + ordinalOf(m.group(3), "f") + " година" : ""));
        text = Py.sub(YEAR_RANGE, text, m -> ordinalOf(m.group(1), "f") + m.group(2) + ordinalOf(m.group(3), "f")
                + " година");
        text = Py.sub(YEARS_RANGE, text, m -> m.group(1) + ordinalOf(m.group(2), "f") + m.group(3)
                + ordinalOf(m.group(4), "f"));
        text = Py.sub(YEAR_G, text, m -> ordinalOf(m.group(1), "f") + " година");
        text = Py.sub(YEAR_WORD, text, m -> ordinalOf(m.group(1), "f") + m.group(2));
        text = Py.sub(WORD_YEAR, text, m -> m.group(1) + ordinalOf(m.group(2), "f"));
        text = Py.sub(PREP_YEAR, text, m -> m.group(1) + ordinalOf(m.group(2), "f"));
        text = Py.sub(PREZ_YEAR, text, m -> m.group(1) + ordinalOf(m.group(2), "f"));
        text = Py.sub(DECADE, text, m -> decade(Py.toInt(m.group(1))) + "те");
        final String tClock = text;
        text = Py.sub(CLOCK, tClock, m -> {
            boolean ch = m.group().endsWith("ч.");
            long mi = Py.toInt(m.group(2));
            return cardinal(Py.toInt(m.group(1)), "m") + (ch ? " часа" : "")
                    + (mi != 0 ? " и " + cardinal(mi, "f") + (ch ? mins(mi) : "") : "")
                    + (ch && END_DOT_NEXT.matcher(tClock.substring(m.end())).lookingAt() ? "." : "");
        });
        final String tTime = text;
        text = Py.sub(CLOCK_DOT, tTime, m -> {
            long h = Py.toInt(m.group(1));
            long mi = Py.toInt(m.group(2));
            String tail = m.group(3);
            if (h > 24 || mi > 59)
            {
                return m.group();
            }
            if (!tail.endsWith("ч."))
            {
                return cardinal(h, "m") + (mi != 0 ? " и " + cardinal(mi, "f") : "") + tail;
            }
            return cardinal(h, "m") + " часа" + (mi != 0 ? " и " + cardinal(mi, "f") + mins(mi) : "")
                    + (END_DOT_NEXT.matcher(tTime.substring(m.end())).lookingAt() ? "." : "");
        });
        text = Py.sub(ORD, text, m -> {
            String suf = m.group(2);
            if (suf.equals("ния") || suf.equals("ният"))
            {
                return ordinalOf(m.group(1), "pl") + suf.substring(2);
            }
            String g = ORD_GENDER.get(suf);
            if (g == null)
            {
                g = "m";
            }
            String w = ordinalOf(m.group(1), g);
            return w + (suf.equals("ия") || suf.equals("я") ? "я" : suf.equals("ият") || suf.equals("ят") ? "ят" : "");
        });
        final String tUnit = text;
        text = Py.sub(UNIT_RE, tUnit, m -> withUnit(m.group(1), m.group(2)) + endDot(m, tUnit));
        text = Py.sub(CURRENCY_FIRST, text, m -> withUnit(m.group(2), m.group(1)));
        final String tAlone = text;
        text = Py.sub(UNIT_ALONE_RE, tAlone, m -> {
            String[] sp = UNIT_ALONE.get(m.group(2));
            if (m.group(1) != null && !m.group(1).isEmpty())
            {
                return " на " + sp[0] + endDot(m, tAlone);
            }
            return (NA_ZA_BEFORE.matcher(tAlone.substring(0, m.start())).find() ? sp[0] : sp[1]) + endDot(m, tAlone);
        });
        final String tDec = text;
        text = Py.sub(DEC, tDec, m -> {
            String whole = m.group(1);
            String mark = m.group(2);
            String f = m.group(3);
            if (mark.equals(".") && whole.length() <= 2 && f.length() <= 2)
            {
                long w = Py.toInt(whole);
                long fr = Py.toInt(f);
                if (1 <= w && w <= 31 && 1 <= fr && fr <= 12
                        && Py.slice(tDec, m.end(), m.end() + 1).equals(".")
                        && NA_BEFORE.matcher(tDec.substring(0, m.start())).find())
                {
                    return m.group();
                }
            }
            if (thousands(whole, mark, f))
            {
                return cardinalOf(whole + f, "n");
            }
            return cardinalOf(numDigits(whole), "n") + " цяло и " + frac(f);
        });
        text = Py.sub(INT, text, m -> cardinalOf(numDigits(m.group(1)), "n"));
        for (Object[] a : ABBR)
        {
            text = Py.sub((Pattern) a[0], text, (String) a[1]);
        }
        final String tScale = text;
        text = Py.sub(SCALE_CURRENCY, tScale, m -> m.group(1) + " "
                + (m.group(2).equals("$") ? "долара" : m.group(2).equals("€") ? "евро" : "лева")
                + (m.group(2).equals("лв.") && END_DOT_NEXT.matcher(tScale.substring(m.end())).lookingAt() ? "." : ""));
        text = expandLatin(text);
        text = Py.sub(CYR_ACR, text, m -> {
            String w = m.group();
            String t = data.acronymsBg.get(w);
            if (t != null && !t.isEmpty())
            {
                return t;
            }
            if (w.length() >= 4 && isWord(Py.lower(w)))
            {
                return Py.lower(w);
            }
            return readable(w) ? Py.lower(w) : spellAcronym(w);
        });
        return text;
    }

    private static final Map<String, String> ORD_GENDER = map("ра", "f", "та", "f", "ва", "f", "ма", "f", "а", "f",
            "на", "f", "во", "n", "то", "n", "мо", "n", "ро", "n", "о", "n", "но", "n", "ни", "pl");

    // ---------------------------------------------------------------- spoken numbers, compounds

    private static final Map<String, String> SPOKEN = new HashMap<>();
    private static final Pattern SPOKEN_RE;

    static
    {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < BgTables.SPOKEN.length; i += 2)
        {
            SPOKEN.put(BgTables.SPOKEN[i], BgTables.SPOKEN[i + 1]);
            keys.add(BgTables.SPOKEN[i]);
        }
        keys.sort((a, b) -> Integer.compare(b.length(), a.length()));   // stable, like sorted(reverse=True)
        SPOKEN_RE = Py.re("\\b(" + String.join("|", keys) + ")\\b", Pattern.CASE_INSENSITIVE);
    }

    private static String spokenCase(String word, String rep)
    {
        if (word.length() > 1 && Py.isUpper(word))
        {
            return Py.upper(rep);
        }
        return Character.isUpperCase(word.charAt(0)) ? Py.upper(rep.substring(0, 1)) + rep.substring(1) : rep;
    }

    static String spokenNumbers(String text)
    {
        return Py.sub(SPOKEN_RE, text, m -> spokenCase(m.group(), SPOKEN.get(Py.lower(m.group()))));
    }

    private static final Pattern COMPOUND_RE = Py.re("(?<![\\u0400-\\u04ff\\u0300\\u0301+])[а-я]{7,}"
            + "(?![\\u0400-\\u04ff\\u0300\\u0301+])");
    private static final Set<String> COMPOUND_FIRST = new HashSet<>(Arrays.asList(("много малко няколко добре после "
            + "радио видео аудио фото кино авто био еко евро аеро гео термо теле турбо техно вице хидро електро микро "
            + "макро нано мото моно стерео метео агро ретро псевдо крипто").split(" ")));

    private static boolean twoSyllables(String w)
    {
        int n = 0;
        for (int i = 0; i < w.length(); i++)
        {
            if (V.indexOf(w.charAt(i)) >= 0)
            {
                n++;
            }
        }
        return n >= 2;
    }

    private boolean adjectiveO(String a)
    {
        return a.charAt(a.length() - 1) == 'о' && a.length() >= 4 && isWord(a)
                && isWord(a.charAt(a.length() - 2) == 'ь' ? a.substring(0, a.length() - 2) + "я"
                : a.substring(0, a.length() - 1) + "а");
    }

    private String splitCompound(String w)
    {
        if (isWord(w))
        {
            return w;
        }
        for (int i = w.length() - 4; i > 2; i--)
        {
            String a = w.substring(0, i);
            String b = w.substring(i);
            if ("ое".indexOf(a.charAt(a.length() - 1)) < 0 || !twoSyllables(a) || !twoSyllables(b))
            {
                continue;
            }
            if ((b.length() == 4 && a.length() < 5) || b.equals("тата"))
            {
                continue;
            }
            if ((COMPOUND_FIRST.contains(a) || adjectiveO(a)) && isWord(b))
            {
                return a + " " + b;
            }
        }
        return w;
    }

    String splitCompounds(String text)
    {
        return Py.sub(COMPOUND_RE, text, m -> splitCompound(m.group()));
    }

    // ---------------------------------------------------------------- symbols alone, expand()

    private static final Map<String, String> SYMBOL_NAME = map("...", "многоточие", "…", "многоточие",
            ".", "точка", ",", "запетая", ":", "двоеточие", ";", "точка и запетая", "!", "удивителна",
            "?", "въпросителна", "-", "тире", "–", "тире", "—", "тире", "(", "отваряща скоба",
            ")", "затваряща скоба", "[", "отваряща квадратна скоба", "]", "затваряща квадратна скоба",
            "{", "отваряща фигурна скоба", "}", "затваряща фигурна скоба", "\"", "кавички", "„", "кавички",
            "“", "кавички", "”", "кавички", "«", "кавички", "»", "кавички", "'", "апостроф",
            "/", "наклонена черта", "\\", "обратна наклонена черта", "|", "вертикална черта", "*", "звездичка",
            "&", "амперсанд", "%", "процент", "+", "плюс", "=", "равно", "#", "диез", "@", "кльомба",
            "_", "долна черта", "~", "тилда", "$", "долар", "€", "евро", "<", "по-малко", ">", "по-голямо",
            "§", "параграф", "№", "номер", "°", "градус");
    private static final Pattern ALNUM = Pattern.compile("[\\p{L}\\p{N}]");
    private static final Pattern SYMBOL_TOKEN = Py.re("\\.\\.\\.|\\S");

    /** normalize.alone_text: a text that is only symbols, or one letter, read as names; else null. */
    static String aloneText(String text)
    {
        String s = Py.strip(text);
        if (s.isEmpty())
        {
            return null;
        }
        if (!ALNUM.matcher(s).find())
        {
            List<String> names = new ArrayList<>();
            Matcher m = SYMBOL_TOKEN.matcher(s);
            while (m.find())
            {
                String n = SYMBOL_NAME.get(m.group());
                if (n != null)
                {
                    names.add(n);
                }
            }
            return names.isEmpty() ? null : String.join(" ", names);
        }
        String core = Py.strip(s, ".,!?…:;\"'„“”«»()[] ");
        if (core.length() == 1 && Py.isAlpha(core))
        {
            String up = Py.upper(core);
            if (LETTER.containsKey(up))
            {
                return LETTER.get(up);
            }
            if (LATIN_LETTER.containsKey(up))
            {
                return LATIN_LETTER.get(up);
            }
        }
        return null;
    }

    private static final Pattern EN_BLOCK = Py.re("(\\[en\\].*?\\[/en\\])", Pattern.DOTALL);

    /** normalize.expand. */
    String expand(String text)
    {
        StringBuilder sb = new StringBuilder();
        for (String p : Py.splitKeep(EN_BLOCK, text))
        {
            sb.append(p.startsWith("[en]") ? p : spokenNumbers(expandBg(splitCompounds(p))));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- helpers

    static Map<String, String> map(String... kv)
    {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2)
        {
            m.put(kv[i], kv[i + 1]);
        }
        return Collections.unmodifiableMap(m);
    }

    private static Set<String> set(String... s)
    {
        return new HashSet<>(Arrays.asList(s));
    }

    private static boolean anyOf(String w, String chars)
    {
        for (int i = 0; i < w.length(); i++)
        {
            if (chars.indexOf(w.charAt(i)) >= 0)
            {
                return true;
            }
        }
        return false;
    }

    private static int distinct(String s)
    {
        Set<Character> c = new HashSet<>();
        for (int i = 0; i < s.length(); i++)
        {
            c.add(s.charAt(i));
        }
        return c.size();
    }

    static int lastVowel(String s)
    {
        for (int i = s.length() - 1; i >= 0; i--)
        {
            if (V.indexOf(s.charAt(i)) >= 0)
            {
                return i;
            }
        }
        return -1;
    }

    private static int firstOf(String s, String chars)
    {
        for (int i = 0; i < s.length(); i++)
        {
            if (chars.indexOf(s.charAt(i)) >= 0)
            {
                return i;
            }
        }
        return -1;
    }

    private static String lstrip0(String s)
    {
        int i = 0;
        while (i < s.length() && s.charAt(i) == '0')
        {
            i++;
        }
        return s.substring(i);
    }

    /** {@code '|'.join(re.escape(u) for u in sorted(units, key=len, reverse=True))}. */
    private static String alternation(java.util.Collection<String> units)
    {
        List<String> sorted = new ArrayList<>(units);
        sorted.sort((a, b) -> Integer.compare(b.length(), a.length()));
        List<String> esc = new ArrayList<>();
        for (String u : sorted)
        {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < u.length(); i++)
            {
                char c = u.charAt(i);
                if (c < 128 && !Character.isLetterOrDigit(c))
                {
                    sb.append('\\');
                }
                sb.append(c);
            }
            esc.add(sb.toString());
        }
        return String.join("|", esc);
    }

    static String nfc(String s)
    {
        return Normalizer.normalize(s, Normalizer.Form.NFC);
    }
}
