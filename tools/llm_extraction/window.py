"""Sliding-window speaker pass: ONE call per speech line, reading the book in order (chunks 0-9 as one
stream, across chunk boundaries). Each call sees the cast, the last `window` lines before the line with the
speakers assigned so far (the model's OWN earlier answers, as on the phone), the line, and the next
`lookahead` lines raw. Cast = the teacher-forced reference cast of the line's chunk (same as run_pass
speakers), so the only change vs the whole-chunk pass is how the question is asked.

python -I window.py <variant> [--seeds 1,2,3,4,5] [--parallel 3] [--chunks 0,...,9]
Variant opts: window (lines before, default 50), lookahead (default 3), reference_window (earlier lines
show the gpt-5.4 reference speakers instead of the model's own: the no-feedback ceiling), plus the speakers decode rules
applied in the loop instead of after it: explicit name tags, continuations across a pure tag, scare quotes.
Writes runs/speakers/<variant>/c<chunk>_s<seed>.json (result, metrics, errors, per-line log) + summary.json
in run_pass's format, so make_packet.py works on it."""
import json, os, sys, time, statistics, concurrent.futures as cf
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, ROOT, call, load_json, save_json, segments, obj, ref_for_segment
from lab.passes import reference_cast, cast_block, speakers_score, fill
from lab.labels import make_labels
from lab.tags import resolve, continuations, scare_quotes


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


VARIANT = sys.argv[1]
SEEDS = [int(x) for x in arg("--seeds", "1,2,3,4,5").split(",")]
CHUNKS = [int(x) for x in arg("--chunks", "0,1,2,3,4,5,6,7,8,9").split(",")]
PAR = int(arg("--parallel", "3"))
v = load_json(os.path.join(ROOT, "variants", "speakers", VARIANT + ".json"))
o = v.get("opts", {})
W, LA = o.get("window", 50), o.get("lookahead", 3)
out_dir = os.path.join(RUNS, "speakers", VARIANT)


def row(s, label=None):
    return f"({s['kind'].lower()}){f' [{label}]' if label else ''}: {s['text']}"


