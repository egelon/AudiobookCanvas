"""Score the phone's replay of a RECORDED chain run (chain.py with LAB_RECORD=<dir>) against the PC's replies.

LAB_BOOK=<book> python -I score_chain_replay.py <record_dir> <phone_reply_dir>
<phone_reply_dir> = what `adb pull .../files/llm_spike/<model>/replay` brought back (<label>.reply.json).
Per request: phone stop reason, prompt/gen speed, whether the JSON equals the PC's, and the share of JSON
leaves (path -> scalar) that are identical on both sides. The timing pass (pass 7) is also decoded on both sides with the recorded upstream
scenes and the chain's variant: bed starts/ends that agree, one-shot hits that agree, and each side's
precision against the hand-labelled timing gold when the chunk has one."""
import json, os, sys, glob
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import ROOT, load_json
import lab.timing as T



def leaves(x, path=""):
    """Every scalar of a JSON value with its path (list items by position)."""
    if isinstance(x, dict):
        for k, v in x.items():
            yield from leaves(v, f"{path}/{k}")
    elif isinstance(x, list):
        for i, v in enumerate(x):
            yield from leaves(v, f"{path}/{i}")
    else:
        yield path, x


rec_dir, rep_dir = sys.argv[1], sys.argv[2]
tot = {"prompt_ms": 0, "gen_ms": 0}
for path in sorted(glob.glob(os.path.join(rec_dir, "*.json"))):
    req = load_json(path)
    rp = os.path.join(rep_dir, req["label"] + ".reply.json")
    if not os.path.exists(rp):
        print(f"{req['label']}: no phone reply")
        continue
    rep = load_json(rp)
    tot["prompt_ms"] += rep.get("prompt_ms", 0)
    tot["gen_ms"] += rep.get("gen_ms", 0)
    try:
        phone = json.loads(rep["content"])
    except (ValueError, TypeError):
        phone = None
    try:
        pc = json.loads(req["pc_reply"])
    except (ValueError, TypeError):
        pc = None
    same = phone == pc
    lp, lc = dict(leaves(phone)) if phone is not None else {}, dict(leaves(pc)) if pc is not None else {}
    paths = set(lp) | set(lc)
    agree = sum(1 for k in paths if k in lp and k in lc and lp[k] == lc[k]) / max(1, len(paths))
    print(f"{req['label']:<22} stop={rep.get('stop'):<7} prompt {rep.get('prompt_tokens')} tok "
          f"{rep.get('prompt_ms', 0) / 1000:.0f}s | gen {rep.get('gen_tokens')} tok {rep.get('gen_ms', 0) / 1000:.0f}s | "
          f"JSON {'IDENTICAL' if same else 'differs'} | leaves agreeing {agree:.2f}"
          + ("" if phone is not None else " | PHONE JSON UNREADABLE"))
    if req["pass"] == "timing" and phone is not None and pc is not None:
        i, scenes = req["chunk"], req["upstream"]["scenes"]
        v = load_json(os.path.join(ROOT, "variants", "timing", req["variant"] + ".json"))
        dp = T.timing_decode(i, phone, v, scenes=scenes)
        dc = T.timing_decode(i, pc, v, scenes=scenes)
        beds_n = beds_same = hits_p = hits_c = hits_both = 0
        for k in sorted(x for x in set(dp) | set(dc) if x.startswith("scene_")):
            a, b = dp.get(k) or {}, dc.get(k) or {}
            ba, bb = a.get("beds", {}), b.get("beds", {})
            for key in set(ba) | set(bb):
                beds_n += 1
                beds_same += ba.get(key) == bb.get(key)
            ha, hb = {tuple(h) for h in a.get("hits", [])}, {tuple(h) for h in b.get("hits", [])}
            hits_p += len(ha)
            hits_c += len(hb)
            hits_both += len(ha & hb)
        print(f"    timing decode: beds agreeing {beds_same}/{beds_n} (key kept + same start/end) | one-shot hits "
              f"phone {hits_p}, PC {hits_c}, both {hits_both}")
        for side, d in (("phone", dp), ("PC", dc)):
            try:
                m = T.timing_score(i, d, scenes=scenes)[0]
            except Exception as e:  # noqa: BLE001  (no gold for this chunk)
                m = None
            if m:
                n = {k[2:]: v for k, v in m.items() if k.startswith("n_")}
                prec = n["fam_pm1"] / n["pred_hits"] if n.get("pred_hits") else None
                rec = n["fam_found"] / n["gold_hits"] if n.get("gold_hits") else None
                print(f"    vs gold ({side}): one-shot precision fam {prec if prec is None else round(prec, 3)}, "
                      f"recall fam {rec if rec is None else round(rec, 3)}, bed start ok "
                      f"{n.get('bed_start_ok')}/{n.get('bed_slots')}, onsets {n.get('onset_hit')}/{n.get('onsets')}")
print(f"phone total: prompt {tot['prompt_ms'] / 60000:.1f} min, generation {tot['gen_ms'] / 60000:.1f} min")
