"""Layered-bed score: python timing_layers.py <runs prefix> <variant> <book,book,...> [--setting] [-v]

For every scene bed that is NOT the overall bed (--setting: the overall bed is the first SETTING key, as the
layered variants decide it) the gold 'first described' unit is the earliest gold bed_start of the bed's family
in the scene:
  described & placed : the answer's start (the scene opening when whole-scene) is within +-2 units of it
  described & missed / dropped (the decoder removed a bed the text does describe)
  undescribed & whole: no gold, plays the whole scene (pass 5's choice; plausible but invented)
  undescribed & late : no gold, yet it starts mid-scene (a bed starting on nothing)
Body sounds are never beds and are skipped. -v lists the missed and late ones.
"""
import os, sys
os.chdir(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.getcwd())
import glob, json, importlib, collections
import lab.common as C

pre, var, books = sys.argv[1], sys.argv[2], sys.argv[3].split(",")
verbose = "-v" in sys.argv
n = collections.Counter()
for b in books:
    os.environ["LAB_BOOK"] = b
    importlib.reload(C)
    import lab.units as U; importlib.reload(U)
    import lab.timing as T; importlib.reload(T)
    d = pre + ("" if b == "book1" else "_" + b)
    for f in sorted(glob.glob(f"{d}/timing/{var}/c*_s*.json")):
        r = json.load(open(f, encoding="utf-8"))
        if "result" not in r:
            n["no_result"] += 1
            continue
        i = r["chunk"]
        g = T.gold(i)
        sus = T.scene_units(i)
        us = U.units(i)
        for k, su in enumerate(sus):
            if not su:
                continue
            _, beds = T.scene_cues(i, k)
            ov = T.overall_bed(beds, "--setting" in sys.argv)
            ids = {T._idx(u["uid"]) for u in su}
            f0 = min(ids)
            sc = r["result"].get(f"scene_{k + 1}", {"beds": {}})
            for key in beds:
                if key == ov or key in T.BODY_KEYS:  # body sounds are never beds (owner decision)
                    continue
                dropped = key not in sc["beds"]
                st, _ = sc["beds"].get(key, (None, None))
                pos = f0 if st is None else st
                gs = sorted(T._idx(e["unit"]) for e in g if e["kind"] == "bed_start" and T._idx(e["unit"]) in ids
                            and T._family(key) & T._keys(e))
                if dropped:
                    cat = "described_dropped" if gs else "undescribed_dropped"
                    n[cat] += 1
                    continue
                if gs:
                    ok = abs(pos - gs[0]) <= 2
                    cat = "described_placed" if ok else "described_missed"
                    if gs[0] - f0 > 2:
                        n["mid_described"] += 1
                        n["mid_placed"] += ok
                else:
                    cat = "undescribed_whole" if st is None else "undescribed_late"
                n[cat] += 1
                if verbose and cat in ("described_missed", "undescribed_late"):
                    print(cat, b, i, f[-7:-5], key, "ans", us[pos]["uid"], "gold", [us[x]["uid"] for x in gs],
                          "|", us[pos]["text"][:70])
tot = sum(n[c] for c in ("described_placed", "described_missed", "undescribed_whole", "undescribed_late",
                          "described_dropped", "undescribed_dropped"))
print(pre, var, f"layer beds {tot} | described: placed {n['described_placed']} / {n['described_placed'] + n['described_missed'] + n['described_dropped']}"
      f" (mid-scene starts {n['mid_placed']}/{n['mid_described']}) | undescribed: whole {n['undescribed_whole']}, "
      f"LATE {n['undescribed_late']} | dropped: undescribed {n['undescribed_dropped']}, DESCRIBED {n['described_dropped']}" + (f" | no result {n['no_result']}" if n["no_result"] else ""))
