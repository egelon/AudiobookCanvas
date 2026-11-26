"""The app's REAL single-call extraction (GptApiRepository.buildExtractChunkRequest: the stored production
system prompt + strict schema) sent to a Gemini API model, chunks in book order, chained like the app:
roster ('name | gender | age') and carry state (open scene + genre) come from the model's OWN previous
replies. Scored with the lab's scorers against the stored gpt-5.4 output.

python -I prod_call.py <gemini model id> [--chunks 0,...,9] [--seed 1] [--thinking LOW] [--rescore]
Needs GEMINI_API_KEY or GEMINI_KEY_FILE. Writes runs_gemini/prod/<model>_<thinking>_s<seed>/c<i>.json + summary.json.
Each chunk is ONE request (free-tier quota is counted in requests per day)."""
import json, os, re, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import ROOT, DATA, chunk, segments, ref_for_segment, FULL_CAST, load_json, save_json
from lab import passes2 as P2
from lab import gemini


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


MODEL = sys.argv[1]
CHUNKS = [int(x) for x in arg("--chunks", "0,1,2,3,4,5,6,7,8,9").split(",")]
SEED = int(arg("--seed", "1"))
THINK = arg("--thinking", "LOW")
RESCORE = "--rescore" in sys.argv  # no requests: re-score the replies saved by an earlier run
OUT = os.path.join(ROOT, "runs_gemini", "prod", f"{MODEL}_{THINK}_s{SEED}")
SYSTEM = open(os.path.join(DATA, "production_prompt.txt"), encoding="utf-8").read()
SCHEMA = load_json(os.path.join(DATA, "production_schema.json"))
CORR = load_json(os.path.join(DATA, "ref_corrections.json"))


def norm(t):
    return re.sub(r"\s+", " ", re.sub(r"[\"“”‘’'—–\-…]", "", t or "")).strip().lower()


def align(segs, ner):
    """Speaker per segment: ner entries matched to the input lines in order by text (the app maps by text too).
    A model that splits one input line into several entries (sentences) still aligns: when the line is not
    among the next 6 entries, the search runs further ahead, but only for a match of >= 25 characters, so a
    short line ('Yes,') never jumps to a later copy of itself."""
    out, j = [], 0

    def same(a, b, n):
        return a and b and min(len(a), len(b)) >= n and (a == b or a[:30] == b[:30] or a.startswith(b) or b.startswith(a))
    for s in segs:
        a, hit = norm(s["text"]), None
        for lo, hi, n in ((j, j + 6, 1), (j + 6, j + 60, 25)):
            hit = next((x for x in range(lo, min(len(ner), hi)) if same(a, norm(ner[x].get("line")), n)), None)
            if hit is not None:
                break
        if hit is None:
            out.append(None)
        else:
            e = ner[hit]
            out.append(e.get("canonical_name") or e.get("character"))
            j = hit + 1
    return out


def speaker_score(i, speakers, cast):
    forms = {m["canonical_name"]: [m["canonical_name"]] + m.get("aliases", []) for m in cast}
    corr = CORR.get(str(i), {})
    right = total = 0
    errs = []
    for k, s in enumerate(segments(i)):
        if s["kind"] != "SPEECH":
            continue
        ref = ref_for_segment(i, s)
        if ref is None:
            continue
        want, got = corr.get(str(k), ref["canonical_name"]), speakers[k]
        total += 1
        if got is None:
            ok = False
        elif got in ("Narrator", "Unknown") or want in ("Narrator", "Unknown"):
            ok = got == want
        else:
            ok = P2.names_match(forms.get(got, [got]), [want] + FULL_CAST.get(want, {}).get("aliases", []))
        right += ok
        if not ok:
            errs.append({"L": k, "text": s["text"][:80], "got": got, "want": want})
    return right, total, errs


roster, carry = {}, {"open_scene": None, "genre": None, "genre_confidence": None, "genre_reasoning": None,
                     "narration_pov": None}
