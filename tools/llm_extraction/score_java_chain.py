"""Scores the app's Java chain (runs/java_chain/<provider>/c<i>.json, written by the throwaway JVM test
TmpChainLiveTest) with the lab's own scorers, so the port can be compared with chain.py's numbers.

python -I score_java_chain.py <provider dir name>"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, load_json, segments, ref_for_segment, FULL_CAST, ROOT  # noqa: E402
import lab.passes2 as P2  # noqa: E402

D = os.path.join(RUNS, "java_chain", sys.argv[1])
CORR = load_json(os.path.join(ROOT, "data", "ref_corrections.json"))
tot_r = tot_n = 0
f1s, wall = [], []
for i in range(10):
    p = os.path.join(D, f"c{i}.json")
    if not os.path.exists(p):
        continue
    rec = load_json(p)
    ex, roster = rec["extraction"], rec["roster"]
    segs = segments(i)
    ner = ex["ner_block"]
    if len(ner) != len(segs) or any(n["line"] != s["text"] for n, s in zip(ner, segs)):
        print(i, "segments differ from the lab's: speaker score skipped")
        continue
    forms = {n: [n] + r.get("aliases", []) for n, r in roster.items()}
    corr = CORR.get(str(i), {})
    right = total = 0
    for k, s in enumerate(segs):
        if s["kind"] != "SPEECH":
            continue
        ref = ref_for_segment(i, s)
        if ref is None:
            continue
        want, got = corr.get(str(k), ref["canonical_name"]), ner[k]["canonical_name"]
        total += 1
        if got in ("Narrator", "Unknown") or want in ("Narrator", "Unknown"):
            right += got == want
        else:
            right += P2.names_match(forms.get(got, [got]), [want] + FULL_CAST.get(want, {}).get("aliases", []))
    scenes = [{"start_input_line": s["start_line"], "end_input_line": s["end_line"], "valence": s["valence"],
               "arousal": s["arousal"], "continues_open": s["continues_open"], "open_at_end": s["open_at_end"],
               "pov_character": s.get("pov_character", "")} for s in ex["scene_breakdown"]]
    scm, _ = P2.scenes_score(i, {"scenes": scenes, "starts_valid": True})
    tot_r += right
    tot_n += total
    f1s.append(scm["boundary_f1"])
    wall.append(rec["wall_s"])
    print(i, f"speakers {right}/{total}", f"scene_f1 {scm['boundary_f1']}", f"{rec['wall_s']:.0f}s",
          "parser_failed", rec["parser_failed"])
if tot_n:
    print(json.dumps({"speaker_acc": round(tot_r / tot_n, 4), "scene_f1_mean": round(sum(f1s) / len(f1s), 4),
                      "chunks": len(f1s), "mean_wall_s": round(sum(wall) / len(wall), 1)}))
