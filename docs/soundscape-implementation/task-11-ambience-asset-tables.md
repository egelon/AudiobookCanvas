# Task 11 — AmbienceAsset + SceneLayer tables + Room v8

**Phase:** C · **Depends on:** 07 · **State:** Open

## Goal
Schema for the soundscape engine: the asset catalog (bundled CC0 + generated) and
the per-scene layer mix rows. Additive migration v7 → v8.

## Scope
- `data/local/entities/AmbienceAsset.java`:
  - `int id` (PK auto, `@NonNull`),
  - `Integer project_id` (NULLABLE — `null` = global bundled asset; set = generated
    per project) FK → `audiobookProject(id)` `onDelete = CASCADE`, `@Index`,
  - `String effect_key` (`@NonNull`, e.g. `rain`,`tavern`),
  - `String category` (`@NonNull`, `"BED"|"ONESHOT"|"MUSIC"`),
  - `int intensity_level` (1..N),
  - `String file_path` (`@NonNull`; for bundled, a resource/asset reference),
  - `double valence`, `double arousal`,
  - `String source` (`"BUNDLED"|"GENERATED"`),
  - `String license`, `String provenance` (CC0 URL or generation seed/params).
- `data/local/entities/SceneLayer.java`:
  - `int id` (PK auto), `int scene_id` (FK → `scene(id)` CASCADE, `@Index`),
  - `int asset_id` (FK → `ambienceAsset(id)` CASCADE, `@Index`),
  - `String role` (`"BED"|"ONESHOT"|"MUSIC"`), `int volume` (0–100),
  - `Integer oneshot_frequency_per_min` (nullable; one-shots only),
  - `long seed` (for deterministic scheduling).
- DAOs: `AmbienceAssetDao extends BaseDao<AmbienceAsset>`
  (`getBundled()`, `findByEffectAndLevel(effect, level, projectId-or-null)`,
  `getForProject(projectId)`); `SceneLayerDao extends BaseDao<SceneLayer>`
  (`getLayersForScene(sceneId)`, `deleteLayersForScene(sceneId)`).
- `AudiobookProjectDatabase`: register both entities; `version = 8`; expose the
  two DAOs; add `MIGRATION_7_8`.

## Migration SQL (`MIGRATION_7_8`)
```sql
CREATE TABLE IF NOT EXISTS ambienceAsset (
  id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
  project_id INTEGER,
  effect_key TEXT NOT NULL,
  category TEXT NOT NULL,
  intensity_level INTEGER NOT NULL DEFAULT 1,
  file_path TEXT NOT NULL,
  valence REAL NOT NULL DEFAULT 0,
  arousal REAL NOT NULL DEFAULT 0,
  source TEXT NOT NULL DEFAULT 'BUNDLED',
  license TEXT,
  provenance TEXT,
  FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_ambienceAsset_project_id ON ambienceAsset(project_id);
CREATE TABLE IF NOT EXISTS sceneLayer (
  id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
  scene_id INTEGER NOT NULL,
  asset_id INTEGER NOT NULL,
  role TEXT NOT NULL,
  volume INTEGER NOT NULL DEFAULT 15,
  oneshot_frequency_per_min INTEGER,
  seed INTEGER NOT NULL DEFAULT 0,
  FOREIGN KEY(scene_id) REFERENCES scene(id) ON DELETE CASCADE,
  FOREIGN KEY(asset_id) REFERENCES ambienceAsset(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_sceneLayer_scene_id ON sceneLayer(scene_id);
CREATE INDEX IF NOT EXISTS index_sceneLayer_asset_id ON sceneLayer(asset_id);
```
Nullable `project_id` → no `NOT NULL`. Match Room's generated v8 JSON exactly.

## RED / GREEN / REFACTOR
Reuse the migration-test harness (task 01). Instrumented `MigrationTest` step
v7→v8 asserting both tables. Instrumented-only acceptable; compile gate must pass
and `8.json` generate.

## Done when
Compile gate green; `8.json` generated; migration test written; index row →
Closed; handoff log appended.
