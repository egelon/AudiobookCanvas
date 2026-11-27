package com.nimbusbg.soundgen;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Test;

/**
 * Checks GemmaTokenizer against ids produced by the official sentencepiece library on the SA3
 * tokenizer.model. The model is never committed: point SA3_TOKENIZER at a local copy (it ships in
 * Stability-AI/stable-audio-3 optimized/tflite/models/tokenizer.model); the test is skipped otherwise.
 */
public class GemmaTokenizerTest {

    @Test
    public void matchesOfficialSentencePiece() throws Exception {
        String path = System.getenv("SA3_TOKENIZER");
        assumeTrue("SA3_TOKENIZER not set - skipping", path != null && new File(path).isFile());
        GemmaTokenizer tok = new GemmaTokenizer(new File(path));
        assertEquals(256000, tok.vocabSize());

        int checked = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                getClass().getResourceAsStream("/tokenizer_vectors.tsv"), StandardCharsets.US_ASCII))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.startsWith("#")) continue;
                int tab = line.indexOf('\t');
                String csv = line.substring(0, tab);
                int[] want = csv.isEmpty() ? new int[0]
                        : Arrays.stream(csv.split(",")).mapToInt(Integer::parseInt).toArray();
                String text = new String(hex(line.substring(tab + 1)), StandardCharsets.UTF_8);
                assertArrayEquals("prompt: " + text, want, tok.encode(text));
                checked++;
            }
        }
        assertEquals(41, checked);
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
