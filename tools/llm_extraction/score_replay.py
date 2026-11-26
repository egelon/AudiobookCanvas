"""Score the phone's replay replies against the PC's replies for the SAME requests.

python -I score_replay.py <export_dir> <phone_reply_dir>
<phone_reply_dir> = what `adb pull .../files/llm_spike/<model>/replay` brought back (<label>.reply.json).
Per request: phone stop reason and speed, whether the JSON is identical to the PC's, the pass metric for
the phone and for the PC (decoded by the variant's own decoder, so decode-only rules apply), and for the
speaker pass the share of lines where phone and PC agree. Ends with the phone time per pass and chunk."""
import json, os, sys, glob, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import ROOT, load_json
from lab.passes import PASSES
import lab.passes2  # noqa: F401

# the decode-only successor whose rules to apply on top of each exported prompt variant
DECODE_AS = {"speakers": "v16", "scenes": "v6", "sound": "v5"}
HEADLINE = {"speakers": "speaker_acc_adj", "scenes": "boundary_f1", "sound": "key_jaccard",
            "delivery": "mood_agree", "cast": "speaker_available", "profile": "genre_fantasy"}

exp_dir, rep_dir = sys.argv[1], sys.argv[2]
per_pass = collections.defaultdict(lambda: [0, 0, 0])  # prompt_ms, gen_ms, n
for path in sorted(glob.glob(os.path.join(exp_dir, "*.json"))):
    req = load_json(path)
    rp = os.path.join(rep_dir, req["label"] + ".reply.json")
    if not os.path.exists(rp):
        print(f"{req['label']}: no phone reply")
        continue
    rep = load_json(rp)
    name, i = req["pass"], req["chunk"]
    v = load_json(os.path.join(ROOT, "variants", name, DECODE_AS.get(name, req["variant"]) + ".json"))
    _, decode, score = PASSES[name]
    row = {"stop": rep["stop"], "prompt_tps": round(rep["prompt_tokens"] * 1000 / max(1, rep["prompt_ms"]), 1),
           "gen_tps": round(rep["gen_tokens"] * 1000 / max(1, rep["gen_ms"]), 1),
           "s": round((rep["prompt_ms"] + rep["gen_ms"]) / 1000)}
    p = per_pass[name]
    p[0] += rep["prompt_ms"]; p[1] += rep["gen_ms"]; p[2] += 1
    phone = pc = None
    try:
        phone = json.loads(rep["content"])
    except ValueError:
        row["phone_json"] = "INVALID"
    if req.get("pc_reply"):
        pc = json.loads(req["pc_reply"])
        row["identical"] = phone == pc
    key = HEADLINE.get(name)
    for who, data in (("phone", phone), ("pc", pc)):
        if data is not None:
            res = decode(i, data, v)
            row[who] = score(i, res)[0].get(key)
            if name == "speakers":
                row[who + "_lines"] = res
    if name == "speakers" and "phone_lines" in row and "pc_lines" in row:
        a, b = row.pop("phone_lines"), row.pop("pc_lines")
        row["line_agree"] = round(sum(x == y for x, y in zip(a, b)) / len(a), 3)
    row.pop("phone_lines", None); row.pop("pc_lines", None)
    print(req["label"], json.dumps(row))
print("phone time per pass (mean per chunk):")
tot = 0
for name, (pm, gm, n) in per_pass.items():
    tot += (pm + gm) / n
    print(f"  {name:9s} read {pm / n / 1000:6.0f} s  generate {gm / n / 1000:6.0f} s")
print(f"  total     {tot / 1000 / 60:.1f} min per chunk")
