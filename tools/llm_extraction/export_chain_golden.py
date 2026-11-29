"""Golden file for the app's Java port of the chain (app/.../data/extraction/ExtractionChain): runs chain.py
on the dev chunks against a FAKE model (seeded, schema-valid random replies built from the book's names, so
roster merge / alias cleaning / label / tag paths are all exercised) and records every request and reply plus
the assembled output and final roster. A throwaway JVM test replays the replies through the Java chain and
requires byte-identical requests and identical output.

python -I export_chain_golden.py [chains/best7.json]   ->  runs/golden/chain_golden.json (quotes the book:
gitignored, never commit)."""
import json
import os
import random
import runpy
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, ROOT)
import lab.common as common  # noqa: E402

CFG = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "chains", "best7.json")
POOL = []
for c in common.REF["full_cast"]:
    POOL.append(c["canonical_name"])
    POOL.extend(a for a in c.get("aliases", []) if a)
POOL += ["she", "he", "the orc", "Varian Wrynn", "Taretha Foxton", "Jaina", "Arthas", "a guard", "Unnamed boy"]
RNG = random.Random(7)
CALLS = []


def fake(schema, key=""):
    if "const" in schema:
        return schema["const"]
    if "enum" in schema:
        return RNG.choice(schema["enum"]) if schema["enum"] else ""
    t = schema.get("type")
    if t == "object":
        out = {}
        for k, v in schema.get("properties", {}).items():
            if RNG.random() < 0.04 and k not in ("cast", "scenes", "book_profile"):
                continue  # a lax provider that ignores 'required'
            out[k] = fake(v, k)
        return out
    if t == "array":
        hi = schema.get("maxItems", 3 if key != "cast" else 6)
        n = RNG.randint(0 if key != "scenes" else 1, hi if key != "scenes" else 7)
        return [fake(schema["items"], key) for _ in range(n)]
    if t == "string":
        if key in ("canonical_name", "cast"):
            return RNG.choice(POOL)
        if key == "aliases":
            return RNG.choice(POOL)
        return " ".join(RNG.choice(["dark", "hall", "quiet", "storm", "tense", "talk", "fear"]) for _ in range(3))
    if t == "integer":
        return RNG.randint(1, 10)
    if t == "number":
        return round(RNG.uniform(-1, 1), 2)
    if t == "boolean":
        return RNG.random() < 0.4
    return None


def fake_call(system, user, schema, seed, think=False, max_tokens=8192, name="out", mode="raw"):
    reply = fake(schema)
    if name == "scenes":
        for s in reply.get("scenes", []):
            if "start_line" in s and RNG.random() < 0.3:
                s["start_line"] = 0
    CALLS.append({"name": name, "system": system, "user": user, "schema": schema, "seed": seed, "reply": reply})
    return json.loads(json.dumps(reply)), {"stop": "stop", "prompt_tok": 0, "out_tok": 0}, {}


common.call = fake_call
sys.argv = ["chain.py", CFG, "--tag", "golden_fake"]
g = runpy.run_path(os.path.join(ROOT, "chain.py"), run_name="__main__")
out_dir = os.path.join(common.RUNS, "chain", "golden_fake")
chunks = []
for i in range(10):
    rec = common.load_json(os.path.join(out_dir, f"c{i}.json"))
    chunks.append({"index": i, "input_lines": common.chunk(i)["input_lines"], "segments": common.segments(i),
                   "extraction": rec["extraction"]})
golden = {"config": common.load_json(CFG), "vocab": common.VOCAB, "calls": CALLS, "chunks": chunks,
          "roster": common.load_json(os.path.join(out_dir, "roster.json")),
          "production_schema": common.load_json(os.path.join(common.DATA, "production_schema.json"))}
common.save_json(os.path.join(common.RUNS, "golden", "chain_golden.json"), golden)
print(len(CALLS), "calls ->", os.path.join(common.RUNS, "golden", "chain_golden.json"))
