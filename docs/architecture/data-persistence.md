# Data Persistence (Room)

All durable state lives in a single Room (SQLite) database, `AudiobookProjectDatabase`. This document covers the database configuration, the **16 entities** and their foreign‑key graph, the migration chain (now `version = 17`; additive migrations exist for `2→11` and `15→17`; from `11` to `15` the pre‑release app deliberately shipped schema changes **without** migrations — see below), the `@Relation` POJOs used for joined reads, the per‑relation and per‑entity DAOs, the `BlockState` lifecycle, and the type converters.

## Responsibilities

- Define the schema: entities, columns, primary/foreign keys, indices.
- Provide DAOs for reads (as `LiveData`, with synchronous variants for off‑main‑thread work) and writes.
- Convert non‑primitive types (`Date`, `BlockState`) for SQLite storage.
- Carry the schema forward with **explicit additive migrations** so existing user projects survive upgrades.
- Own the background write thread pool used by the repository layer.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `AudiobookProjectDatabase` | `@Database` (v17), migrations, DAO accessors, write executor | `data/local/AudiobookProjectDatabase.java` |
| `AudiobookProject` | Root entity (one per project) | `data/local/entities/AudiobookProject.java` |
| `AudiobookData` | Per‑project metadata incl. language ISO, genre, musical world | `data/local/entities/AudiobookData.java` |
| `AppInfo` | Per‑project app/device info | `data/local/entities/AppInfo.java` |
| `StoryCharacter` | A character + assigned voice + reconciliation state | `data/local/entities/StoryCharacter.java` |
| `CharacterAlias` | Alias → canonical character mapping | `data/local/entities/CharacterAlias.java` |
| `TextBlock` | A chunk of text + byte span + its generated audio + state | `data/local/entities/TextBlock.java` |
| `CharacterLine` | One attributed line: byte span into `BookSource` (FK → project) | `data/local/entities/CharacterLine.java` |
| `LineTranslation` | Per‑line per‑language translated text overlay | `data/local/entities/LineTranslation.java` |
| `EditHistory` | Audit of line edits | `data/local/entities/EditHistory.java` |
| `BookSource` | Per‑project immutable source‑file metadata | `data/local/entities/BookSource.java` |
| `Scene` | A narrative scene + mood coordinates + byte span | `data/local/entities/Scene.java` |
| `SceneCharacterCrossRef` | Scene ↔ character join | `data/local/entities/SceneCharacterCrossRef.java` |
| `AmbienceAsset` | A bundled/generated soundscape asset | `data/local/entities/AmbienceAsset.java` |
| `SceneLayer` | One layer of a scene's soundscape mix | `data/local/entities/SceneLayer.java` |
| `SoundBundle` | A sound pack (tier, SKU, ownership, install state) | `data/local/entities/SoundBundle.java` |
| `ProjectProcessingState` | Per‑project carry‑forward (open scene, genre reasoning, last chunk) + the translation glossary | `data/local/entities/ProjectProcessingState.java` |
| `BlockState` | Enum: block lifecycle | `data/local/entities/BlockState.java` |
| `Converters` | `@TypeConverter`s (Date, BlockState) | `data/repository/Converters.java` |
| Relation POJOs | Joined read shapes | `data/local/relations/*.java` |
| DAOs | Query/write interfaces | `data/local/dao/*.java` |

## How it works / data flow

### Database configuration

`AudiobookProjectDatabase` (`data/local/AudiobookProjectDatabase.java:43-224`):

