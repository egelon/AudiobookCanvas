#!/usr/bin/env python3
"""
Generate soundscape bundle audio from ElevenLabs Sound Effects, and emit each
bundle's runtime `bundle.json` manifest.

Reads a spec file (tools/soundscape/specs/<bundle>.json) whose `assets[]` carry
BOTH the generation fields (prompt / duration / loop / prompt_influence) and the
runtime manifest fields (semantic_key / category / intensity_level / file /
valence / arousal). For each asset it calls ElevenLabs, writes the audio to
app/src/main/assets/ambience/<bundle_id>/<file>, then writes a
bundle.json that contains ONLY the runtime fields the app's AmbienceManifestParser
reads (generation prompts are recorded in `provenance`, not shipped as a field).

API contract (verified against elevenlabs.io/docs, 2026):
  POST https://api.elevenlabs.io/v1/sound-generation?output_format=mp3_44100_128
  headers: xi-api-key: <key>
  body: { text, duration_seconds(0.5-30|null=auto), prompt_influence(0-1),
          loop(bool, v2 only), model_id }
  -> 200 with raw mp3 bytes.

Auth: create tools/soundscape/.env (gitignored) with a single line
  ELEVENLABS_API_KEY=sk_...
(an already-set ELEVENLABS_API_KEY environment variable takes precedence if present).

Usage:
  python tools/soundscape/generate_bundles.py core fantasy
  python tools/soundscape/generate_bundles.py --dry-run core     # print plan + cost, no calls
  python tools/soundscape/generate_bundles.py --manifest-only core  # re-emit bundle.json only

*** LICENSING (read tools/soundscape/README.md) ***
ElevenLabs' Prohibited Use Policy 9(c) forbids selling/distributing generated SFX
"on a standalone basis ... as isolated files ... or other collections of sounds."
Shipping these files as bundled pack assets is that prohibited pattern. The license
field below is therefore set HONESTLY to "ElevenLabs-Generated" (NOT CC0) — which
means the app's CC0-only AmbienceManifestParser gate will REJECT them by design.
Use this tooling for the compliant BYO-key baked-into-output path, or source
CC0/commissioned audio for anything you actually ship as a bundle.
"""
import argparse
import json
import os
import sys
import time
import urllib.request
import urllib.error

API_URL = "https://api.elevenlabs.io/v1/sound-generation"
MODEL_ID = "eleven_text_to_sound_v2"
DEFAULT_FORMAT = "mp3_44100_128"

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ASSETS_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "assets", "ambience")
SPECS_DIR = os.path.join(os.path.dirname(__file__), "specs")
ENV_FILE = os.path.join(os.path.dirname(__file__), ".env")


def load_env_file(path):
    """Parse a minimal `.env` (KEY=VALUE per line; #-comments and blanks ignored;
    surrounding quotes/whitespace stripped). Stdlib only. Returns a dict."""
    values = {}
    if not os.path.exists(path):
        return values
    with open(path, encoding="utf-8") as f:
        for raw in f:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, _, val = line.partition("=")
            values[key.strip()] = val.strip().strip('"').strip("'")
    return values


def resolve_api_key():
    """Prefer an already-set env var, else read tools/soundscape/.env."""
    return os.environ.get("ELEVENLABS_API_KEY") or load_env_file(ENV_FILE).get("ELEVENLABS_API_KEY")


def credits_for(asset):
    """~40 credits/sec when duration set; 200 flat when auto (duration null)."""
    dur = asset.get("duration_seconds")
    return 200 if dur is None else int(round(40 * dur))


def generate_one(asset, api_key, out_path, fmt):
    body = {
        "text": asset["prompt"],
        "model_id": MODEL_ID,
        "prompt_influence": asset.get("prompt_influence", 0.3),
        "loop": bool(asset.get("loop", False)),
    }
    if asset.get("duration_seconds") is not None:
        body["duration_seconds"] = asset["duration_seconds"]

    url = f"{API_URL}?output_format={fmt}"
    data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(url, data=data, method="POST")
    req.add_header("xi-api-key", api_key)
    req.add_header("Content-Type", "application/json")

    for attempt in range(5):
        try:
            with urllib.request.urlopen(req, timeout=180) as resp:
                payload = resp.read()
            os.makedirs(os.path.dirname(out_path), exist_ok=True)
            with open(out_path, "wb") as f:
                f.write(payload)
            return len(payload)
        except urllib.error.HTTPError as e:
            if e.code == 429 and attempt < 4:
                wait = 2 ** attempt
                print(f"    429 rate-limited, backing off {wait}s...")
                time.sleep(wait)
                continue
            raise RuntimeError(f"HTTP {e.code}: {e.read().decode('utf-8', 'replace')[:300]}")
    raise RuntimeError("exhausted retries")


