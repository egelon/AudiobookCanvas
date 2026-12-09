"""Overlay a sound-pass run's cues onto a lab book's scenes (upstream for the timing pass on a model's OWN
pass-5 output): python sound_to_book.py <book> <sound variant> <name> [seed]
Reads data/reference_<book>.json and <LAB_RUNS>[_<book>]/sound/<variant>/c<i>_s<seed>.json, writes
data/reference_<name>.json + data/segments_<name>.json where each run chunk's scenes get that run's sound_cues;
copies data/gold_timing/<book>_c<i>.json to <name>_c<i>.json."""
import glob, json, os, shutil, sys

ROOT = os.path.dirname(os.path.abspath(__file__))
book, var, name = sys.argv[1:4]
seed = sys.argv[4] if len(sys.argv) > 4 else "1"
data = os.path.join(ROOT, "data")
runs = os.path.join(ROOT, os.environ.get("LAB_RUNS", "runs") + ("" if book == "book1" else "_" + book))
ref = json.load(open(os.path.join(data, f"reference_{book}.json"), encoding="utf-8"))
done = []
for p in glob.glob(os.path.join(runs, "sound", var, f"c*_s{seed}.json")):
    rec = json.load(open(p, encoding="utf-8"))
    if "result" not in rec:
        continue
    i = rec["chunk"]
    sb = ref["chunks"][i]["reference"]["scene_breakdown"]
    for k, sc in enumerate(sb):
        sc["sound_cues"] = rec["result"][k] if k < len(rec["result"]) else []
    done.append(i)
    g = os.path.join(data, "gold_timing", f"{book}_c{i}.json")
    if os.path.exists(g):
        shutil.copyfile(g, os.path.join(data, "gold_timing", f"{name}_c{i}.json"))
ref["_about"] = f"{ref.get('_about', '')} Sound cues of chunks {sorted(done)}: sound run '{var}' seed {seed}."
json.dump(ref, open(os.path.join(data, f"reference_{name}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
shutil.copyfile(os.path.join(data, f"segments_{book}.json"), os.path.join(data, f"segments_{name}.json"))
print(name, "chunks", sorted(done))
