"""Seed stability of the timing pass on a FIXED upstream:
python timing_stability.py <runs prefix> <variant> <book,book,...> [seeds, default 1,2,3,4,5]

One-shots: every (scene, key, unit) answer over the seeds is clustered (same key, within +-1 unit); a cluster is
stable when it is in at least n-1 of n seeds. Beds: per (scene, key) present in every seed, the start (none =
whole scene) agrees in all seeds within +-1 unit.
"""
import os, sys
os.chdir(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.getcwd())
import glob, json, importlib, collections
import lab.common as C

pre, var, books = sys.argv[1], sys.argv[2], sys.argv[3].split(",")
seeds = [int(x) for x in (sys.argv[4] if len(sys.argv) > 4 else "1,2,3,4,5").split(",")]
n = len(seeds)
tot = collections.Counter()
for b in books:
    d = pre + ("" if b == "book1" else "_" + b)
    chunks = sorted({int(os.path.basename(f)[1:].split("_")[0]) for f in glob.glob(f"{d}/timing/{var}/c*_s1.json")})
    for i in chunks:
        res = []
        for s in seeds:
            try:
                r = json.load(open(f"{d}/timing/{var}/c{i}_s{s}.json", encoding="utf-8"))
            except FileNotFoundError:
                break
            if "result" not in r:
                break
            res.append(r["result"])
        if len(res) < n:
            tot["incomplete_chunks"] += 1
            continue
        scenes = {k for r in res for k in r if k.startswith("scene_")}
        for sk in scenes:
            hits = [(key, j) for r in res for key, j in (r.get(sk) or {}).get("hits", [])]
            clusters = []
            for si, r in enumerate(res):
                for key, j in (r.get(sk) or {}).get("hits", []):
                    c = next((c for c in clusters if c["key"] == key and abs(c["at"] - j) <= 1), None)
                    if c is None:
                        clusters.append({"key": key, "at": j, "seeds": {si}})
                    else:
                        c["seeds"].add(si)
            for c in clusters:
                tot["clusters"] += 1
                tot["stable_clusters"] += len(c["seeds"]) >= n - 1
                tot["hits"] += len(c["seeds"])
                tot["stable_hits"] += len(c["seeds"]) if len(c["seeds"]) >= n - 1 else 0
            keys = set.intersection(*[set(((r.get(sk) or {}).get("beds") or {}).keys()) for r in res])
            allk = set.union(*[set(((r.get(sk) or {}).get("beds") or {}).keys()) for r in res])
            tot["beds_some_seed"] += len(allk)
            tot["beds_every_seed"] += len(keys)
            for key in keys:
                st = [r[sk]["beds"][key][0] for r in res]
                same = all(x is None for x in st) or (all(x is not None for x in st) and max(st) - min(st) <= 1)
                tot["bed_start_agree"] += same
print(pre, var, f"seeds {n} | one-shots: stable {tot['stable_clusters']}/{tot['clusters']} distinct "
      f"({tot['stable_clusters'] / max(1, tot['clusters']):.2f}), {tot['stable_hits'] / max(1, tot['hits']):.2f} of placed hits"
      f" | beds: in every seed {tot['beds_every_seed']}/{tot['beds_some_seed']}, same start "
      f"{tot['bed_start_agree']}/{tot['beds_every_seed']}" + (f" | incomplete {tot['incomplete_chunks']}" if tot["incomplete_chunks"] else ""))
