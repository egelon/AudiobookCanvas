# Soundscape implementation — TASK INDEX

Red→green→refactor TDD breakdown of
`docs/superpowers/plans/2026-06-29-scene-aware-soundscapes.md` (branch `music`).

**Workflow:** each task is implemented by one subagent that reads only
[`handoff.md`](handoff.md) + its own task file. On start set the row to
`In development`; on finish set it to `Closed` and append a `handoff.md` log entry.

**State legend:** `Open` (not started) · `In development` (claimed/in progress) ·
`Closed` (done, tests green or instrumented-only test written + compile green).

## Phase A — Source-of-truth (immutable file + byte-offset spans) — riskiest, first

| # | Task | Summary | Depends on | State |
|---|------|---------|-----------|-------|
| 01 | [BookSource entity + Room v6 migration](task-01-booksource-entity-migration.md) | New `bookSource` table + `textBlock` byte-offset columns; `MIGRATION_5_6`; register entity, bump version. | — | Closed |
| 02 | [readSpan byte-range reader](task-02-booksource-readspan.md) | `BookSourceRepository.readSpan(start,end)` — UTF-8 byte-range read; multibyte round-trip. | 01 | Closed |
| 03 | [Chunker emits byte offsets](task-03-chunker-byte-offsets.md) | `TextFileRepository` produces `(startByte,endByte)` chunk spans that reconstruct the source exactly. | 02 | Closed |
| 04 | [writeSource + insert offsets + back-fill](task-04-writesource-and-backfill.md) | Write the immutable file, store offsets on insert, back-fill legacy projects from existing `text`. | 01,02,03 | Closed |
| 05 | [Wire ViewModels to spans](task-05-wire-viewmodels-to-spans.md) | `ProcessTextFileViewModel`/`TextChunkingViewModel` fetch text via `readSpan` instead of copied strings. | 04 | Closed |

## Phase B — Scene & atmosphere model + analysis

| # | Task | Summary | Depends on | State |
|---|------|---------|-----------|-------|
| 06 | [MoodVocabulary util](task-06-mood-vocabulary.md) | Valence-arousal anchors; quantize V-A point → atmosphere family; arousal → intensity level. Pure logic. | — | Closed |
| 07 | [Scene tables + Room v7](task-07-scene-tables-migration.md) | `scene` (+`sceneCharacterCrossRef`) tables; `genre`/`musical_world` on `audiobookData`; `MIGRATION_6_7`. | 01 | Closed |
| 08 | [SceneRepository.persistScenes](task-08-scenerepository-persist.md) | Idempotent persist (delete-by-offset-range then insert); build `scene_uid`. | 06,07 | Closed |
| 09 | [OnDeviceSceneAnalyzer (free, offline)](task-09-ondevice-scene-analyzer.md) | Keyword setting dictionary + lexicon sentiment, windowed + smoothed + safe-boundary segmentation → SceneDrafts. | 06 | Closed |
| 10 | [LlmSceneAnalyzer (BYO-key)](task-10-llm-scene-analyzer.md) | Extend NER schema with `scenes`; parse; open-scene carry-forward; line→byte-offset mapping. | 06,08 | Closed |

## Phase C — Soundscape engine

| # | Task | Summary | Depends on | State |
|---|------|---------|-----------|-------|
| 11 | [AmbienceAsset + SceneLayer + Room v8](task-11-ambience-asset-tables.md) | Asset catalog + scene-layer mix rows + DAOs; `MIGRATION_7_8`. | 07 | Closed |
| 12 | [CC0 bundle loader + manifest](task-12-cc0-bundle-loader.md) | License manifest + first-run seeding of bundled `AmbienceAsset` rows. | 11 | Closed |
| 13 | [Scene→layer selection + dedup](task-13-layer-selection.md) | Nearest-V-A match within intensity+setting; reuse assets per atmosphere. Pure logic. | 06,11 | Closed |
| 14 | [One-shot scheduler](task-14-oneshot-scheduler.md) | `seed`+frequency+duration → deterministic one-shot placement times. Pure logic. | — | Closed |
| 15 | [Timeline mapping](task-15-timeline-mapping.md) | Per-line audio durations → map a scene's offset sub-range to `[startUs,endUs]`. Pure logic. | — | Closed |
| 16 | [Soundscape baking mixer + prefs](task-16-soundscape-mixer.md) | Extend `AudioMixingRepository` (beds + one-shots, v1 static); remove hardcoded `enchanted_duel`; add `SoundscapePreferences`. | 13,14,15 | Closed |

## Phase D — BYO-key generation

| # | Task | Summary | Depends on | State |
|---|------|---------|-----------|-------|
| 17 | [ElevenLabs generation + dedup cache](task-17-elevenlabs-generation.md) | ElevenLabs SFX/Music client + generation job; dedup by (atmosphere,level) per book; cache as `AmbienceAsset`. | 11,13 | Closed |