- `@Database(entities = { … }, version = 17, exportSchema = true)` — **16 entities**. `exportSchema = true` writes versioned JSON to `app/schemas/<dbFqcn>/<version>.json` (the `room.schemaLocation` arg is set in `app/build.gradle`).
- `@TypeConverters({ Converters.class })`.
- DB file name: `"Audiobook_Projects"`. Built with `.addMigrations(MIGRATION_2_3 … MIGRATION_10_11)` **and** `.fallbackToDestructiveMigration()` (`:286-287`). The explicit chain is the intended upgrade path; the destructive fallback is only a backstop (and still fires for the un‑bridged v1→v2 gap — see *Gotchas*).
- A process‑wide singleton via `getInstance(Context)` (synchronized, `:281`).
- `public static final ExecutorService databaseWriteExecutor = Executors.newFixedThreadPool(NUMBER_OF_THREADS)` (`:73`) — the shared background write pool used throughout the repository layer.
- Exposes **ten** DAO accessors (`:269-278`): `projectWithMetadataDao()`, `projectWithTextBlocksDao()`, `textBlockWithDataDao()`, `characterAliasDao()`, `bookSourceDao()`, `sceneDao()`, `ambienceAssetDao()`, `sceneLayerDao()`, `soundBundleDao()`, `projectProcessingStateDao()`. A `//TODO: add the other DAOs here!` marks that the per‑entity DAOs (`ProjectDao`, `AppInfoDao`, `AudiobookDataDao`) are still not reachable through the DB instance.

### Migration chain

Every migration is **additive** (explicit `ALTER`/`CREATE`, never `DROP`), so existing user projects survive an upgrade rather than being wiped:

