# Task 08 — SceneRepository.persistScenes (idempotent)

**Phase:** B · **Depends on:** 06, 07 · **State:** Open

## Goal
Persist `SceneDraft`s as `Scene` rows idempotently (re-running analysis over an
offset range must not duplicate), and construct the stable `scene_uid` app-side.

## Scope
- Define `data/network/SceneDraft.java` (or `util/`) — a plain holder produced by
  analyzers (tasks 09/10): `startOffset`, `endOffset` (byte), `valence`,
  `arousal`, optional `description`, optional `participantNames`/`ids`. (Primary/
  secondary atmosphere + intensity are derived, not supplied — see below.)
- `data/repository/SceneRepository.java` (executor/listener pattern):
  `persistScenes(int projectId, int bookSourceId, List<SceneDraft> drafts,
  String analysisSource, listener)`:
  1. For the covered offset window, call `SceneDao.deleteScenesInRange(projectId,
     min(start), max(end))` FIRST (idempotency).
  2. For each draft: derive `primary/secondary_atmosphere` via
     `MoodVocabulary.atmospherePair(v,a)` and `intensity_level` via
     `MoodVocabulary.intensityLevel(a)` (task 06).
  3. Insert the `Scene` (uid empty for now).
  4. After insert, set `scene_uid = "scene_" + id + "_" + primary + "_" +
     secondary"` (sanitize: lowercase, non-alphanumeric → `_`) and update the row.
  5. Insert `SceneCharacterCrossRef` rows for participants if provided.
- Provide a pure static `buildSceneUid(int id, String primary, String secondary)`
  for unit testing.

## RED
1. `SceneUidTest` (pure): `buildSceneUid(7,"Epic Combat","High Tension")` →
   `"scene_7_epic_combat_high_tension"`; non-alphanumerics collapse to `_`;
   already-clean input is unchanged.
2. Idempotency: this needs the DAO. Factor the **decision** into a pure helper if
   possible, but the delete-then-insert is DB-bound → instrumented test:
   persisting the same drafts twice yields the same row count (no dupes). Write
   it; instrumented-only acceptable.

## GREEN / REFACTOR
Implement; keep `buildSceneUid` + atmosphere/intensity derivation in pure helpers.

## Gotchas
- Atmosphere/intensity are derived HERE from V-A via `MoodVocabulary`, so the free
  and LLM analyzers only need to emit V-A (+ optional description) — keeps the two
  analyzers consistent.
- Delete-by-range must use the SAME offset window the drafts cover, or you’ll
  orphan/duplicate scenes on partial re-runs.

## Done when
`SceneUidTest` green; compile gate green; idempotency test written; index row →
Closed; handoff log appended (document the uid sanitization rule precisely).
