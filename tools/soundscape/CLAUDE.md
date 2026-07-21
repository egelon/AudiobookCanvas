# tools/soundscape — ambience bundle generator

Local DOX contract. Rail: root [CLAUDE.md](../../CLAUDE.md). **Not part of the Android app** — standalone build-time Python tooling.

## Purpose / Ownership

[README.md](README.md) is authoritative for usage, prerequisites, cost, and the full licensing warning — read it first. This doc records only the binding deltas.

## Local Contracts

- **ElevenLabs licensing, binding (per ElevenLabs support, 2026-07):** generated SFX may ship **pre-baked in `FREE_BUILTIN` bundles** (free, not IAP-gated) but may **never be sold** — §9(c) forbids distributing the output as paid/standalone pack files, so **IAP bundles must be CC0/commissioned**. Manifests label clips `"ElevenLabs-Generated"` (not CC0); the app's tier-aware gate `AmbienceManifestParser.isShippableForTier` enforces the rule. **Never flip a license to `CC0-1.0`** — false attestation.
- Other compliant path: BYO-key generation baked into a user's unique render (never shipped as a reusable file).
- `.env` (`ELEVENLABS_API_KEY`) is gitignored — never commit it; a paid ElevenLabs plan is required for commercial rights.

## Verification

- `python tools/soundscape/generate_bundles.py --dry-run core fantasy high_fantasy romantasy heroic_warfront grimdark_war gothic_hell` (no key, no API calls).
- Genre bundles `high_fantasy`, `romantasy`, `heroic_warfront` (trademark-safe "Orcs & Alliance"), `grimdark_war` (trademark-safe "Grimdark War"; first to realize the sci-fi keys `reactor`/`scanner_ping`), and `gothic_hell` (trademark-safe "Gothic Hellscape") override genre-variable vocabulary keys + add genre-unique atmospheres. **Trademark-safe rule:** no franchise names in `bundle_id`, `display_name`, or ElevenLabs prompts.

## Child DOX Index

_No child contract docs below this node yet._
