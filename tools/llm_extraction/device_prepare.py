"""Turns a project the app processed on the phone (any analysis provider) into a lab book.

python -I device_prepare.py <device_dir> <project_id> <book_file> <name> [language]
  <device_dir> holds the pulled Room DB (Audiobook_Projects + -wal/-shm) and the book copy
  (adb exec-out run-as com.nimbusbg.audiobookcanvas cat files/book_<projectId>.txt).
Writes data/reference_<name>.json and data/segments_<name>.json (gitignored: they quote the book); then run any
lab script with LAB_BOOK=<name>.

Unlike extract_reference.py (gpt-5.4's stored output, whose scene numbers needed realigning), the stored scenes
here are taken as they are: their byte spans map straight onto the chunk's input lines. The reference is what
the APP stored (cast, speakers, scenes and their sound cues), so it is upstream for later passes, not a gold
standard. Only processed chunks are kept; segments come from the app's DialogueSplitter (SplitDump.java; JDK 11+
via JAVA_HOME).
"""
import json, os, sqlite3, sys

from pdnc_prepare import split_chunks

D, PID, BOOK, NAME = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
LANG = sys.argv[5] if len(sys.argv) > 5 else "en"
ROOT = os.path.dirname(os.path.abspath(__file__))

db = sqlite3.connect(os.path.join(D, "Audiobook_Projects"))
db.row_factory = sqlite3.Row
raw = open(os.path.join(D, BOOK), "rb").read()

data = db.execute("select * from audiobookData where project_id=?", (PID,)).fetchone()
state = db.execute("select * from projectProcessingState where project_id=?", (PID,)).fetchone()
chars = {r["id"]: dict(r) for r in db.execute("select * from storyCharacter where project_id=?", (PID,))}
aliases = {}
for r in db.execute("select * from characterAlias where project_id=?", (PID,)):
    aliases.setdefault(r["canonical_character_id"], []).append(r["alias"])
blocks = [dict(r) for r in db.execute("select * from textBlock where project_id=? order by start_offset", (PID,))]
done = [b for b in blocks if b["state"] in ("NOT_REVIEWED", "REVIEWED")]


def line_starts(a, b):
    starts, pos = [], a
    for ln in raw[a:b].split(b"\n"):
        starts.append(pos)
        pos += len(ln) + 1
    return starts


def line_index(starts, off):
    k = 0
    for i, s in enumerate(starts):
        if s <= off:
            k = i
    return k




def char_to_byte_map(b):
    """Byte offset of every Java char of b decoded as UTF-8 (a malformed byte = one U+FFFD, as Java decodes it);
    SplitDump speaks Java char offsets, the app's spans are bytes."""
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
segs_by_chunk = split_chunks(os.path.join(D, BOOK), [(B2C[b["start_offset"]], B2C[b["end_offset"]]) for b in done], LANG)
segs_by_chunk = {k: [(kind, C2B[x], C2B[y]) for kind, x, y in v] for k, v in segs_by_chunk.items()}
chunks, seg_chunks = [], []
for ci, b in enumerate(done):
    a, e = b["start_offset"], b["end_offset"]
    starts = line_starts(a, e)
    ner = [{"line": r["line"], "canonical_name": r["character_name"], "emotion": r["emotion"] or "",
            "mood": r["mood"] or "", "performance": r["performance"] or "",
            "input_line": line_index(starts, r["start_offset"]),
            "start_offset": r["start_offset"], "end_offset": r["end_offset"]}
           for r in db.execute("select * from characterLine where project_id=? and start_offset>=? and start_offset<? "
                               "order by start_offset", (PID, a, e))]
    scenes = []
    for r in db.execute("select * from scene where project_id=? and start_offset<? and end_offset>? order by start_offset",
                        (PID, e, a)):
        s0 = line_index(starts, max(a, r["start_offset"]))
        s1 = line_index(starts, min(e, r["end_offset"]) - 1)
        scenes.append({"scene_id": r["id"], "start_line": s0, "end_line": s1,
                       "aligned_start_line": s0, "aligned_end_line": s1,
                       "crosses_chunk_start": r["start_offset"] < a, "crosses_chunk_end": r["end_offset"] > e,
                       "description": r["description"], "valence": r["valence"], "arousal": r["arousal"],
                       "pov_character": r["pov_character_name"] or "",
                       "sound_cues": json.loads(r["sound_cues_json"] or "[]"),
                       "start_offset": r["start_offset"], "end_offset": r["end_offset"]})
    text = raw[a:e].decode("utf-8", "replace")
    segs = []
    for kind, sa, sb in segs_by_chunk.get(ci, []):
        segs.append({"input_line": line_index(starts, sa), "kind": kind,
                     "text": raw[sa:sb].decode("utf-8", "replace"), "start_offset": sa, "end_offset": sb})
    names = []
    for n in [x["canonical_name"] for x in ner]:
        if n not in names and n not in ("Narrator", "Unknown"):
            names.append(n)
    by_name = {c["name"]: c for c in chars.values()}
    cast = [{"canonical_name": n, "aliases": aliases.get(by_name[n]["id"], []) if n in by_name else [],
             "gender": by_name.get(n, {}).get("gender"), "age": by_name.get(n, {}).get("age")} for n in names]
    chunks.append({"index": ci, "block_id": b["id"], "start_offset": a, "end_offset": e,
                   "input_lines": text.split("\n"),
                   "previous_chunk": raw[done[ci - 1]["start_offset"]:done[ci - 1]["end_offset"]].decode("utf-8", "replace") if ci else None,
                   "roster_before": "",
                   "reference": {"cast_in_chunk": cast, "scene_breakdown": scenes, "ner_block": ner}})
    seg_chunks.append({"index": ci, "segments": segs})

out = {"_about": f"The app's STORED extraction of project {PID} ({data['book_title']}), rebuilt per processed chunk "
                 "from a phone DB pull. Upstream for lab passes, not a gold standard.",
       "book_profile": {"language": data["book_language"], "title": data["book_title"], "author": data["author"],
                        "narration_pov": data["narration_pov"],
                        "genre": (state["genre_label"] if state else None) or data["genre"],
                        "genre_confidence": state["genre_confidence"] if state else None,
                        "genre_reasoning": state["genre_reasoning"] if state else None},
       "full_cast": [{"canonical_name": c["name"], "aliases": aliases.get(c["id"], []), "gender": c["gender"],
                      "age": c["age"], "role": c["role"], "prominence": c["prominence"]} for c in chars.values()],
       "chunks": chunks}
d = os.path.join(ROOT, "data")
json.dump(out, open(os.path.join(d, f"reference_{NAME}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
json.dump(seg_chunks, open(os.path.join(d, f"segments_{NAME}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
for c in chunks:
    r = c["reference"]
    print(f"chunk {c['index']}: {len(c['input_lines'])} input lines, {len(seg_chunks[c['index']]['segments'])} segments, "
          f"{len(r['scene_breakdown'])} scenes, {sum(len(s['sound_cues']) for s in r['scene_breakdown'])} cues")
