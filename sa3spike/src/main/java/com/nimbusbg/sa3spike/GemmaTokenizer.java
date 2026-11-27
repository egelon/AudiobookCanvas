package com.nimbusbg.sa3spike;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Pure-Java SentencePiece BPE encoder for the Gemma {@code tokenizer.model} that Stable Audio 3's
 * T5Gemma text encoder uses. Reproduces {@code SentencePieceProcessor.Encode(text)} for this model's
 * settings only: BPE, identity normalizer, no dummy prefix, spaces escaped to U+2581, user-defined
 * symbols matched atomically (and never merged), byte fallback for out-of-vocab characters. No BOS/EOS
 * is added (the SA3 reference feeds raw {@code Encode(prompt)}). Verified by GemmaTokenizerTest against
 * vectors produced by the official sentencepiece library.
 */
public final class GemmaTokenizer {
    private static final int NORMAL = 1, UNKNOWN = 2, CONTROL = 3, USER_DEFINED = 4, UNUSED = 5, BYTE = 6;
    private static final String SPACE = "▁";

    private final Map<String, Integer> pieces = new HashMap<>();   // NORMAL, USER_DEFINED, UNUSED
    private final Map<String, Integer> reserved = new HashMap<>(); // UNKNOWN, CONTROL, BYTE
    private final List<String> userDefined = new ArrayList<>();
    private final int[] byteIds = new int[256];
    private float[] scores;
    private int unkId = -1;

    public GemmaTokenizer(File modelFile) throws IOException {
        parseModel(Files.readAllBytes(modelFile.toPath()));
        if (unkId < 0) throw new IOException("tokenizer has no <unk> piece");
        for (int b : byteIds) if (b < 0) throw new IOException("tokenizer lacks a byte-fallback piece");
    }

    public int vocabSize() { return scores.length; }

    public int[] encode(String text) {
        String norm = text.replace(" ", SPACE);
        // Split into initial symbols: longest user-defined match (frozen) or one code point.
        List<Sym> syms = new ArrayList<>();
        int i = 0;
        while (i < norm.length()) {
            int len = 0;
            for (String u : userDefined) {
                if (u.length() > len && norm.startsWith(u, i)) len = u.length();
            }
            boolean freeze = len > 0;
            if (!freeze) len = Character.charCount(norm.codePointAt(i));
            Sym s = new Sym(norm.substring(i, i + len), freeze);
            s.prev = syms.size() - 1;
            syms.add(s);
            i += len;
        }
        for (int k = 0; k < syms.size(); k++) syms.get(k).next = k + 1 < syms.size() ? k + 1 : -1;

        PriorityQueue<Pair> agenda = new PriorityQueue<>((a, b) ->
                a.score != b.score ? Float.compare(b.score, a.score) : Integer.compare(a.left, b.left));
        for (int k = 1; k < syms.size(); k++) addPair(syms, agenda, k - 1, k);
        while (!agenda.isEmpty()) {
            Pair p = agenda.poll();
            Sym l = syms.get(p.left), r = syms.get(p.right);
            if (l.piece.isEmpty() || r.piece.isEmpty() || l.piece.length() + r.piece.length() != p.size) continue;
            l.piece = l.piece + r.piece;
            r.piece = "";
            l.next = r.next;
            if (r.next >= 0) syms.get(r.next).prev = p.left;
            addPair(syms, agenda, l.prev, p.left);
            addPair(syms, agenda, p.left, l.next);
        }

        List<Integer> out = new ArrayList<>();
        for (int k = syms.isEmpty() ? -1 : 0; k >= 0; k = syms.get(k).next) {
            String piece = syms.get(k).piece;
            Integer id = reserved.get(piece);
            if (id == null) id = pieces.get(piece);
            if (id == null || id == unkId) {
                for (byte b : piece.getBytes(StandardCharsets.UTF_8)) out.add(byteIds[b & 0xff]);
            } else {
                out.add(id);
            }
        }
        int[] ids = new int[out.size()];
        for (int k = 0; k < ids.length; k++) ids[k] = out.get(k);
        return ids;
    }

