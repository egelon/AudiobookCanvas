"""Pooled timing-pass metrics over books: python timing_pooled.py <runs prefix> <variant> <book,book,...>

Sums the n_* counters of every run file (all chunks, all seeds) under <runs prefix>[_<book>]/timing/<variant>/
(book1 has no suffix): one-shot precision/recall by sound family (+-1 unit), onsets found (gold beds that BEGIN
mid-scene, found by a bed answer of the same family within +-2 units), and bed start/end agreement.
"""
import os, sys
os.chdir(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.getcwd())
import json, glob, sys, collections
pre, var, books = sys.argv[1], sys.argv[2], sys.argv[3].split(",")
n = collections.Counter()
for b in books:
    d = pre + ("" if b == "book1" else "_" + b)
    for f in glob.glob(f"{d}/timing/{var}/c*_s*.json"):
        m = json.load(open(f, encoding="utf-8")).get("metrics")
        if m:
            n["runs"] += 1
            for k, v in m.items():
                if k.startswith("n_"): n[k[2:]] += v
P = lambda a, b: round(n[a] / n[b], 3) if n[b] else None
print(pre, var, "runs", n["runs"], "| precision fam", P("fam_pm1", "pred_hits"), "| recall fam", P("fam_found", "gold_hits"),
      "| hits/run", round(n["pred_hits"] / max(1, n["runs"]), 1), "| ONSETS found", f"{n['onset_hit']}/{n['onsets']}",
      "| new beds", f"{n['new_bed_ok']}/{n['new_beds']} right", "| chosen-bed start ok", P("bed_start_ok", "bed_slots"),
      "| end ok", P("bed_end_ok", "bed_slots"))