def emit_manifest(spec, bundle_dir):
    """Write the runtime bundle.json (only fields AmbienceManifestParser reads)."""
    license_str = spec.get("license", "ElevenLabs-Generated")
    out = {
        "bundle_id": spec["bundle_id"],
        "display_name": spec["display_name"],
        "genre": spec["genre"],
        "version": spec.get("version", 1),
        "tier": spec.get("tier", "FREE_BUILTIN"),
        "sku": spec.get("sku"),
        "assets": [],
    }
    for a in spec["assets"]:
        out["assets"].append({
            "semantic_key": a["semantic_key"],
            "category": a["category"],
            "intensity_level": a["intensity_level"],
            "file": a["file"],
            "valence": a["valence"],
            "arousal": a["arousal"],
            "license": license_str,
            "provenance": f"ElevenLabs {MODEL_ID} | loop={bool(a.get('loop', False))} "
                          f"dur={a.get('duration_seconds')} pi={a.get('prompt_influence', 0.3)} "
                          f"| prompt: {a['prompt']}",
        })
    path = os.path.join(bundle_dir, "bundle.json")
    os.makedirs(bundle_dir, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, indent=2, ensure_ascii=False)
    print(f"  wrote manifest {path} ({len(out['assets'])} assets)")


def run_bundle(name, api_key, dry_run, manifest_only):
    spec_path = os.path.join(SPECS_DIR, f"{name}.json")
    with open(spec_path, encoding="utf-8") as f:
        spec = json.load(f)
    fmt = spec.get("defaults", {}).get("output_format", DEFAULT_FORMAT)
    bundle_dir = os.path.join(ASSETS_DIR, spec["bundle_id"])
    total_credits = sum(credits_for(a) for a in spec["assets"])
    # SFX pay-as-you-go ~= $0.12/min = $0.002/sec; ~40 credits/sec -> ~$0.00005/credit.
    est_usd = total_credits * 0.00005

    print(f"\n=== bundle '{spec['bundle_id']}' — {len(spec['assets'])} assets, "
          f"~{total_credits} credits (~${est_usd:.2f} est. pay-as-you-go) ===")

    if manifest_only:
        emit_manifest(spec, bundle_dir)
        return

    for a in spec["assets"]:
        kind = "loop-bed" if a.get("loop") else "one-shot"
        line = f"  [{a['semantic_key']} L{a['intensity_level']} {kind}] -> {a['file']}"
        if dry_run:
            print(line + f"  (~{credits_for(a)} cr)  \"{a['prompt'][:70]}...\"")
            continue
        print(line)
        out_path = os.path.join(bundle_dir, a["file"])
        size = generate_one(a, api_key, out_path, fmt)
        print(f"      {size} bytes")

    if not dry_run:
        emit_manifest(spec, bundle_dir)


def main():
    ap = argparse.ArgumentParser(description="Generate soundscape bundles via ElevenLabs SFX.")
    ap.add_argument("bundles", nargs="+", help="bundle spec names, e.g. core fantasy")
    ap.add_argument("--dry-run", action="store_true", help="print plan + cost, make no API calls")
    ap.add_argument("--manifest-only", action="store_true", help="only (re)write bundle.json")
    args = ap.parse_args()

    api_key = resolve_api_key()
    if not (args.dry_run or args.manifest_only) and not api_key:
        sys.exit(
            "ELEVENLABS_API_KEY not found. Create tools/soundscape/.env with a line\n"
            "  ELEVENLABS_API_KEY=sk_...\n"
            "(or set it as an environment variable), or use --dry-run / --manifest-only.")

    for name in args.bundles:
        run_bundle(name, api_key, args.dry_run, args.manifest_only)


if __name__ == "__main__":
    main()
