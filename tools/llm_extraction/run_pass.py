"""Run one pass variant over dev chunks x seeds on LM Studio, score against the gpt-5.4 reference.

python -I run_pass.py <pass> <variant> [--chunks 0,4,8] [--seeds 1,2,3,4,5] [--parallel 3]
Writes runs/<pass>/<variant>/c<chunk>_s<seed>.json (request, reply, reasoning, stats, result, errors)
and runs/<pass>/<variant>/summary.json; prints the summary.
"""
import json, os, sys, statistics, concurrent.futures as cf
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, ROOT, call, load_json, save_json
from lab.passes import PASSES
import lab.passes2  # registers the other passes
import lab.timing  # registers the sound-timing pass


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


PASS, VARIANT = sys.argv[1], sys.argv[2]
CHUNKS = [int(x) for x in arg("--chunks", "0,4,8").split(",")]
SEEDS = [int(x) for x in arg("--seeds", "1,2,3,4,5").split(",")]
PAR = int(arg("--parallel", "3"))
v = load_json(os.path.join(ROOT, "variants", PASS, VARIANT + ".json"))
build, decode, score = PASSES[PASS]
out_dir = os.path.join(RUNS, PASS, VARIANT)


REDECODE = "--redecode" in sys.argv  # no model calls: decode/score the replies already saved for this variant


def one(job):
    i, seed = job
    if REDECODE:
        old = load_json(os.path.join(out_dir, f"c{i}_s{seed}.json"))
        info, raw = old["info"], old.get("raw") or {}
        try:
            data = json.loads(raw.get("content") or "")
        except Exception:
            data = None
        if data is not None and info.get("stop") == "length":
            info["stop_quirk"] = True  # complete JSON, provider still reported 'length' (see common._call_openrouter)
    else:
        data = None
    req = None if REDECODE else build(i, dict(v, _seed=seed))  # _seed: lets a pass read the same-seed run of an upstream variant
    try:
        if REDECODE:
            pass
        elif "calls" in req:  # multi-call pass (e.g. windows): merge the replies, sum the stats
            data, info, raw = {}, {"wall_s": 0, "prompt_tok": 0, "out_tok": 0, "think_tok": 0, "gen_tps": 0,
                                   "stop": "stop", "calls": len(req["calls"])}, {"parts": []}
            for c in req["calls"]:
                d, inf, rw = call(c["system"], c["user"], c["schema"], seed, think=c["think"],
                                  max_tokens=c["max_tokens"], name=PASS, mode=v.get("opts", {}).get("mode", "raw"))
                for k in ("wall_s", "prompt_tok", "out_tok", "think_tok"):
                    info[k] += inf.get(k) or 0
                raw["parts"].append(rw)
                if d is None:
                    data, info["stop"] = None, inf["stop"]
                    break
                data.update(d)
            raw["user"] = "\n\n=====\n\n".join(p["user"] for p in raw["parts"])
            raw["content"] = json.dumps(data, ensure_ascii=False) if data else ""
        else:
            data, info, raw = call(req["system"], req["user"], req["schema"], seed, think=req["think"],
                                   max_tokens=req["max_tokens"], name=PASS,
                                   mode=v.get("opts", {}).get("mode", "raw"))
    except Exception as e:  # transport failure: record it, never kill the batch
        rec = {"chunk": i, "seed": seed, "error": f"call: {e!r}",
               "info": {"out_tok": 0, "think_tok": 0, "prompt_tok": None, "wall_s": 0, "stop": "error"}}
        save_json(os.path.join(out_dir, f"c{i}_s{seed}.json"), rec)
        return rec
    rec = {"chunk": i, "seed": seed, "info": info, "raw": raw}
    if data is not None:
        try:
            result = decode(i, data, v)
            metrics, errors = score(i, result)
            rec.update(result=result, metrics=metrics, errors=errors)
        except Exception as e:  # schema not honoured, etc.
            rec.update(error=f"decode: {e!r}")
    else:
        rec.update(error=f"no usable JSON (stop={info['stop']})")
    save_json(os.path.join(out_dir, f"c{i}_s{seed}.json"), rec)
    return rec


jobs = [(i, s) for i in CHUNKS for s in SEEDS]
with cf.ThreadPoolExecutor(PAR) as ex:
    recs = list(ex.map(one, jobs))

summary = {"pass": PASS, "variant": VARIANT, "note": v.get("note", ""), "per_chunk": {}, "failures": []}
keys = [k for k, val in next((r["metrics"] for r in recs if "metrics" in r), {}).items() if isinstance(val, (int, float))]
for i in CHUNKS:
    rs = [r for r in recs if r["chunk"] == i]
    ok = [r for r in rs if "metrics" in r]
    row = {k: [r["metrics"][k] for r in ok if r["metrics"].get(k) is not None] for k in keys}
    row = {k: {"mean": round(statistics.mean(x), 4), "min": min(x), "max": max(x)} for k, x in row.items() if x}
    row["n_ok"] = f"{len(ok)}/{len(rs)}"
    row["out_tok_mean"] = round(statistics.mean(r["info"]["out_tok"] or 0 for r in rs))
    row["think_tok_mean"] = round(statistics.mean(r["info"]["think_tok"] or 0 for r in rs))
    row["prompt_tok"] = rs[0]["info"]["prompt_tok"]
    row["wall_s_mean"] = round(statistics.mean(r["info"]["wall_s"] for r in rs), 1)
    summary["per_chunk"][str(i)] = row
    summary["failures"] += [{"chunk": r["chunk"], "seed": r["seed"], "error": r["error"]} for r in rs if "error" in r]
okall = [r for r in recs if "metrics" in r]
summary["overall"] = {k: round(statistics.mean(xs), 4) for k in keys
                      if (xs := [r["metrics"][k] for r in okall if r["metrics"].get(k) is not None])} if okall else {}
summary["overall"]["n_ok"] = f"{len(okall)}/{len(recs)}"
save_json(os.path.join(out_dir, "summary.json"), summary)
sys.stdout.buffer.write((json.dumps(summary, ensure_ascii=False, indent=1) + "\n").encode("utf-8"))
