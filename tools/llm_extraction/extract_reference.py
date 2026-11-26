"""Rebuilds the gpt-5.4 reference (what the app stored after the hosted extraction) per processed chunk
from the phone's Room DB + book source. Usage: python -I extract_reference.py <device_dir> <out.json>"""
import json, sqlite3, sys, os

D, OUT = sys.argv[1], sys.argv[2]
db = sqlite3.connect(os.path.join(D, "Audiobook_Projects"))
db.row_factory = sqlite3.Row
raw = open(os.path.join(D, "book_1.txt"), "rb").read()
PID = 1

data = db.execute("select * from audiobookData where project_id=?", (PID,)).fetchone()
state = db.execute("select * from projectProcessingState where project_id=?", (PID,)).fetchone()
chars = {r["id"]: dict(r) for r in db.execute("select * from storyCharacter where project_id=?", (PID,))}
aliases = {}
for r in db.execute("select * from characterAlias where project_id=?", (PID,)):
    aliases.setdefault(r["canonical_character_id"], []).append(r["alias"])
by_name = {c["name"]: c for c in chars.values()}

blocks = [dict(r) for r in db.execute("select * from textBlock where project_id=? order by start_offset", (PID,))]
done = [b for b in blocks if b["state"] in ("NOT_REVIEWED", "REVIEWED")]


def line_starts(a, b):
    """Absolute byte offset where each '\\n'-separated input line of span [a,b) starts."""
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


seen = []  # canonical names in order of first appearance (for the roster each chunk saw)
chunks = []
for ci, b in enumerate(done):
    a, e = b["start_offset"], b["end_offset"]
    text = raw[a:e].decode("utf-8")
    prev = raw[done[ci - 1]["start_offset"]:done[ci - 1]["end_offset"]].decode("utf-8") if ci else None
    roster_names = [n for n in seen if n in by_name and n not in ("Narrator", "Unknown")]
    roster = "\n".join(f"{n} | {by_name[n]['gender']} | {by_name[n]['age']}" for n in roster_names)
    starts = line_starts(a, e)

    ner = []
    for r in db.execute("select * from characterLine where project_id=? and start_offset>=? and start_offset<? "
                        "order by start_offset", (PID, a, e)):
        ner.append({"line": r["line"], "canonical_name": r["character_name"], "emotion": r["emotion"] or "",
                    "mood": r["mood"] or "", "performance": r["performance"] or "",
                    "input_line": line_index(starts, r["start_offset"]),
                    "start_offset": r["start_offset"], "end_offset": r["end_offset"]})
    scenes = []
    for r in db.execute("select * from scene where project_id=? and start_offset<? and end_offset>? order by start_offset",
                        (PID, e, a)):
        parts = [chars[x["character_id"]]["name"] for x in
                 db.execute("select character_id from sceneCharacterCrossRef where scene_id=?", (r["id"],))
                 if x["character_id"] in chars]
        scenes.append({"start_line": line_index(starts, max(a, r["start_offset"])),
                       "end_line": line_index(starts, min(e, r["end_offset"]) - 1),
                       "crosses_chunk_start": r["start_offset"] < a, "crosses_chunk_end": r["end_offset"] > e,
                       "description": r["description"], "valence": r["valence"], "arousal": r["arousal"],
                       "pov_character": r["pov_character_name"] or "", "participants": parts,
                       "sound_cues": json.loads(r["sound_cues_json"] or "[]"),
                       "start_offset": r["start_offset"], "end_offset": r["end_offset"]})
    # gpt-5.4 numbered scenes by ITS OWN output lines, but the app mapped those numbers onto the INPUT
    # lines, so stored scenes start late wherever gpt split a line. Realign via gpt's own ner list.
    for k, s in enumerate(scenes):
        L = s["start_line"]
        s["aligned_start_line"] = 0 if k == 0 else (ner[L]["input_line"] if L < len(ner) else s["start_line"])
    for k, s in enumerate(scenes):
        nxt = scenes[k + 1]["aligned_start_line"] if k + 1 < len(scenes) else len(starts)
        s["aligned_end_line"] = max(s["aligned_start_line"], nxt - 1)
    in_chunk = []
    for n in [x["canonical_name"] for x in ner] + [p for s in scenes for p in s["participants"]]:
        if n not in in_chunk and n in by_name and n not in ("Narrator", "Unknown"):
            in_chunk.append(n)
    for n in in_chunk:
        if n not in seen:
            seen.append(n)
    cast = [{"canonical_name": n, "aliases": aliases.get(by_name[n]["id"], []), "gender": by_name[n]["gender"],
             "age": by_name[n]["age"], "role": by_name[n]["role"], "prominence": by_name[n]["prominence"]}
            for n in in_chunk]
    chunks.append({"index": ci, "block_id": b["id"], "start_offset": a, "end_offset": e,
                   "input_lines": text.split("\n"), "previous_chunk": prev, "roster_before": roster,
                   "reference": {"cast_in_chunk": cast, "scene_breakdown": scenes, "ner_block": ner}})

out = {"_about": "gpt-5.4 extraction of 'Arthas: Rise of the Lich King' (project 1) as the app STORED it, rebuilt "
                 "per chunk from the phone DB. Not the raw response: is_new_entity/confidence/surface_form are not "
                 "stored; cast attributes are the FINAL reconciled roster; book_profile is the final one.",
       "book_profile": {"language": data["book_language"], "title": data["book_title"], "author": data["author"],
                        "narration_pov": data["narration_pov"], "genre": state["genre_label"] if state else None,
                        "genre_confidence": state["genre_confidence"] if state else None,
                        "genre_reasoning": state["genre_reasoning"] if state else None},
       "full_cast": [{"canonical_name": c["name"], "aliases": aliases.get(c["id"], []), "gender": c["gender"],
                      "age": c["age"], "role": c["role"], "prominence": c["prominence"],
                      "merged_into_id": c["merged_into_id"]} for c in chars.values()],
       "chunks": chunks}
json.dump(out, open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
for c in chunks:
    r = c["reference"]
    print(f"chunk {c['index']}: {len(c['input_lines'])} input lines -> {len(r['ner_block'])} ref lines, "
          f"{len(r['scene_breakdown'])} scenes, {len(r['cast_in_chunk'])} cast, "
          f"{sum(1 for x in r['ner_block'] if x['canonical_name'] != 'Narrator')} dialogue")
