"""Re-score saved runs (no model calls), e.g. after reference corrections: python -I rescore.py <pass> <variant>..."""
import glob, json, os, statistics, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, load_json, save_json
from lab.passes import PASSES
import lab.passes2  # noqa
import lab.timing  # noqa
PASS = sys.argv[1]
for var in sys.argv[2:]:
    score = PASSES[PASS][2]
    recs = []
    for p in sorted(glob.glob(os.path.join(RUNS, PASS, var, "c*_s*.json"))):
        r = load_json(p)
        if "result" in r:
            r["metrics"], r["errors"] = score(r["chunk"], r["result"])
            save_json(p, r)
        recs.append(r)
    sp = os.path.join(RUNS, PASS, var, "summary.json")
    s = load_json(sp)
    ok = [r for r in recs if "metrics" in r]
    keys = [k for k, v in ok[0]["metrics"].items() if isinstance(v, (int, float))]
    for i in s["per_chunk"]:
        rs = [r for r in ok if str(r["chunk"]) == i]
        for k in keys:
            xs = [r["metrics"][k] for r in rs if r["metrics"].get(k) is not None]
            if xs:
                s["per_chunk"][i][k] = {"mean": round(statistics.mean(xs), 4), "min": min(xs), "max": max(xs)}
    s["overall"].update({k: round(statistics.mean(r["metrics"][k] for r in ok if r["metrics"].get(k) is not None), 4) for k in keys})
    save_json(sp, s)
    print(var, json.dumps(s["overall"]))
