# Task 12 — CC0 bundle loader + manifest

**Phase:** C · **Depends on:** 11 · **State:** Open

## Goal
Define the bundled ambience library (metadata-only for code; actual audio files
curated separately) and seed it into `ambienceAsset` once on first run.

## Scope
- **Manifest** `app/src/main/assets/ambience/manifest.json` describing each
  bundled asset: `effect_key`, `category` (BED/ONESHOT/MUSIC), `intensity_level`,
  `file` (path under `assets/ambience/...` or a `raw` ref), `valence`, `arousal`,
  `license` (must be **CC0** — Kenney / OpenGameArt-CC0 only; see handoff/plan),
  `provenance` (source URL). Cover the mood families from
  `MoodVocabulary` (task 06) × intensity variants. For THIS task, real audio files
  are NOT required — include a few placeholder entries so the loader + tests work;
  record in the log that audio curation is a separate content task.
- **License doc** `docs/soundscape-implementation/AMBIENCE_MANIFEST.md` — human
  list mirroring the manifest (source + license per file).
- **Loader** `data/repository/AmbienceLibraryRepository.java`:
  `seedBundledAssetsIfEmpty(listener)` — if no BUNDLED assets exist, parse the
  manifest and insert `AmbienceAsset` rows (`project_id=null`, `source="BUNDLED"`).
  Keep manifest **parsing** pure/injectable (parse from a `String`/`InputStream`)
  so it's unit-testable without `Context`.

## RED (`app/src/test/java/.../AmbienceManifestParserTest.java`, pure JUnit)
1. Parsing a sample manifest JSON string yields the expected list of asset POJOs
   with correct fields (effect_key, category, intensity_level, V-A, license).
2. A manifest entry whose `license` is not CC0/PD is REJECTED (or flagged) — the
   loader must not bundle non-CC0 files. Assert the parser surfaces this.
3. Malformed JSON → a clear exception, not a silent empty list.
Confirm RED.

## GREEN / REFACTOR
Implement the parser + POJO; the `seedBundledAssetsIfEmpty` DB write is thin glue
(compile gate / instrumented).

## Gotchas
- **Licensing is load-bearing:** only CC0/public-domain audio may ship as raw
  files. The parser's CC0 check is a guardrail against accidentally bundling
  Pixabay/Uppbeat/etc. (those are only legal when baked into output, not shipped).
- Keep effect_keys consistent with the setting dictionary in task 09 and the
  selection logic in task 13.

## Done when
Parser unit tests green; compile gate green; manifest + license doc committed;
index row → Closed; handoff log appended (note placeholder vs real audio status +
the effect_key vocabulary used).