| Migration | Lines | What it does |
|-----------|-------|--------------|
| `MIGRATION_2_3` | `:77-87` | `storyCharacter.merged_into_id` (+ index) — soft‑merge tombstone (cast reconciliation, "Phase 2 U1"). |
| `MIGRATION_3_4` | `:89-98` | `audiobookProject.roster_frozen INTEGER NOT NULL DEFAULT 0` — roster‑freeze flag. |
| `MIGRATION_4_5` | `:100-109` | `storyCharacter.age TEXT NOT NULL DEFAULT 'unknown'`. |
| `MIGRATION_5_6` | `:112-131` | New `bookSource` table (FK→`audiobookProject` CASCADE) + `textBlock.start_offset`/`end_offset` byte‑span columns (soundscape Phase A). |
| `MIGRATION_6_7` | `:134-172` | New `scene` + `sceneCharacterCrossRef` tables + `audiobookData.genre`/`musical_world` (soundscape Phase B). |
| `MIGRATION_7_8` | `:175-207` | New `ambienceAsset` + `sceneLayer` tables (soundscape Phase C). |
| `MIGRATION_8_9` | `:214-242` | `storyCharacter.role`/`prominence` + `ambienceAsset.bundle_id`/`semantic_key` + new `soundBundle` and `projectProcessingState` tables (soundscape cast axes + packs + carry‑forward). |
| `MIGRATION_9_10` | `:247-254` | `scene.sound_cues_json` — raw per‑scene semantic sound cues (nullable TEXT). |
| `MIGRATION_10_11` | `:260-268` | `characterLine.emotion` — nullable per‑line TTS performance direction (dialogue only), sent as the `gpt-4o-mini-tts` `instructions`. |
| *(none for `11→12`, `12→13`, `13→14`, `14→15`)* | — | **Deliberate.** From v12 (the scene‑anchored domain model, [2026‑07‑04 plan](../superpowers/plans/2026-07-04-scene-anchored-domain-model.md)) onward, the pre‑release app (no users; the sole developer reinstalls) ships schema changes **without** migrations and relies on `fallbackToDestructiveMigration()`. Additive migrations become mandatory again at the first published release. v12 added: `characterLine.project_id`/`start_offset`/`end_offset` (byte‑span anchoring + index on `(project_id, start_offset)`), `scene.pov_character_name`, `audiobookData.narration_pov`, `projectProcessingState.translation_glossary_json`, and the new `lineTranslation` table. v13 (Phase 5) DROPPED the legacy anchoring: `characterLine` lost `text_block_id`/`start_index` (its FK is now `project_id`→`audiobookProject` CASCADE), `textBlock` lost `background_track_id`/`background_track_volume`, and the **`MusicTrack` entity was deleted**. v14 added nullable `characterLine.mood` + `characterLine.performance` (Kitten TTS inputs). v15 added nullable `scene.last_error` (the stored premium voice failure). |
| `MIGRATION_15_16` | — | `ALTER TABLE sceneLayer ADD COLUMN timing_json TEXT` (nullable; the timed scene sounds). Written although the app is still pre‑release: the owner's phone holds bought ElevenLabs sounds that a destructive wipe would lose and pay for again. The next schema change is written the same way. |
| `MIGRATION_16_17` | — | `ALTER TABLE textBlock ADD COLUMN paragraph_starts TEXT` (nullable: where the chunk's paragraphs start; null for every book imported before). |

Each migrated `DEFAULT` is mirrored by a `@ColumnInfo(defaultValue = …)` on the entity so Room's runtime identity check matches the migrated DB byte‑for‑byte. Exported schemas live at `app/schemas/com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase/{6,7,8}.json`.

### Entity graph

```mermaid
erDiagram
    AudiobookProject ||--o| AudiobookData : project_id
    AudiobookProject ||--o| AppInfo : project_id
    AudiobookProject ||--o| BookSource : project_id
    AudiobookProject ||--o{ StoryCharacter : project_id
    AudiobookProject ||--o{ CharacterAlias : project_id
    AudiobookProject ||--o{ TextBlock : project_id
    AudiobookProject ||--o{ Scene : project_id
    AudiobookProject ||--o{ AmbienceAsset : project_id
    BookSource ||--o{ Scene : book_source_id
    StoryCharacter ||--o{ CharacterAlias : canonical_character_id
    AudiobookProject ||--o{ CharacterLine : project_id
    CharacterLine ||--o{ EditHistory : line_id
    CharacterLine ||--o{ LineTranslation : line_id
    Scene ||--o{ SceneCharacterCrossRef : scene_id
    StoryCharacter ||--o{ SceneCharacterCrossRef : character_id
    Scene ||--o{ SceneLayer : scene_id
    AmbienceAsset ||--o{ SceneLayer : asset_id
```

Foreign‑key behaviors (verified in the `@ForeignKey` annotations / migration SQL):

- `AudiobookData`, `AppInfo`, `StoryCharacter`, `CharacterAlias`, `TextBlock`, `BookSource`, `Scene` → `AudiobookProject(id)` `CASCADE`.
- `CharacterLine` → `TextBlock(id)` `CASCADE`; `EditHistory` → `CharacterLine(id)` `CASCADE`.
- `Scene.book_source_id` → `BookSource(id)` `CASCADE`; `CharacterAlias.canonical_character_id` → `StoryCharacter(id)` `CASCADE`.
- `SceneCharacterCrossRef` → `Scene(id)` + `StoryCharacter(id)` `CASCADE` (composite PK).
- `SceneLayer` → `Scene(id)` + `AmbienceAsset(id)` `CASCADE`.
- `AmbienceAsset.project_id` → `AudiobookProject(id)` `CASCADE`, **but nullable** — a `NULL` row is a globally‑shared bundled asset; a set `project_id` is a per‑project generated asset.
- Unique indices: `StoryCharacter` on `(name, project_id)`; `CharacterAlias` on `(project_id, alias)`.

### Notable entity fields

- **`AudiobookProject`** (`audiobookProject`): `id` (autoGen PK), `project_version`, `completed`, `last_processed_block_id`, `name`, `input_file_path`, `output_XML_file_path`, `output_audiobook_path`, `created_on`/`last_modified` (`Date`), and **`roster_frozen`** (v4+, `int`, default 0 — once set, NER no longer adds new characters).
- **`AudiobookData`** (`audiobookData`): `book_language` (`@NonNull`) holds the detected **ISO code** that drives the whole pipeline; plus `book_title`, `author`, `description`, **`genre`**/**`musical_world`** (v7+, nullable, set by scene analysis to steer soundscape mood), and **`narration_pov`** (v12, nullable: `first_person`/`third_person`/`mixed` — carried reasoning context for per‑scene POV attributions; never drives voice directly).
- **`TextBlock`** (`textBlock`): `text` (now a **cache** of the block's source bytes, not the source of truth), `generated_audio_path`, `state` (`BlockState`), `background_track_id` (nullable) / `background_track_volume` (default 50), and **`start_offset`/`end_offset`** (v6+, `long` UTF‑8 **byte** offsets `[start, end)` into the project's `BookSource` file). **`paragraph_starts`** (v17, nullable TEXT, `"0,57,190"`): where the chunk's paragraphs start, as UTF‑16 offsets in `text` (`util/ParagraphBreaks`); null when not known. Only the multi‑pass analysis reads it. Helper `getLineAudioPath(i)` derives the per‑line audio name.
- **`StoryCharacter`** (`storyCharacter`): `name`, `gender`, `voice`, `project_id`, **`age`** (v5+), and **`merged_into_id`** (v3+, nullable logical pointer; non‑null = tombstoned, merged into another character). Active‑roster queries filter `merged_into_id IS NULL`.
- **`CharacterAlias`** (`characterAlias`): `project_id`, `alias`, `canonical_character_id` — records surface‑form → canonical mappings produced by cast reconciliation, so later NER chunks attribute through the model's canonical name.
- **`CharacterLine`** (`characterLine`): `project_id` (FK→`AudiobookProject` CASCADE) + **`start_offset`/`end_offset`** (UTF‑8 **byte** span into `BookSource`, indexed on `(project_id, start_offset)`), `character_name`, `line`, `emotion` (nullable TTS performance direction; dialogue only, always null for Narrator lines), `mood` (nullable; one of `PerformanceTags.MOODS`) and `performance` (nullable; sanitized voice-acting markup of the line) — both dialogue only, null for Narrator lines. Container membership (which scene owns a line) is an overlap query, never a stored FK — the legacy `text_block_id`/`start_index` block anchoring was removed in v13.
- **`LineTranslation`** (`lineTranslation`, v12): `line_id` (FK→`CharacterLine` CASCADE), `lang` (ISO), `text`; unique `(line_id, lang)`. A presentation overlay over the original line — the CASCADE means idempotent line re‑persists drop stale translations automatically; several languages coexist per line.
- **`BookSource`** (`bookSource`): one row per project — `project_id`, `file_path` (absolute path to the **immutable** UTF‑8 source written to internal storage), `byte_length`, `encoding` (default `'UTF-8'`), `created_on`. Blocks and scenes index this file by byte offset (see [Repository Layer](repository-layer.md)).
- **`Scene`** (`scene`): `project_id`, `book_source_id`, `start_offset`/`end_offset` (byte span), `scene_uid`, `description`, `primary_atmosphere`/`secondary_atmosphere`, `valence`/`arousal` (`REAL`, the V‑A mood point), `intensity_level` (1‑4), `analysis_source` (`ON_DEVICE`/`LLM`/`MIXED`), `state` (default `'DETECTED'`), and **`pov_character_name`** (v12, nullable — canonical name of the scene's first‑person POV character; null = third‑person; the Narrator's voice redirects to this character's voice at synthesis time), and **`last_error`** (v15, nullable — why the scene's last premium job baked no page, in words, e.g. "ElevenLabs: out of credits"; set and cleared as a column by `SceneAudioOrchestrator` through `SceneDao.setLastError` (set by a premium failure, cleared when the scene's page is published; `SceneRepository.tileScenesSync`'s whole-row update carries back the value it read, a narrow race recorded in `future-edits.md`); `SceneDao.getProjectIdsWithErrors` lists the books the automatic path resumes when a provider's pause ends). Post‑persist, spans are normalized by the pure `util/SceneTiler.repair` pass so scenes **tile** `[0, byte_length)` (overlaps: later scene wins its start; gaps: the earlier scene's mood lingers forward).
- **`AmbienceAsset`** (`ambienceAsset`): `project_id` (nullable, see above), `effect_key`, `category` (`BED`/`ONESHOT`/`MUSIC`), `intensity_level`, `file_path`, `valence`/`arousal`, `source` (`BUNDLED`/`GENERATED`, default `BUNDLED`), `license`, `provenance` (CC0 URL or generation seed), `bundle_id` (default `core`), `semantic_key` (the cue vocabulary key). **Rows of the on‑device generator** (`SoundGenRepository`; no schema change, they reuse this table): `project_id` = the book, `source` `GENERATED`, `license` `SA3-Generated`, `bundle_id` `generated`, `effect_key` `gen:<role>:<semantic key>:<tier>` (role lower‑case `bed`/`oneshot`), `category` `BED`/`ONESHOT`, `intensity_level` = the intensity TIER 1–3 (not a pack level 1–4), `semantic_key` = the cue key, `file_path` = the absolute WAV under `filesDir/ambience_gen/<projectId>/`, `provenance` = `<GENERATOR_ID>|genre=<label>` (e.g. `sa3-sm-sfx-w8a8@30cb264/steps8/p4|genre=science fiction`), `valence`/`arousal` 0. Such a row is valid only while its `provenance` starts with the current `SoundGenKeys.GENERATOR_ID` (`SoundGenKeys.isCurrent`) and its file exists. Other writers store `GENERATED` rows too (`ElevenLabsSoundRepository`, with its own `license` `ElevenLabs-BYO`, `bundle_id` `elevenlabs` and `el:` keys), so the license + `gen:` prefix identify the generator's own rows, and `ElevenLabs-BYO` + `el:` the ElevenLabs ones.
- **`SceneLayer`** (`sceneLayer`): `scene_id`, `asset_id`, `role` (`BED`/`ONESHOT`/`MUSIC`), `volume` (default 15), `oneshot_frequency_per_min` (nullable — one‑shots only), `seed` (`long`, deterministic one‑shot scheduling), and **`timing_json`** (v16, nullable — the cue's `CueTiming` as JSON: absolute UTF‑8 byte spans of the sentences a one‑shot plays at (`at`) or a layered bed starts / stops at (`from` / `until`); null = untimed. Copied from the scene's `sound_cues_json` by the selection; read by the render, see the [audio pipeline](audio-pipeline.md)).

### `BlockState` lifecycle

```mermaid
flowchart LR
    NR["NOT_REQUESTED"] --> WR["WAITING_RESPONSE"]
    WR --> NRV["NOT_REVIEWED"]
    NRV --> REV["REVIEWED"]
    WR --> ERR["ERROR"]
```

`BlockState` = `{ NOT_REQUESTED, WAITING_RESPONSE, NOT_REVIEWED, REVIEWED, ERROR }`. A block starts `NOT_REQUESTED`; once NER is requested it is `WAITING_RESPONSE`; a parsed response leaves it `NOT_REVIEWED` until the user reviews it (`REVIEWED`); failures set `ERROR`. Persisted as a string via `Converters.blockStateToString`/`blockStateFromString`.

### Relation POJOs (`data/local/relations/`)

| POJO | Embeds | Relations |
|------|--------|-----------|
| `ProjectWithMetadata` | `AudiobookProject` | `AudiobookData`, `AppInfo` |
| `ProjectWithTextBlocks` | `AudiobookProject` | `List<TextBlock>`, `AudiobookData` |
| `TextBlockWithData` | `TextBlock` | *(none since v13 — lines are span-anchored; fetch via `CharacterLineDao.getLinesInRange`)* |
| `MetadataWithCharacters` | `AudiobookData` | `List<StoryCharacter>` (joined on `project_id`) |

`MetadataWithCharacters` exists specifically so that character queries also carry the language code (embedded `AudiobookData.book_language`), which downstream voice/TTS logic needs.

### DAOs (`data/local/dao/`)

- **`BaseDao<T>`** — generic `insert` (`OnConflictStrategy.REPLACE`, returns `long`/`long[]`), `update`, `delete`.
- **`ProjectDao extends BaseDao<AudiobookProject>`** — `getAllProjects`, `getProjectById`, `getProjectsByIds`, `getAllProjectsNewestToOldest`, `deleteAllProjects`.
- **`AppInfoDao` / `AudiobookDataDao` (extend `BaseDao`)** — fetch by `project_id`.
- **`ProjectWithMetadataDao`** — inserts (incl. `insertProjectWithMetadata`), reads `ProjectWithMetadata` by id/rowid, `getAllProjectWithMetadata` (LiveData) + `getAllProjectWithMetadataSync` (the clip-folder sweep reads every project), and targeted updates (`updateProjectNameById`, `updateProjectMetadataById`, `updateProjectLanguageById`, `updateNarrationPovByProjectId`).
- **`ProjectWithTextBlocksDao`** — `insertTextBlocks`, `getProjectWithTextBlocksById`, `getTextBlocksByProjectIdSync`, `setTextBlockOffsets(id, start, end)`, `setTextBlockStateById`, `setCharacterLines`, character CRUD, and the **cast‑reconciliation transactions**: `applyMergeTransaction(survivorId, loserId)` → `MergeUndoRecord`, `undoMergeTransaction(rec)`, `renameCharacterInProject(id, from, to)`, plus `getActiveCharactersForProjectSync(projectId)` (tombstone‑aware).
- **`TextBlockWithDataDao`** — `getTextBlocksWithDataByProjectId`, `getTextBlockWithDataByTextBlockId`, `getCharacterLinesByTextBlockId`, `getMetadataWithAllCharactersByProjectId` (→ `MetadataWithCharacters`), `getAllCharactersByProjectId` (filtered `merged_into_id IS NULL`), `updateCharacter`, `updateCharacterVoice`.
- **`CharacterAliasDao`** — `insertAlias` (`IGNORE`), `findAliasByName(projectId, alias)` (`COLLATE NOCASE`), `getAliasesForProject`.
- **`BookSourceDao extends BaseDao<BookSource>`** — **synchronous** `getByProjectId(int)` (returns the row, not `LiveData`; called off the main thread).
- **`SceneDao extends BaseDao<Scene>`** — `getScenesByProjectId` (LiveData) + `getScenesByProjectIdSync`, `insertSceneCharacterCrossRefs`, and the byte‑range **half‑open overlap** queries `deleteScenesInRange(projectId, start, end)` / `getScenesOverlapping(projectId, start, end)` (predicate `start_offset < :end AND end_offset > :start`) that make scene persistence idempotent. `countScenesUpTo(projectId, startOffset)` is a scene's 1‑based position in book order: the number its row shows in the scene list (used to name a scene on the sound‑generator card and in the notification). `setLastError(sceneId, error)` writes the `last_error` column alone (never a whole row) and `getProjectIdsWithErrors()` is `SELECT DISTINCT project_id … WHERE last_error IS NOT NULL`.
- **`AmbienceAssetDao extends BaseDao<AmbienceAsset>`** — `getBundled()` (`project_id IS NULL`), `findByEffectAndLevel(effect, level, projectId)`, `getForProject(projectId)` (a book's own rows: its generated sounds), `deleteById(id)` (one row; every `sceneLayer` pointing at it goes by CASCADE, in other scenes too), and the bundle queries `getOwnedBundledAssets()` (global rows of owned bundles: the pack catalog), `getBundledForBundle(bundleId)`, `deleteBundled(bundleId)`.
- **`SceneLayerDao extends BaseDao<SceneLayer>`** — `getLayersForScene(sceneId)`, `deleteLayersForScene(sceneId)` (idempotent re‑selection), and `replaceLayersForScene(sceneId, layers)` (delete + insert in one transaction; an empty list clears). Layers are derived data: every scene audio job replaces its scene's rows for the sound source in use.
- **`CharacterLineDao extends BaseDao<CharacterLine>`** (v12) — span‑anchored line access: `getLinesInRangeSync`/`getLinesInRange` (half‑open overlap predicate, ordered by `start_offset`) and `deleteLinesInRange` (idempotent re‑persist, mirroring `SceneDao`).
- **`LineTranslationDao extends BaseDao<LineTranslation>`** (v12) — `getForRangeSync(projectId, start, end, lang)` (JOIN `characterLine`, source order), `deleteForRange(…)` (subquery delete), `countForRangeSync(…)` (drives the derived "scene translated" status). Batch insert is `BaseDao.insert(List)` with REPLACE — idempotent via the unique `(line_id, lang)` index.
- **`ProjectProcessingStateDao extends BaseDao<ProjectProcessingState>`** — `getByProjectId`, `getGlossaryJson`, and the two writes, each ONE transaction of `insertIfAbsent` (a row of column defaults) + a column `UPDATE`: `saveCarryState` (open scene, genre, chunk cursor; the chunk driver, on the write executor) and `saveGlossary` (`translation_glossary_json`; the scene jobs, on job threads). The row has those two writers on different threads, so neither may store a whole entity: the inherited REPLACE `insert` would wipe the other writer's columns (`ProcessingStateRepositoryTest`).

Reads return `LiveData<…>` so observers update automatically; `…Sync` variants return plain values for callers already on a background thread; writes are issued on `databaseWriteExecutor`.

### Type converters

`Converters` (`data/repository/Converters.java`) provides `@TypeConverter`s for `Date ↔ Long` (timestamp) and `BlockState ↔ String`. The soundscape columns deliberately store enums‑as‑strings (`category`, `role`, `source`, scene `state`/`analysis_source`) as plain `TEXT` rather than via converters, so no new converter was needed. Note `Converters` physically lives in the `data.repository` package even though it is Room infrastructure.

## Conventions & patterns

- Expose reads as `LiveData`; perform writes on `databaseWriteExecutor`; provide a `…Sync` query when a repository already runs on a background thread (see [Repository Layer](repository-layer.md) and [Concurrency & Async Model](concurrency-and-async.md)).
- Column names are explicit `@ColumnInfo` snake_case; entity field names are camelCase.
- **New entity → register in `@Database`, bump `version`, and match each SQL `DEFAULT` with a `@ColumnInfo(defaultValue = …)`** so the exported schema validates. **Pre‑release stance (v12+):** no new `MIGRATION_x_y` is written — `fallbackToDestructiveMigration()` wipes dev installs by design; additive migrations become mandatory again at the first published release (the `2→11` chain stays `MigrationTest`‑guarded history).
- New non‑primitive column types require a `@TypeConverter` in `Converters`.
- Cross‑entity reads should use a relation POJO + a `@Transaction` DAO method; idempotent re‑analysis uses delete‑by‑range + re‑insert.

## Gotchas & tech debt

- **The migration chain starts at `2→3`**: there is no `MIGRATION_1_2`, so a genuine v1 install still hits `fallbackToDestructiveMigration()` and is wiped. Every version from 2 onward is bridged.
- **`databaseWriteExecutor` is a fixed pool of 8 threads**, not a single serialized writer — concurrent writes are possible; do not assume write ordering between independent submissions. Chain dependent writes inside the previous listener callback.
- **Per‑entity DAOs (`ProjectDao`, `AppInfoDao`, `AudiobookDataDao`) are still not exposed** by `AudiobookProjectDatabase` (`//TODO` at `:211`); they are unreachable through the DB instance today.
- **`MusicTrack` was deleted in v13** (superseded by the `AmbienceAsset`/`SceneLayer` soundscape model). `EditHistory` is defined but barely used and still imports `androidx.room.Fts4` without being an FTS entity.
- **`TextBlock.text` is now a cache, not the source of truth** — block/scene text is read from the immutable `BookSource` file by byte offset; the column is retained for legacy back‑fill and display fallbacks (see [Repository Layer](repository-layer.md)).
- `TextBlock.background_track_volume` defaults to **50** here, while the soundscape mix path uses per‑layer volumes — see [Audio Pipeline](audio-pipeline.md).

## Related docs

- [Repository Layer](repository-layer.md) — `AudiobookRepository`/`BookSourceRepository`/`SceneRepository` are the façades over these DAOs.
- [Concurrency & Async Model](concurrency-and-async.md) — the write executor + listener pattern.
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md) — how `Scene`/`SceneLayer`/`AmbienceAsset` are consumed.
- [System Overview & Pipeline](overview.md)
</content>
</invoke>
