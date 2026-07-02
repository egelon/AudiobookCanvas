# tools/soundscape — ambience bundle generator

Local DOX contract. Rail: root [CLAUDE.md](../../CLAUDE.md). **Not part of the Android app** — standalone build-time Python tooling.

## Purpose / Ownership

[README.md](README.md) is authoritative for usage, prerequisites, cost, and the full licensing warning — read it first. This doc records only the binding deltas.

## Local Contracts

- **ElevenLabs licensing, binding (per ElevenLabs support, 2026-07):** generated SFX may ship **pre-baked in `FREE_BUILTIN` bundles** (free, not IAP-gated) but may **never be sold** — §9(c) forbids distributing the output as paid/standalone pack files, so **IAP bundles must be CC0/commissioned**. Manifests label clips `"ElevenLabs-Generated"` (not CC0); the app's tier-aware gate `AmbienceManifestParser.isShippableForTier` enforces the rule. **Never flip a license to `CC0-1.0`** — false attestation.
- Other compliant path: BYO-key generation baked into a user's unique render (never shipped as a reusable file).
- `.env` (`ELEVENLABS_API_KEY`) is gitignored — never commit it; a paid ElevenLabs plan is required for commercial rights.

## Verification

- `python tools/soundscape/generate_bundles.py --dry-run core fantasy` (no key, no API calls).

## Child DOX Index

_No child contract docs below this node yet._
