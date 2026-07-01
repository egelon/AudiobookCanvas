# tools/soundscape — ambience bundle generator

Local DOX contract. Rail: root [CLAUDE.md](../../CLAUDE.md). **Not part of the Android app** — standalone build-time Python tooling.

## Purpose / Ownership

[README.md](README.md) is authoritative for usage, prerequisites, cost, and the full licensing warning — read it first. This doc records only the binding deltas.

## Local Contracts

- **ElevenLabs §9(c), binding:** generated SFX may never ship as standalone/bundled pack files — even for free built-in bundles. Manifests label clips `"ElevenLabs-Generated"` (not CC0) and the app's `AmbienceManifestParser` rejects them by design. **Never flip a license to `CC0-1.0`** — false attestation.
- Compliant paths only: BYO-key generation baked into a user's unique render, or local prototyping later replaced with CC0/commissioned audio.
- `.env` (`ELEVENLABS_API_KEY`) is gitignored — never commit it; a paid ElevenLabs plan is required for commercial rights.

## Verification

- `python tools/soundscape/generate_bundles.py --dry-run core fantasy` (no key, no API calls).

## Child DOX Index

_No child contract docs below this node yet._