summary = {"model": MODEL, "thinking": THINK, "seed": SEED, "chunks": {}}
for i in CHUNKS:
    c = chunk(i)
    segs = segments(i)
    user = ""
    if roster:
        user += "[Current roster]\n" + "\n".join(f"{n} | {r.get('gender', 'unknown')} | {r.get('age', 'unknown')}"
                                                 for n, r in roster.items()) + "\n\n"
    user += "[Carry state]\n" + json.dumps(carry, ensure_ascii=False) + "\n\n"
    if c.get("previous_chunk"):
        user += "[Previous chunk]\n" + c["previous_chunk"] + "\n\n"
    user += "[Current chunk]\n" + "\n".join(c["input_lines"]) + "\n[Output]"
    saved = os.path.join(OUT, f"c{i}.json")
    if RESCORE:
        old = load_json(saved)
        data, info, raw = old.get("extraction"), old["info"], old.get("raw", "")
    else:
        data, info, raw = gemini.call(MODEL, SYSTEM, user, SCHEMA, seed=SEED, thinking=THINK or None)
    rec = {"chunk": i, "info": info, "raw": raw}
    if data is None:
        rec["error"] = info.get("error")
        save_json(os.path.join(OUT, f"c{i}.json"), rec)
        print(i, "FAILED", info, flush=True)
        if "HTTP 429" in str(info.get("error")) or "HTTP 503" in str(info.get("error")):
            break  # quota gone, or the model is overloaded: stop before burning more of the daily quota
        continue
    cast = [m for m in data.get("cast", []) if m.get("canonical_name") not in ("Narrator", "Unknown")]
    for m in cast:
        roster[m["canonical_name"]] = {**roster.get(m["canonical_name"], {}), **m}
    speakers = align(segs, data.get("ner_block", []))
    right, total, errs = speaker_score(i, speakers, list({**{n: dict(r, canonical_name=n) for n, r in roster.items()}}.values()))
    scenes = [{"start_input_line": s["start_line"], "end_input_line": s["end_line"], "valence": s["valence"],
               "arousal": s["arousal"], "continues_open": s["continues_open"], "open_at_end": s["open_at_end"],
               "pov_character": s.get("pov_character", "")} for s in data.get("scene_breakdown", [])]
    scm, _ = P2.scenes_score(i, {"scenes": scenes, "starts_valid": True})
    cm, _ = P2.cast_score(i, cast)
    pm, _ = P2.profile_score(i, data["book_profile"])
    last = data["scene_breakdown"][-1] if data.get("scene_breakdown") else None
    bp = data["book_profile"]
    carry = {"open_scene": ({k: last[k] for k in ("description", "valence", "arousal", "participants")}
                            if last and last.get("open_at_end") else None),
             "genre": bp.get("genre"), "genre_confidence": bp.get("genre_confidence"),
             "genre_reasoning": bp.get("genre_reasoning"), "narration_pov": bp.get("narration_pov")}
    unaligned = sum(1 for k, s in enumerate(segs) if s["kind"] == "SPEECH" and speakers[k] is None)
    rec.update({"extraction": data, "speakers": speakers, "speaker_errors": errs})
    save_json(os.path.join(OUT, f"c{i}.json"), rec)
    summary["chunks"][str(i)] = {"speaker_acc": round(right / total, 4) if total else None, "right": right,
                                 "total": total, "unaligned_speech": unaligned, "scene_f1": scm["boundary_f1"],
                                 "n_scenes": scm["n_scenes"], "n_ref": scm["n_ref"],
                                 "speaker_available": cm["speaker_available"], "pov_ok": pm["pov_ok"],
                                 "ner_lines": len(data.get("ner_block", [])), "input_lines": len(segs), **info}
    print(i, json.dumps(summary["chunks"][str(i)], ensure_ascii=False), flush=True)
    save_json(os.path.join(OUT, "summary.json"), summary)
done = [v for v in summary["chunks"].values() if v.get("total")]
if done:
    summary["overall"] = {"speaker_acc_lines": round(sum(v["right"] for v in done) / sum(v["total"] for v in done), 4),
                          "scene_f1_mean": round(sum(v["scene_f1"] for v in done) / len(done), 4),
                          "chunks_ok": f"{len(done)}/{len(CHUNKS)}"}
    print(json.dumps(summary["overall"]), flush=True)
save_json(os.path.join(OUT, "summary.json"), summary)
