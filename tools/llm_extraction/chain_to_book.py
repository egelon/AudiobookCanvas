"""A lab book whose scenes and sound cues are a chain run's own output (for passes after sound on a book whose
reference has no scenes, e.g. PDNC): python chain_to_book.py <book> <chain tag> [name]

Reads data/reference_<book>.json + data/segments_<book>.json and <runs>/chain/<tag>/c<i>.json (LAB_RUNS picks the
runs folder, as for chain.py), and writes data/reference_<name>.json + data/segments_<name>.json (default name
<book>_ch) where every chunk the chain ran has the chain's scene_breakdown (start/end input line, description,
sound cues). Gold files are looked up under the new name, so copy or link data/gold_timing/<book>_c<i>.json.
"""
import glob, json, os, shutil, sys

ROOT = os.path.dirname(os.path.abspath(__file__))
book, tag = sys.argv[1], sys.argv[2]
name = sys.argv[3] if len(sys.argv) > 3 else book + "_ch"
data = os.path.join(ROOT, "data")
runs = os.path.join(ROOT, os.environ.get("LAB_RUNS", "runs") + ("" if book == "book1" else "_" + book))
ref = json.load(open(os.path.join(data, f"reference_{book}.json"), encoding="utf-8"))
done = []
for p in glob.glob(os.path.join(runs, "chain", tag, "c*.json")):
    rec = json.load(open(p, encoding="utf-8"))
    i = rec["chunk"]
    ref["chunks"][i]["reference"]["scene_breakdown"] = rec["extraction"]["scene_breakdown"]
    for k, val in rec["extraction"].get("book_profile", {}).items():  # a book with no reference profile (txt_prepare)
        if ref["book_profile"].get(k) is None and val not in (None, ""):
            ref["book_profile"][k] = val
    done.append(i)
    g = os.path.join(data, "gold_timing", f"{book}_c{i}.json")
    if os.path.exists(g):
        shutil.copyfile(g, os.path.join(data, "gold_timing", f"{name}_c{i}.json"))
ref["_about"] = f"{ref.get('_about', '')} Scenes and sound cues of chunks {sorted(done)}: chain run '{tag}'."
json.dump(ref, open(os.path.join(data, f"reference_{name}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
shutil.copyfile(os.path.join(data, f"segments_{book}.json"), os.path.join(data, f"segments_{name}.json"))
print(name, "chunks", sorted(done))