    private void addPair(List<Sym> syms, PriorityQueue<Pair> agenda, int left, int right) {
        if (left < 0 || right < 0) return;
        Sym l = syms.get(left), r = syms.get(right);
        if (l.freeze || r.freeze) return;
        String merged = l.piece + r.piece;
        Integer id = pieces.get(merged);
        if (id == null) return;
        agenda.add(new Pair(left, right, scores[id], merged.length()));
    }

    // ── Minimal protobuf reader for sentencepiece ModelProto (field 1 = repeated SentencePiece) ──
    private void parseModel(byte[] buf) throws IOException {
        java.util.Arrays.fill(byteIds, -1);
        List<Float> sc = new ArrayList<>();
        int[] pos = {0};
        while (pos[0] < buf.length) {
            long key = varint(buf, pos);
            int field = (int) (key >>> 3), wire = (int) (key & 7);
            if (field == 1 && wire == 2) {
                int len = (int) varint(buf, pos);
                int end = pos[0] + len;
                String piece = "";
                float score = 0f;
                int type = NORMAL;
                while (pos[0] < end) {
                    long k = varint(buf, pos);
                    int f = (int) (k >>> 3), w = (int) (k & 7);
                    if (f == 1 && w == 2) {
                        int n = (int) varint(buf, pos);
                        piece = new String(buf, pos[0], n, StandardCharsets.UTF_8);
                        pos[0] += n;
                    } else if (f == 2 && w == 5) {
                        score = Float.intBitsToFloat((buf[pos[0]] & 0xff) | (buf[pos[0] + 1] & 0xff) << 8
                                | (buf[pos[0] + 2] & 0xff) << 16 | (buf[pos[0] + 3] & 0xff) << 24);
                        pos[0] += 4;
                    } else if (f == 3 && w == 0) {
                        type = (int) varint(buf, pos);
                    } else {
                        skip(buf, pos, w);
                    }
                }
                int id = sc.size();
                sc.add(score);
                if (type == NORMAL || type == USER_DEFINED || type == UNUSED) pieces.put(piece, id);
                else reserved.put(piece, id);
                if (type == USER_DEFINED) userDefined.add(piece);
                if (type == UNKNOWN) unkId = id;
                if (type == BYTE && piece.length() == 6 && piece.startsWith("<0x")) {
                    byteIds[Integer.parseInt(piece.substring(3, 5), 16)] = id;
                }
            } else {
                skip(buf, pos, wire);
            }
        }
        scores = new float[sc.size()];
        for (int k = 0; k < scores.length; k++) scores[k] = sc.get(k);
    }

    private static long varint(byte[] b, int[] pos) throws IOException {
        long v = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (pos[0] >= b.length) throw new IOException("truncated varint");
            int x = b[pos[0]++] & 0xff;
            v |= (long) (x & 0x7f) << shift;
            if ((x & 0x80) == 0) return v;
        }
        throw new IOException("bad varint");
    }

    private static void skip(byte[] b, int[] pos, int wire) throws IOException {
        switch (wire) {
            case 0: varint(b, pos); break;
            case 1: pos[0] += 8; break;
            case 2: { int n = (int) varint(b, pos); pos[0] += n; break; } // not `pos[0] += varint(..)`: Java reads pos[0] first
            case 5: pos[0] += 4; break;
            default: throw new IOException("unsupported wire type " + wire);
        }
    }

    private static final class Sym {
        String piece;
        final boolean freeze;
        int prev, next;
        Sym(String piece, boolean freeze) { this.piece = piece; this.freeze = freeze; }
    }

    private static final class Pair {
        final int left, right, size;
        final float score;
        Pair(int left, int right, float score, int size) {
            this.left = left; this.right = right; this.score = score; this.size = size;
        }
    }
}
