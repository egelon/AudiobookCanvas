"""Decode-only experiment: re-decode the saved raw replies of variant A with variant B's decode/score
(B must have A's exact prompt; only opts read by decode may differ). No model calls.
python -I redecode.py <pass> <A> <B>"""
import glob, json, os, statistics, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, ROOT, load_json, save_json
from lab.passes import PASSES
import lab.passes2  # noqa
import lab.timing  # noqa
PASS, A, B = sys.argv[1:4]
_, decode, score = PASSES[PASS]
vb = load_json(os.path.join(ROOT, "variants", PASS, B + ".json"))
va = load_json(os.path.join(ROOT, "variants", PASS, A + ".json"))
assert va["system"] == vb["system"] and va["user"] == vb["user"], "B must share A's prompt"
recs = []
for p in sorted(glob.glob(os.path.join(RUNS, PASS, A, "c*_s*.json"))):
    r = load_json(p)
    r["redecoded_from"] = A
    if r.get("raw", {}).get("content"):
        r["result"] = decode(r["chunk"], json.loads(r["raw"]["content"]), vb)
        r["metrics"], r["errors"] = score(r["chunk"], r["result"])
    save_json(os.path.join(RUNS, PASS, B, os.path.basename(p)), r)
    recs.append(r)
s = load_json(os.path.join(RUNS, PASS, A, "summary.json"))
s["variant"], s["redecoded_from"] = B, A
ok = [r for r in recs if "metrics" in r]
keys = [k for k, v in ok[0]["metrics"].items() if isinstance(v, (int, float))]
for i in s["per_chunk"]:
    rs = [r for r in ok if str(r["chunk"]) == i]
    for k in keys:
        xs = [r["metrics"][k] for r in rs if r["metrics"].get(k) is not None]
        if xs:
            s["per_chunk"][i][k] = {"mean": round(statistics.mean(xs), 4), "min": min(xs), "max": max(xs)}
s["overall"].update({k: round(statistics.mean(r["metrics"][k] for r in ok if r["metrics"].get(k) is not None), 4) for k in keys})
save_json(os.path.join(RUNS, PASS, B, "summary.json"), s)
print(B, json.dumps(s["overall"]))
