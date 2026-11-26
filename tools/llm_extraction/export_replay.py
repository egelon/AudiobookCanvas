"""Export pass requests for the phone spike's replay mode (LlmSpikeActivity, `--es run replay`).

python -I export_replay.py <out_dir> [--chunks 8,0] [--seed 1] [--passes profile:v1,cast:v3,...]
Each request = one JSON {label, pass, variant, chunk, seed, system, user, schema, max_tokens, pc_reply}:
the teacher-forced request the lab sends to LM Studio for that pass (built by the pass's own builder),
plus the PC's saved reply for the same seed when it exists. Labels sort in run order (chunk by chunk).
Push: adb push <out_dir>/. /sdcard/Android/data/com.nimbusbg.audiobookcanvas/files/llm_spike/replay/
The files quote the novel: <out_dir> belongs under runs/ (gitignored)."""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, ROOT, load_json, save_json
from lab.passes import PASSES
import lab.passes2  # noqa: F401  (registers the other passes)


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


OUT = sys.argv[1]
CHUNKS = [int(x) for x in arg("--chunks", "8,0").split(",")]
SEED = int(arg("--seed", "1"))
# The kept variant of each pass whose PROMPT is current (decode-only successors share it).
DEFAULT = "profile:v1,cast:v3,speakers:v8,scenes:v6,sound:v4,delivery:v1"
PLAN = [p.split(":") for p in arg("--passes", DEFAULT).split(",")]

os.makedirs(OUT, exist_ok=True)
n = 0
for ci, i in enumerate(CHUNKS):
    for pi, (name, var) in enumerate(PLAN):
        v = load_json(os.path.join(ROOT, "variants", name, var + ".json"))
        req = PASSES[name][0](i, dict(v, _seed=SEED))
        if "calls" in req:
            raise SystemExit(f"{name} {var}: multi-call passes are not exported")
        rec_path = os.path.join(RUNS, name, var, f"c{i}_s{SEED}.json")
        pc = load_json(rec_path) if os.path.exists(rec_path) else {}
        if pc and pc.get("raw", {}).get("user") not in (None, req["user"]):
            print(f"warning: {name} {var} c{i}: saved PC prompt differs from the current builder's")
        label = f"{ci:02d}_c{i}_{pi}{name}"
        save_json(os.path.join(OUT, label + ".json"), {
            "label": label, "pass": name, "variant": var, "chunk": i, "seed": SEED,
            "system": req["system"], "user": req["user"], "schema": req["schema"], "max_tokens": req["max_tokens"],
            "pc_reply": pc.get("raw", {}).get("content"), "pc_info": pc.get("info")})
        n += 1
print(f"{n} requests -> {OUT}")
