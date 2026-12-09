package com.nimbusbg.bgtts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Random token soup (numbers in every format, units, dates, Roman numerals, acronyms, Latin words,
 * abbreviations, punctuation) through the normalizer, normalize_text and text_to_ipa, against the
 * Python package ({@code parity/fuzz.json}, from {@code tools/gen_fuzz.py}). Inputs where Python
 * raises are skipped: the Java port reads those instead (README, "Deliberate differences").
 */
public class NormalizerFuzzParityTest
{
    private static String ok(JsonObject c, String key)
    {
        JsonObject r = c.getAsJsonObject(key);
        return r.has("ok") && !r.get("ok").isJsonNull() ? r.get("ok").getAsString() : null;
    }

    @Test
    public void tokenSoup_matchesPython() throws IOException
    {
        BgData data = TestData.load();
        BgNormalizer n = new BgNormalizer(data);
        BgText t = new BgText(data, n);
        String path = System.getProperty("bgtts.fuzz");
        JsonObject fixture;
        try (InputStream in = path != null ? new FileInputStream(path)
                : NormalizerFuzzParityTest.class.getResourceAsStream("/parity/fuzz.json"))
        {
            fixture = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
        int checked = 0;
        for (JsonElement e : fixture.getAsJsonArray("cases"))
        {
            JsonObject c = e.getAsJsonObject();
            String text = c.get("text").getAsString();
            String want = ok(c, "expand");
            if (want != null)
            {
                assertEquals("expand: " + text, want, n.expand(BgNormalizer.nfc(text)));
            }
            want = ok(c, "normtext");
            if (want != null)
            {
                assertEquals("normtext: " + text, want, t.normalizeText(text, BgText.NONE));
            }
            want = ok(c, "ipa");
            if (want != null)
            {
                assertEquals("ipa: " + text, want, t.textToIpa(text));
                checked++;
            }
            JsonObject alone = c.getAsJsonObject("alone");
            if (alone.has("ok"))
            {
                String a = alone.get("ok").isJsonNull() ? null : alone.get("ok").getAsString();
                assertEquals("alone: " + text, a, BgNormalizer.aloneText(text));
            }
        }
        assertTrue(checked > 500);
    }
}
