package com.nimbusbg.bgtts;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The Java frontend against the Python package itself: {@code parity/frontend.json} holds, for each
 * corpus text, what bgmtts2 0.4.1 produced at every stage (normalizer, stress-model input, the
 * model's choices, the stressed text, the sentences with their IPA and symbol ids, and the frames
 * from the text model's durations). Regenerate it with {@code tools/gen_fixtures.py} (README).
 * Nothing here needs the ONNX graphs: the model's outputs are part of the fixture.
 */
public class FrontendParityTest
{
    private static BgData data;
    private static JsonObject fixture;

    @BeforeClass
    public static void load() throws IOException
    {
        data = TestData.load();
        String path = System.getProperty("bgtts.fixture");
        try (InputStream in = path != null ? new FileInputStream(path)
                : FrontendParityTest.class.getResourceAsStream("/parity/frontend.json"))
        {
            fixture = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static List<JsonObject> cases()
    {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement e : fixture.getAsJsonArray("cases"))
        {
            out.add(e.getAsJsonObject());
        }
        return out;
    }

    private static String ok(JsonObject c, String key)
    {
        JsonObject r = c.getAsJsonObject(key);
        return r.has("ok") ? r.get("ok").getAsString() : null;
    }

    private static long[] longs(JsonArray a)
    {
        long[] r = new long[a.size()];
        for (int i = 0; i < r.length; i++)
        {
            r[i] = a.get(i).getAsLong();
        }
        return r;
    }

    private static int[] ints(JsonArray a)
    {
        int[] r = new int[a.size()];
        for (int i = 0; i < r.length; i++)
        {
            r[i] = a.get(i).getAsInt();
        }
        return r;
    }

    @Test
    public void normalizerExpand_matchesPython()
    {
        BgNormalizer n = new BgNormalizer(data);
        int checked = 0;
        for (JsonObject c : cases())
        {
            String want = ok(c, "expand");
            if (want == null)
            {
                continue;
            }
            String text = BgNormalizer.nfc(c.get("text").getAsString());
            assertEquals(c.get("text").getAsString(), want, n.expand(text));
            checked++;
        }
        assertTrue(checked > 100);
    }

    @Test
    public void normalizeText_matchesPython()
    {
        BgText t = new BgText(data, new BgNormalizer(data));
        for (JsonObject c : cases())
        {
            String want = ok(c, "normtext");
            if (want != null)
            {
                assertEquals(c.get("text").getAsString(), want, t.normalizeText(c.get("text").getAsString(), BgText.NONE));
            }
        }
    }

    @Test
    public void stressModelInput_andStressedText_matchPython()
    {
        BgText t = new BgText(data, new BgNormalizer(data));
        BgStress s = new BgStress(data, t);
        for (JsonObject c : cases())
        {
            String text = c.get("text").getAsString();
            if (!c.has("features"))
            {
                continue;
            }
            BgStress.Prepared p = s.prepare(text);
            JsonArray feats = c.getAsJsonArray("features");
            assertEquals(text, feats.size(), p.features.size());
            List<int[]> preds = new ArrayList<>();
            for (int i = 0; i < feats.size(); i++)
            {
                JsonElement fe = feats.get(i);
                BgStress.Features f = p.features.get(i);
                if (fe.isJsonNull())
                {
                    assertNull(text, f);
                }
                else
                {
                    JsonObject o = fe.getAsJsonObject();
                    assertArrayEquals(text, longs(o.getAsJsonArray("ids")), f.ids);
                    assertArrayEquals(text, longs(o.getAsJsonArray("tok_word")), f.tokWord);
                    assertArrayEquals(text, longs(o.getAsJsonArray("chars")), f.chars);
                    assertArrayEquals(text, longs(o.getAsJsonArray("vpos")), f.vpos);
                    JsonArray vm = o.getAsJsonArray("vmask");
                    for (int k = 0; k < vm.size(); k++)
                    {
                        assertEquals(text, vm.get(k).getAsBoolean(), f.vmask[k]);
                    }
                    JsonArray cap = o.getAsJsonArray("cap");
                    for (int k = 0; k < cap.size(); k++)
                    {
                        assertEquals(text, cap.get(k).getAsFloat(), f.cap[k], 0f);
                    }
                    assertEquals(text, o.get("Nw").getAsInt(), f.nw);
                    assertEquals(text, o.get("L").getAsInt(), f.l);
                    assertEquals(text, o.get("V").getAsInt(), f.v);
                }
                JsonElement pe = c.getAsJsonArray("preds").get(i);
                preds.add(pe.isJsonNull() ? null : ints(pe.getAsJsonArray()));
            }
            String want = ok(c, "stressed");
            if (want != null)
            {
                assertEquals(text, want, BgStress.finish(p, preds));
            }
        }
    }

    @Test
    public void sentencesIpaIdsAndFrames_matchPython()
    {
        BgTtsEngine e = BgTtsEngine.frontendOnly(data);
        long space = data.symbols.get(' ');
        Set<Long> punct = new HashSet<>();
        for (char ch : ".,!?;:—…\"'«»“”–()".toCharArray())
        {
            Integer id = data.symbols.get(ch);
            if (id != null)
            {
                punct.add((long) id);
            }
        }
        int sentences = 0;
        for (JsonObject c : cases())
        {
            if (!c.has("jobs"))
            {
                continue;
            }
            String stressed = ok(c, "stressed");
            JsonArray jobs = c.getAsJsonArray("jobs");
            List<String> got = BgTtsEngine.sentences(stressed);
            if (!c.get("text").getAsString().contains("[")
                    && BgNormalizer.aloneText(c.get("text").getAsString()) == null)
            {
                // One voice, one segment: the stressed text's sentences are the jobs.
                assertEquals(c.get("text").getAsString(), jobs.size(), got.size());
            }
            for (int i = 0; i < jobs.size(); i++)
            {
                JsonObject j = jobs.get(i).getAsJsonObject();
                String sentence = j.get("sentence").getAsString();
                String ipa = ok(j, "ipa");
                if (ipa == null)
                {
                    continue;
                }
                assertEquals(sentence, ipa, e.ipa(sentence));
                long[] ids = longs(j.getAsJsonArray("ids"));
                assertArrayEquals(sentence, ids, e.symbolIds(sentence));
                JsonArray dj = j.getAsJsonArray("dur");
                float[] dur = new float[dj.size()];
                for (int k = 0; k < dur.length; k++)
                {
                    dur[k] = dj.get(k).getAsFloat();
                }
                assertArrayEquals(sentence, ints(j.getAsJsonArray("frames")),
                        BgDsp.frames(ids, dur, 1.0, 1, space, punct));
                sentences++;
            }
        }
        assertTrue(sentences > 100);
    }

    @Test
    public void jobs_followVoiceTagsAndAloneText()
    {
        // The model is not needed for texts whose words are all marked or single-vowel.
        BgTtsEngine e = BgTtsEngine.frontendOnly(data);
        List<BgTtsEngine.Job> jobs = e.jobs("[мъж2] Да̀. [жена] Нѐ!", 0);
        assertEquals(2, jobs.size());
        assertEquals(3, jobs.get(0).voice);
        assertEquals(0, jobs.get(1).voice);
        assertEquals("въпросителна", BgNormalizer.aloneText(" ? "));
        assertEquals("те", BgNormalizer.aloneText("т"));
    }

    @Test
    public void dsp_matchesPython()
    {
        JsonObject d = fixture.getAsJsonObject("dsp");
        JsonArray xj = d.getAsJsonArray("x");
        float[] x = new float[xj.size()];
        for (int i = 0; i < x.length; i++)
        {
            x[i] = xj.get(i).getAsFloat();
        }
        assertClose(d.getAsJsonArray("deess"), BgDsp.deEss(x), 1e-5f);
        float[] x15 = new float[x.length];
        for (int i = 0; i < x.length; i++)
        {
            x15[i] = x[i] * 1.5f;
        }
        for (int vi = 0; vi < 5; vi++)
        {
            assertClose(d.getAsJsonArray("gain").get(vi).getAsJsonArray(), BgDsp.gain(x15, vi), 1e-6f);
        }
        assertClose(d.getAsJsonArray("pausefit_q"), BgDsp.pauseFit(x, "Какво?", 1.0, null), 0f);
        assertEquals(d.get("pausefit_dots").getAsInt(), BgDsp.pauseFit(x, "Нещо…", 1.0, null).length);
        assertEquals(d.get("pausefit_quote").getAsInt(), BgDsp.pauseFit(x, "Да!“ ", 1.0, null).length);
        assertEquals(d.get("pausefit_plain").getAsInt(), BgDsp.pauseFit(x, "Да", 1.0, null).length);
    }

    private static void assertClose(JsonArray want, float[] got, float tol)
    {
        assertEquals(want.size(), got.length);
        for (int i = 0; i < got.length; i++)
        {
            assertEquals("sample " + i, want.get(i).getAsFloat(), got[i], tol);
        }
    }
}
