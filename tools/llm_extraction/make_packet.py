"""Judge packet for an A/B comparison of two variants of one pass.

python -I make_packet.py <pass> <variantA> <variantB>  ->  runs/<pass>/packet_<A>_vs_<B>.md
"""
import collections, glob, json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, ROOT, load_json, chunk, segments, ref_for_segment

PASS, A, B = sys.argv[1:4]


def recs(v):
    return [load_json(p) for p in sorted(glob.glob(os.path.join(RUNS, PASS, v, "c*_s*.json")))]


def variant_text(v):
    d = load_json(os.path.join(ROOT, "variants", PASS, v + ".json"))
    return f"note: {d.get('note', '')}\nopts: {json.dumps(d.get('opts', {}))}\n--- system ---\n{d['system']}\n--- user template ---\n{d['user']}"


out = [f"# Judge packet: pass `{PASS}`, A = `{A}`, B = `{B}`\n",
       "Scores are against gpt-5.4's output as stored by the app (the target), which can itself be wrong. "
       "Upstream inputs of this pass are the gpt-5.4 reference (teacher forcing). Runs: runs/" + PASS + "/<variant>/c<chunk>_s<seed>.json "
       "(full prompt, raw reply, reasoning, stats).\n"]
for v in (A, B):
    s = load_json(os.path.join(RUNS, PASS, v, "summary.json"))
    out.append(f"## Variant {'A' if v == A else 'B'} (`{v}`)\n```\n{variant_text(v)}\n```\n")
    out.append("### Summary\n```json\n" + json.dumps({"overall": s["overall"], "per_chunk": s["per_chunk"],
                                                     "failures": s["failures"]}, indent=1) + "\n```\n")
    rs = recs(v)
    if PASS == "speakers":
        out.append("### Errors (how many of the seeds made each one; `got` values)\n")
        for i in sorted({r["chunk"] for r in rs}):
            errs = collections.defaultdict(list)
            n = 0
            for r in rs:
                if r["chunk"] != i or "errors" not in r:
                    continue
                n += 1
                for e in r["errors"]:
                    errs[(e["L"], e["text"], e["want"])].append(e["got"])
            out.append(f"**chunk {i}** ({n} seeds)\n")
            for (L, text, want), gots in sorted(errs.items()):
                out.append(f"- L{L} {text!r}: want `{want}`, wrong in {len(gots)}/{n}: {dict(collections.Counter(gots))}")
            out.append("")
    else:
        out.append("### Sample outputs (seed with the lowest seed number per chunk) and errors\n")
        seen = set()
        for r in rs:
            if r["chunk"] in seen or "result" not in r:
                continue
            seen.add(r["chunk"])
            res = json.dumps(r["result"], ensure_ascii=False)
            out.append(f"**chunk {r['chunk']} seed {r['seed']}** metrics {json.dumps(r['metrics'])}\n```\n{res[:6000]}\n```")
            out.append("errors: ```" + json.dumps(r["errors"], ensure_ascii=False)[:3000] + "```\n")
if PASS != "speakers":
    out.append("## gpt-5.4 reference for the same chunks\n")
    for i in sorted({r["chunk"] for r in recs(A)}):
        ref = chunk(i)["reference"]
        key = {"cast": "cast_in_chunk", "scenes": "scene_breakdown", "sound": "scene_breakdown",
               "delivery": "ner_block", "profile": None}[PASS]
        val = ref.get(key) if key else load_json(os.path.join(ROOT, "data", "reference_book1.json"))["book_profile"]
        if PASS == "delivery":
            val = [{k: x[k] for k in ("canonical_name", "line", "emotion", "mood", "performance")} for x in val
                   if x["canonical_name"] != "Narrator"]
        if PASS == "scenes":
            val = [{k: s[k] for k in s if k != "sound_cues"} for s in val]
        out.append(f"**chunk {i}**\n```\n{json.dumps(val, ensure_ascii=False)[:6000]}\n```\n")
path = os.path.join(RUNS, PASS, f"packet_{A}_vs_{B}.md")
open(path, "w", encoding="utf-8").write("\n".join(out))
print(path, sum(len(x) for x in out), "chars")
