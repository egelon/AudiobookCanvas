# Task 07 — Scene tables + Room v7

**Phase:** B · **Depends on:** 01 · **State:** Open

## Goal
Schema for scenes as byte-offset spans with mood, plus per-project genre. Additive
migration v6 → v7.

## Scope
- `data/local/entities/Scene.java`:
  - `int id` (PK auto, `@NonNull`), `int project_id` (`@NonNull`, FK →
    `audiobookProject(id)` CASCADE, `@Index`), `int book_source_id` (FK →
    `bookSource(id)` CASCADE, `@Index`),
  - `long start_offset`, `long end_offset` (byte offsets),
  - `String scene_uid`, `String description`,
  - `String primary_atmosphere`, `String secondary_atmosphere`,
  - `double valence`, `double arousal`, `int intensity_level`,
  - `String analysis_source` (`"ON_DEVICE"|"LLM"`, plain String like `gender`),
  - `String state` (`"DETECTED"|"MIXED"`, default `"DETECTED"`).
- `data/local/entities/SceneCharacterCrossRef.java`: composite-key join
  (`scene_id`, `character_id`), FKs to `scene(id)` and `storyCharacter(id)`
  CASCADE, indices on both columns.
- `data/local/dao/SceneDao.java` extends `BaseDao<Scene>`:
  `getScenesByProjectId(int)` (LiveData + a sync variant),
  `deleteScenesInRange(int projectId, long start, long end)`,
  `getScenesOverlapping(int projectId, long start, long end)`.
- `data/local/entities/AudiobookData.java`: add `@ColumnInfo("genre") String
  genre` and `@ColumnInfo("musical_world") String musicalWorld` (+getters/setters).
- `AudiobookProjectDatabase`: register `Scene.class`, `SceneCharacterCrossRef.class`;
  `version = 7`; expose `sceneDao()`; add `MIGRATION_6_7`.

## Migration SQL (`MIGRATION_6_7`)
```sql
CREATE TABLE IF NOT EXISTS scene (
  id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
  project_id INTEGER NOT NULL,
  book_source_id INTEGER NOT NULL,
  start_offset INTEGER NOT NULL,
  end_offset INTEGER NOT NULL,
  scene_uid TEXT,
  description TEXT,
  primary_atmosphere TEXT,
  secondary_atmosphere TEXT,
  valence REAL NOT NULL DEFAULT 0,
  arousal REAL NOT NULL DEFAULT 0,
  intensity_level INTEGER NOT NULL DEFAULT 1,
  analysis_source TEXT,
  state TEXT NOT NULL DEFAULT 'DETECTED',
  FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE,
  FOREIGN KEY(book_source_id) REFERENCES bookSource(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_scene_project_id ON scene(project_id);
CREATE INDEX IF NOT EXISTS index_scene_book_source_id ON scene(book_source_id);
CREATE TABLE IF NOT EXISTS sceneCharacterCrossRef (
  scene_id INTEGER NOT NULL,
  character_id INTEGER NOT NULL,
  PRIMARY KEY(scene_id, character_id),
  FOREIGN KEY(scene_id) REFERENCES scene(id) ON DELETE CASCADE,
  FOREIGN KEY(character_id) REFERENCES storyCharacter(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_sceneCharacterCrossRef_scene_id ON sceneCharacterCrossRef(scene_id);
CREATE INDEX IF NOT EXISTS index_sceneCharacterCrossRef_character_id ON sceneCharacterCrossRef(character_id);
ALTER TABLE audiobookData ADD COLUMN genre TEXT;
ALTER TABLE audiobookData ADD COLUMN musical_world TEXT;
```
`double`→`REAL`, `long`/`int`/`boolean`→`INTEGER`. Schema must match Room's
generated v7 JSON exactly. Confirm `storyCharacter` PK column name from the entity
before referencing it in the FK.

## RED / GREEN / REFACTOR
Reuse the migration-test setup turned on in Task 01 (exportSchema + room-testing).
Write an instrumented `MigrationTest` step v6→v7 asserting the new tables/columns
exist. Instrumented-only acceptable; compile gate must pass and `7.json` generate.

## Done when
Compile gate green; `7.json` generated; migration test written; index row →
Closed; handoff log appended.
