package com.nimbusbg.bgtts;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The bgmtts2 0.4.1 data tables ({@code data/} of the Python wheel, shipped as this module's assets
 * under {@code bgtts/}): the stress tokenizer's vocabulary (also the normalizer's word list), the
 * Cyrillic and Latin acronym readings, the English-word table and the voice model's symbol list.
 * Immutable once loaded; load it once per process (about 1.5 MB of text).
 */
public final class BgData
{
    /** Asset folder (and file names) inside this module. */
    public static final String ASSET_DIR = "bgtts";
    static final String VOCAB = "vocab.txt";
    static final String ACRONYMS_BG = "acronyms_bg.tsv";
    static final String ACRONYMS_LATIN = "acronyms_latin.tsv";
    /** The wheel's en_bg.tsv.gz, stored unpacked (AAPT would unpack a .gz asset and drop the suffix anyway). */
    static final String EN_BG = "en_bg.tsv";
    static final String SYMBOLS = "symbols.json";

    /** Opens one of the data files by name. */
    public interface Opener
    {
        InputStream open(String name) throws IOException;
    }

    final Map<String, Integer> vocab;
    final Set<String> knownWords;
    final Map<String, String> acronymsBg;
    final Map<String, String> acronymsLatin;
    final Map<String, String> enBg;
    final Map<Character, Integer> symbols;

    private BgData(Map<String, Integer> vocab, Set<String> knownWords, Map<String, String> acronymsBg,
                   Map<String, String> acronymsLatin, Map<String, String> enBg, Map<Character, Integer> symbols)
    {
        this.vocab = vocab;
        this.knownWords = knownWords;
        this.acronymsBg = acronymsBg;
        this.acronymsLatin = acronymsLatin;
        this.enBg = enBg;
        this.symbols = symbols;
    }

    public static BgData load(Opener opener) throws IOException
    {
        String vocabText = read(opener, VOCAB);
        // stress.load: {w: i for i, w in enumerate(text.split('\n'))} (a later duplicate wins).
        Map<String, Integer> vocab = new HashMap<>();
        Set<String> known = new HashSet<>();
        String[] lines = vocabText.split("\n", -1);
        for (int i = 0; i < lines.length; i++)
        {
            vocab.put(lines[i], i);
            // normalize._known_words: NFC, no '##' pieces, no empty line.
            if (!lines[i].isEmpty() && !lines[i].startsWith("##"))
            {
                known.add(Normalizer.normalize(lines[i], Normalizer.Form.NFC));
            }
        }
        Map<String, String> enBg = new HashMap<>();
        for (String l : read(opener, EN_BG).split("\r\n|\n|\r"))
        {
            int tab = l.indexOf('\t');
            if (tab >= 0)
            {
                enBg.put(l.substring(0, tab), l.substring(tab + 1));
            }
        }
        return new BgData(Collections.unmodifiableMap(vocab), Collections.unmodifiableSet(known),
                acronyms(read(opener, ACRONYMS_BG)), acronyms(read(opener, ACRONYMS_LATIN)),
                Collections.unmodifiableMap(enBg), symbols(read(opener, SYMBOLS)));
    }

    /** normalize.acronym_table: column 0 -> column 1, ѐ/ѝ decomposed, '#' lines skipped. */
    private static Map<String, String> acronyms(String text)
    {
        Map<String, String> out = new HashMap<>();
        for (String l : text.split("\n"))
        {
            String[] r = l.split("\t", -1);
            if (r.length > 1 && !r[0].startsWith("#"))
            {
                out.put(r[0], r[1].replace("ѐ", "ѐ").replace("ѝ", "ѝ"));
            }
        }
        return Collections.unmodifiableMap(out);
    }

    /** tts.TTS: {s: i for i, s in enumerate(json list)} - a later duplicate wins. */
    static Map<Character, Integer> symbols(String json)
    {
        Map<Character, Integer> out = new HashMap<>();
        int i = 0;
        int idx = 0;
        while ((i = json.indexOf('"', i)) >= 0)
        {
            StringBuilder s = new StringBuilder();
            i++;
            while (json.charAt(i) != '"')
            {
                char c = json.charAt(i);
                if (c == '\\')
                {
                    char e = json.charAt(++i);
                    if (e == 'u')
                    {
                        s.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                        i += 4;
                    }
                    else
                    {
                        s.append(e);
                    }
                }
                else
                {
                    s.append(c);
                }
                i++;
            }
            i++;
            if (s.length() != 1)
            {
                throw new IllegalStateException("symbol " + idx + " is not one char: " + s);
            }
            out.put(s.charAt(0), idx++);
        }
        return Collections.unmodifiableMap(out);
    }

    private static String read(Opener opener, String name) throws IOException
    {
        try (InputStream in = opener.open(name))
        {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0)
            {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