def run_seed(seed):
    book = []  # (chunk, k, segment) for the whole stream; the window may reach back into earlier chunks
    for i in range(max(CHUNKS) + 1):
        book += [(i, k, s) for k, s in enumerate(segments(i))]
    said = {}  # (chunk, k) -> canonical speaker (model answers + rules), speech lines only

    def shown(bi, bk, bs):
        """Speaker shown for an earlier line: the model's own answer, or (opts.reference_window) the
        gpt-5.4 reference - the ceiling with no error feedback. The asked line itself is never shown."""
        if o.get("reference_window"):
            r = ref_for_segment(bi, bs)
            return r["canonical_name"] if r else "Unknown"
        return said.get((bi, bk))
    recs = []
    for i in CHUNKS:
        segs = segments(i)
        cast = reference_cast(i)
        labels = make_labels(cast, " ".join(s["text"] for s in segs))
        back = {lab: can for can, lab in labels.items()}
        for m in cast:
            for f in [m["canonical_name"]] + list(m.get("aliases", [])):
                back.setdefault(f, m["canonical_name"])
        fixed = resolve(segs, cast) if o.get("override_tags", True) else {}
        cont = dict(continuations(segs)) if o.get("continue_tags", True) else {}
        scare = set(scare_quotes(segs)) if o.get("scare_quotes", True) else set()
        choice = {"enum": [labels[m["canonical_name"]] for m in cast] + ["Narrator", "Unknown"]}
        schema = obj({"speaker": choice})
        pos0 = next(p for p, (ci, k, _) in enumerate(book) if ci == i and k == 0)
        log, t0, ptok, otok, calls = [], time.time(), 0, 0, 0
        for k, s in enumerate(segs):
            if s["kind"] != "SPEECH":
                continue
            src = "model"
            if k in scare:
                who, src = "Narrator", "scare"
            elif k in fixed:
                who, src = fixed[k], "tag"
            elif k in cont and said.get((i, cont[k]), "Narrator") != "Narrator":
                who, src = said[(i, cont[k])], "cont"
            if src == "model":
                pos = pos0 + k
                before = [row(bs, labels.get(shown(bi, bk, bs), shown(bi, bk, bs)) if bs["kind"] == "SPEECH" else None)
                          for bi, bk, bs in book[max(0, pos - W):pos]]
                after = [row(a) for _, _, a in book[pos + 1:pos + 1 + LA] if True] if LA else []
                present = []
                for bi, bk, bs in book[max(0, pos - W):pos]:
                    n = shown(bi, bk, bs) if bs["kind"] == "SPEECH" else None
                    if n and n not in ("Narrator", "Unknown") and labels.get(n, n) not in present:
                        present.append(labels.get(n, n))
                user = fill(v["user"], cast=cast_block(cast, o.get("aliases", True), labels),
                            present=", ".join(present) or "(nobody yet)",
                            before="\n".join(before) or "(start of the book)", line=row(s),
                            after="\n".join(after) or "(end of the book)")
                data, info, raw = call(v["system"], user, schema, seed, think=False, max_tokens=o.get("max_tokens", 64),
                                       name="speaker", mode=o.get("mode", "raw"))
                calls += 1
                ptok += info.get("prompt_tok") or 0
                otok += info.get("out_tok") or 0
                ans = (data or {}).get("speaker", "Unknown")
                who = back.get(ans, ans)
            said[(i, k)] = who
            log.append({"L": k, "src": src, "speaker": who})
        speakers = [said.get((i, k), "Narrator") for k in range(len(segs))]
        metrics, errors = speakers_score(i, speakers)
        info = {"wall_s": round(time.time() - t0, 1), "prompt_tok": ptok, "out_tok": otok, "think_tok": 0,
                "calls": calls, "stop": "stop"}
        rec = {"chunk": i, "seed": seed, "info": info, "result": speakers, "metrics": metrics, "errors": errors,
               "lines": log, "raw": {"user": user if calls else "", "content": json.dumps(dict(enumerate(speakers)))}}
        save_json(os.path.join(out_dir, f"c{i}_s{seed}.json"), rec)
        print(f"seed {seed} c{i} acc {metrics['speaker_acc_adj']} calls {calls} {info['wall_s']}s", flush=True)
        recs.append(rec)
    return recs


with cf.ThreadPoolExecutor(PAR) as ex:
    recs = [r for rs in ex.map(run_seed, SEEDS) for r in rs]

summary = {"pass": "speakers", "variant": VARIANT, "note": v.get("note", ""), "per_chunk": {}, "failures": []}
keys = [k for k, val in recs[0]["metrics"].items() if isinstance(val, (int, float))]
for i in CHUNKS:
    rs = [r for r in recs if r["chunk"] == i]
    row_ = {k: [r["metrics"][k] for r in rs if r["metrics"].get(k) is not None] for k in keys}
    row_ = {k: {"mean": round(statistics.mean(x), 4), "min": min(x), "max": max(x)} for k, x in row_.items() if x}
    row_["n_ok"] = f"{len(rs)}/{len(rs)}"
    row_["calls_mean"] = round(statistics.mean(r["info"]["calls"] for r in rs))
    row_["prompt_tok"] = round(statistics.mean(r["info"]["prompt_tok"] for r in rs))
    row_["wall_s_mean"] = round(statistics.mean(r["info"]["wall_s"] for r in rs), 1)
    summary["per_chunk"][str(i)] = row_
summary["overall"] = {k: round(statistics.mean(r["metrics"][k] for r in recs if r["metrics"].get(k) is not None), 4)
                      for k in keys}
summary["overall"]["n_ok"] = f"{len(recs)}/{len(recs)}"
save_json(os.path.join(out_dir, "summary.json"), summary)
sys.stdout.buffer.write((json.dumps(summary["overall"], ensure_ascii=False) + "\n").encode("utf-8"))
