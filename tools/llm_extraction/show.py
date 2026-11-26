"""Compact print of a summary.json: python -I show.py <pass> <variant>"""
import json, sys, os
s = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "runs", sys.argv[1], sys.argv[2], "summary.json"), encoding="utf-8"))
print(sys.argv[1], sys.argv[2], "overall", json.dumps(s["overall"]))
for k, v in s["per_chunk"].items():
    print("  chunk", k, {m: (x["mean"] if isinstance(x, dict) else x) for m, x in v.items()})
if s["failures"]:
    print("  FAILURES", s["failures"])
