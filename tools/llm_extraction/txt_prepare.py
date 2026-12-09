"""Turns a plain-text book (any language, UTF-8, BOM and CRLF allowed) into a lab book with NO reference: for
chain.py (which makes its own cast, scenes and cues) and the passes after it.

python -I txt_prepare.py <book.txt> <name> <language code, e.g. bg_BG> [budget tokens, default 1500]
Writes data/reference_<name>.json and data/segments_<name>.json (gitignored: they quote the book). Chunks are
whole lines packed under the token budget with the app's estimate (4 characters per token); offsets are BYTE
offsets into the file, as the app stores them (device_prepare.py does the same); segments come from the app's
DialogueSplitter (SplitDump.java, JDK 11+ via JAVA_HOME) with the given language code as its hint.
"""
import json, math, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from pdnc_prepare import split_chunks

PATH, NAME, LANG = sys.argv[1], sys.argv[2], sys.argv[3]
BUDGET = int(sys.argv[4]) if len(sys.argv) > 4 else 1500
ROOT = os.path.dirname(os.path.abspath(__file__))
raw = open(PATH, "rb").read()


def char_to_byte_map(b):
    """Byte offset of every Java char of b decoded as UTF-8 (a malformed byte = one U+FFFD, as Java decodes it)."""
    m, p = [], 0
    while p < len(b):
        n = 1 if b[p] < 0x80 else 2 if 0xC0 <= b[p] < 0xE0 else 3 if 0xE0 <= b[p] < 0xF0 else 4 if 0xF0 <= b[p] < 0xF8 else 0
        try:
            ch = b[p:p + n].decode("utf-8") if n else None
        except UnicodeDecodeError:
            ch = None
        if ch is None:
            m.append(p); p += 1; continue
        m += [p] * (2 if ord(ch) > 0xFFFF else 1)
        p += n
    m.append(len(b))
    return m


C2B = char_to_byte_map(raw)
B2C = {bb: c for c, bb in enumerate(C2B)}

# every non-blank line is a unit for packing (byte spans, the line's \r included)
lines, pos = [], 3 if raw.startswith(b"\xef\xbb\xbf") else 0
for ln in raw[pos:].split(b"\n"):
    if ln.strip():
        lines.append((pos, pos + len(ln)))
    pos += len(ln) + 1
chunks, a, tok = [], None, 0
for s, e in lines:
    t = math.ceil(len(raw[s:e].decode("utf-8", "replace")) / 4.0)
    if a is not None and tok + t > BUDGET:
        chunks.append((a, last))
        a, tok = None, 0
    a = s if a is None else a
    last, tok = e, tok + t
if a is not None:
    chunks.append((a, last))

cut = split_chunks(PATH, [(B2C[x], B2C[y]) for x, y in chunks], LANG)


def line_index(starts, off):
    k = 0
    for i, s in enumerate(starts):
        if s <= off:
            k = i
    return k


ref_chunks, seg_chunks = [], []
for ci, (a, e) in enumerate(chunks):
    starts, p = [], a
    for ln in raw[a:e].split(b"\n"):
        starts.append(p)
        p += len(ln) + 1
    segs = [{"input_line": line_index(starts, C2B[x]), "kind": kind,
             "text": raw[C2B[x]:C2B[y]].decode("utf-8", "replace"), "start_offset": C2B[x], "end_offset": C2B[y]}
            for kind, x, y in cut.get(ci, [])]
    ref_chunks.append({"index": ci, "block_id": ci, "start_offset": a, "end_offset": e,
                       "input_lines": raw[a:e].decode("utf-8", "replace").split("\n"),
                       "previous_chunk": raw[chunks[ci - 1][0]:chunks[ci - 1][1]].decode("utf-8", "replace") if ci else None,
                       "roster_before": "",
                       "reference": {"cast_in_chunk": [], "scene_breakdown": [], "ner_block": []}})
    seg_chunks.append({"index": ci, "segments": segs})

out = {"_about": f"Plain-text book {os.path.basename(PATH)} cut into {len(chunks)} chunks; NO reference (chain.py "
                 "makes the cast, scenes and cues).",
       "book_profile": {"language": LANG, "title": os.path.splitext(os.path.basename(PATH))[0], "author": "",
                        "narration_pov": None, "genre": None},
       "full_cast": [], "chunks": ref_chunks}
d = os.path.join(ROOT, "data")
json.dump(out, open(os.path.join(d, f"reference_{NAME}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
json.dump(seg_chunks, open(os.path.join(d, f"segments_{NAME}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print(f"{NAME}: {len(chunks)} chunks, {sum(len(c['segments']) for c in seg_chunks)} segments "
      f"({sum(s['kind'] == 'SPEECH' for c in seg_chunks for s in c['segments'])} speech)")
