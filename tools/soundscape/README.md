# Soundscape bundle generation (ElevenLabs Sound Effects)

Tooling to generate the audio for genre soundscape **bundles** and emit each bundle's runtime
`bundle.json` manifest. Prompts + generation parameters live in `specs/<bundle>.json`; the
generator calls the ElevenLabs Sound Effects API and writes the clips + manifest under
`app/src/main/assets/ambience/<bundle_id>/`.

> ## ⚠️ LICENSING — read before you ship anything
> ElevenLabs' **Prohibited Use Policy §9(c)** forbids selling/distributing Sound Effects output
> *"on a standalone basis … as isolated files, audio samples, music or sound libraries, or other
> collections of sounds."* Per **ElevenLabs support** (project owner's inquiry, 2026-07): clips
> **pre-baked into the app and NOT gated by an IAP are fine to ship** — the prohibited pattern is
> selling the output as packs/files. So:
>
> - **`FREE_BUILTIN` bundles** may ship these generated clips pre-baked in the APK.
> - **IAP (sold) bundles** may NOT contain them — those must be CC0 / commissioned-with-IP audio.
>
> The manifests still label these clips honestly as `"license": "ElevenLabs-Generated"` (NOT CC0).
> The app enforces the rule in code via the tier-aware gate
> `AmbienceManifestParser.isShippableForTier`: CC0/PD ships in any tier; `ElevenLabs-Generated`
> ships only in `FREE_BUILTIN`; everything else is rejected.
>
> **Other compliant uses of this tooling:**
> - Drive the **BYO-key generation tier**, where SFX is generated with the *end user's* key and
>   **baked into their unique rendered audiobook** (never shipped as a reusable file). The prompts in
>   `specs/*.json` are the reusable design for that path.
>
> Do not flip the license to `CC0-1.0` to get past the gate — that would be a false attestation.

## Prerequisites
- Python 3.8+ (standard library only — no pip installs; uses `urllib`).
- An ElevenLabs API key on a **paid** plan (commercial rights; free tier is non-commercial + requires
  attribution). Provide it via a **`.env` file** in this folder (`tools/soundscape/.env`):
  ```
  ELEVENLABS_API_KEY=sk_your_key_here
  ```
  Copy `.env.example` → `.env` and fill in the key. **`.env` is gitignored — never commit it.** (An
  already-set `ELEVENLABS_API_KEY` environment variable takes precedence if present.)

## Usage
```bash
# 1. Preview the plan + estimated cost, no API calls, no key needed:
python tools/soundscape/generate_bundles.py --dry-run core fantasy

# 2. Generate the audio + write bundle.json (needs the key):
python tools/soundscape/generate_bundles.py core fantasy

# 3. Re-emit just the manifests after editing a spec (no audio regen):
python tools/soundscape/generate_bundles.py --manifest-only core fantasy
```

## What it does per asset
- **Beds** (`"loop": true`) → seamless looping atmospheres (ElevenLabs v2 model blends end→start).
- **One-shots** (`"loop": false`) → short discrete events.
- Calls `POST https://api.elevenlabs.io/v1/sound-generation?output_format=mp3_44100_128` with
  `{ text, model_id: eleven_text_to_sound_v2, prompt_influence, loop, duration_seconds }`.
- Writes `app/src/main/assets/ambience/<bundle_id>/<file>` (e.g. `core/bed/rain_light.mp3`).
- Emits `app/src/main/assets/ambience/<bundle_id>/bundle.json` with only the runtime fields the app
  reads (`semantic_key, category, intensity_level, file, valence, arousal, license, provenance`);
  the generation prompt/params are recorded in `provenance`.

## Cost (pay-as-you-go)
Billing is ~**40 credits/sec** when `duration_seconds` is set (≈ **$0.002/sec**, i.e. **$0.12/min**);
auto-duration is a flat **200 credits**. The specced bundles:
- `core` — 121 clips (64 beds ~18–24 s + 57 one-shots 1–4 s) ≈ **~65k credits (~$3.25)**.
- `fantasy` — 32 clips (13 beds + 19 one-shots) ≈ **~14k credits (~$0.71)**.
- `high_fantasy` — 19 clips ≈ **~11k credits (~$0.54)**. Epic/noble register (elven halls, great hosts, dragons).
- `romantasy` — 19 clips ≈ **~10k credits (~$0.51)**. Fae courts, moonlit gardens, slow-burn, bonded dragons.
- `heroic_warfront` — 19 clips ≈ **~10k credits (~$0.48)**. Heroic-vs-horde war fantasy (Orcs & Alliance).
- `grimdark_war` — 19 clips ≈ **~9.5k credits (~$0.48)**. Grimdark industrial-gothic sci-fi war.
- `gothic_hell` — 19 clips ≈ **~9.6k credits (~$0.48)**. Dark gothic action-horror (Gothic Hellscape).

Generate a single bundle (or preview with `--dry-run` first) to spread the cost.

Run `--dry-run` for the exact per-bundle estimate. Watch the 30 s max per generation and `429`
rate-limits (the script backs off automatically).

## Coverage vs the 150-key vocabulary
`core` (121 clips) provides the universal physical/natural/human sounds; the genre bundles override the
genre-variable keys (`festive_crowd`, `market`, `projectile`, `mount`, `creature_roar`, `forge`,
`arcane_hum`, `energy_zap`, `bells`, `throne_room`, `siege`, `portal`, `airship`, …) with a genre-specific
realization and add genre-unique atmospheres:
- `fantasy` (32 clips) — rowdy tavern/market/village fantasy.
- `high_fantasy` / `heroic_warfront` (`genre: fantasy`) — epic-noble and heroic-vs-horde registers; they
  co-resolve with `fantasy` for a fantasy project (exact `semantic_key` wins, else nearest-V-A).
- `romantasy` (`genre: romance`), `grimdark_war` (`genre: sci-fi`), `gothic_hell` (`genre: horror`).

`grimdark_war` is the first bundle to **realize the sci-fi-only keys `reactor` and `scanner_ping`**
(previously fallback-only). To expand, add rows to `specs/*.json` (the schema is self-documenting) and
re-run. Keys with no asset in any owned bundle fall back to nearest-V-A at resolution time (see the
plan's `resolveLayers`).

## Format note
Output is `mp3_44100_128` to match the app's existing mp3 mixer inputs (`GeneralAudioInput`). If you
later need WAV/PCM for the mixer's pre-render step, switch `defaults.output_format` to `pcm_44100` and
wrap with a WAV header on device (the API has no direct `.wav` output).
