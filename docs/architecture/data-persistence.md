# Data Persistence (Room)

All durable state lives in a single Room (SQLite) database, `AudiobookProjectDatabase`. This document covers the database configuration, the eight entities and their foreign‑key graph, the `@Relation` POJOs used for joined reads, the per‑relation DAOs, the `BlockState` lifecycle, and the type converters.

## Responsibilities

- Define the schema: entities, columns, primary/foreign keys, indices.
- Provide DAOs for reads (as `LiveData`) and writes.
- Convert non‑primitive types (`Date`, `BlockState`) for SQLite storage.
- Own the background write thread pool used by the repository layer.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `AudiobookProjectDatabase` | `@Database` (v1), DAO accessors, write executor | `data/local/AudiobookProjectDatabase.java` |
| `AudiobookProject` | Root entity (one per project) | `data/local/entities/AudiobookProject.java` |
| `AudiobookData` | Per‑project metadata incl. language ISO | `data/local/entities/AudiobookData.java` |
| `AppInfo` | Per‑project app/device info | `data/local/entities/AppInfo.java` |
| `StoryCharacter` | A character + assigned voice | `data/local/entities/StoryCharacter.java` |
| `TextBlock` | A chunk of text + its generated audio + state | `data/local/entities/TextBlock.java` |
| `CharacterLine` | One attributed line within a block | `data/local/entities/CharacterLine.java` |
| `MusicTrack` | A background music track | `data/local/entities/MusicTrack.java` |
| `EditHistory` | Audit of line edits | `data/local/entities/EditHistory.java` |
| `BlockState` | Enum: block lifecycle | `data/local/entities/BlockState.java` |
| `Converters` | `@TypeConverter`s (Date, BlockState) | `data/repository/Converters.java` |
| Relation POJOs | Joined read shapes | `data/local/relations/*.java` |
| DAOs | Query/write interfaces | `data/local/dao/*.java` |

## How it works / data flow

### Database configuration

`AudiobookProjectDatabase` (`data/local/AudiobookProjectDatabase.java:31-66`):

- `@Database(entities = { AppInfo, AudiobookData, AudiobookProject, StoryCharacter, CharacterLine, EditHistory, MusicTrack, TextBlock }, version = 1, exportSchema = false)` — **8 entities**.
- `@TypeConverters({ Converters.class })`.
- DB file name: `"Audiobook_Projects"`, built with `.fallbackToDestructiveMigration()` — **any schema change wipes all data** (no migrations are written).
- A process‑wide singleton via `getInstance(Context)` (synchronized).
- `public static final ExecutorService databaseWriteExecutor = Executors.newFixedThreadPool(8)` — the shared background write pool used throughout the repository layer.
- Exposes only **three** DAO accessors: `projectWithMetadataDao()`, `projectWithTextBlocksDao()`, `textBlockWithDataDao()`.

### Entity graph

```mermaid
erDiagram
    AudiobookProject ||--o| AudiobookData : project_id
    AudiobookProject ||--o| AppInfo : project_id
    AudiobookProject ||--o{ StoryCharacter : project_id
    AudiobookProject ||--o{ TextBlock : project_id
    TextBlock ||--o{ CharacterLine : text_block_id
    MusicTrack |o--o{ TextBlock : background_track_id
    CharacterLine ||--o{ EditHistory : line_id
```

Foreign‑key behaviors (verified in the `@ForeignKey` annotations):

- `AudiobookData`, `AppInfo`, `StoryCharacter`, `TextBlock` → `AudiobookProject(id)` with `onDelete = CASCADE`.
- `CharacterLine` → `TextBlock(id)` `CASCADE`; `EditHistory` → `CharacterLine(id)` `CASCADE`.
- `TextBlock.background_track_id` → `MusicTrack(id)` with `onDelete = SET_NULL` (nullable `Integer`).
- `StoryCharacter` has a **unique index on `(name, project_id)`** — character names are unique per project.

### Notable entity fields

- **`AudiobookProject`** (`audiobookProject`): `id` (autoGen PK), `project_version`, `completed` (`Boolean`), `last_processed_block_id`, `name`, `input_file_path`, `output_XML_file_path`, `output_audiobook_path`, `created_on`/`last_modified` (`Date`).
- **`AudiobookData`** (`audiobookData`): `book_language` (`@NonNull`) holds the detected **ISO code** that drives the whole pipeline; plus `book_title`, `author`, `description`.
- **`TextBlock`** (`textBlock`): `text`, `generated_audio_path`, `state` (`BlockState`, defaults to `NOT_REQUESTED` in the constructor), `background_track_id` (nullable), `background_track_volume` (**defaults to 50** in the constructor). The `@Ignore`d `textLines` array is `text.split("\n")`; helper `getLineByIndex(i)` and `getLineAudioPath(i)` derive the per‑line WAV name `textBlock_<id>_Line_<i>.wav`.
- **`CharacterLine`** (`characterLine`): `text_block_id`, `start_index`, `character_name`, and `line` — **the line stores the actual speech/narration segment text**, not just an offset.
- **`StoryCharacter`** (`storyCharacter`): `name`, `gender`, `voice` (assigned TTS voice), `project_id`.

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
| `TextBlockWithData` | `TextBlock` | `List<CharacterLine>`, `MusicTrack` (via `background_track_id`) |
| `MetadataWithCharacters` | `AudiobookData` | `List<StoryCharacter>` (joined on `project_id`) |

`MetadataWithCharacters` exists specifically so that character queries also carry the language code (embedded `AudiobookData.book_language`), which downstream voice/TTS logic needs.

### DAOs (`data/local/dao/`)

- **`BaseDao<T>`** — generic `insert` (`OnConflictStrategy.REPLACE`, returns `long`/`long[]`), `update`, `delete`.
- **`ProjectDao extends BaseDao<AudiobookProject>`** — `getAllProjects`, `getProjectById`, `getProjectsByIds`, `getAllProjectsNewestToOldest` (`ORDER BY last_modified DESC`), `deleteAllProjects`.
- **`AppInfoDao` / `AudiobookDataDao`** — fetch by `project_id`.
- **`ProjectWithMetadataDao`** — inserts (incl. a multi‑arg `insertProjectWithMetadata`), reads `ProjectWithMetadata` by id/rowid, `getAllProjectWithMetadata` (`ORDER BY id DESC`), and targeted updates: `updateProjectNameById`, `updateProjectMetadataById`, `updateProjectLanguageById`.
- **`ProjectWithTextBlocksDao`** — `insertTextBlocks`, `getProjectWithTextBlocksById`, `setTextBlockStateById`, `setCharacterLines`, `insertCharacter(s)` (`OnConflictStrategy.IGNORE`), `getCharacterByName`.
- **`TextBlockWithDataDao`** — `getTextBlocksWithDataByProjectId`, `getTextBlockWithDataByTextBlockId`, `getCharacterLinesByTextBlockId`, `getMetadataWithAllCharactersByProjectId` (→ `MetadataWithCharacters`), `getAllCharactersByProjectId`, `updateCharacter` (by block + `start_index`), `updateCharacterVoice` (by name + project).

Reads return `LiveData<…>` so observers update automatically; writes are issued on `databaseWriteExecutor`.

### Type converters

`Converters` (`data/repository/Converters.java`) provides `@TypeConverter`s for `Date ↔ Long` (timestamp) and `BlockState ↔ String`. Note it physically lives in the `data.repository` package even though it is Room infrastructure.

## Conventions & patterns

- Expose reads as `LiveData`; perform writes on `databaseWriteExecutor` (see [Repository Layer](repository-layer.md) and [Concurrency & Async Model](concurrency-and-async.md)).
- Column names are explicit `@ColumnInfo` snake_case; entity field names are camelCase.
- New non‑primitive column types require a `@TypeConverter` in `Converters`.
- Cross‑entity reads should use a relation POJO + a `@Transaction` DAO method, not manual joins.

## Gotchas & tech debt

- **`fallbackToDestructiveMigration()` + `version = 1`**: any entity/schema change destroys the user's data on next launch. No migrations exist yet.
- **`databaseWriteExecutor` is a fixed pool of 8 threads**, not a single serialized writer — concurrent writes are possible; do not assume write ordering.
- **`ProjectDao`, `AppInfoDao`, `AudiobookDataDao` are not exposed** by `AudiobookProjectDatabase` (only the three relation DAOs are). A `//TODO: add the other DAOs here!` marks this; those three DAOs are effectively unreachable through the DB instance today.
- **`MusicTrack` and `EditHistory` import `androidx.room.Fts4` but are not FTS entities** — stray imports. `EditHistory` is defined but barely used.
- `TextBlock.getLineAudioPath(int)` uses `index <= textLines.length` (off‑by‑one in the bound check) — harmless today because it only builds a filename string, but logically wrong.
- `TextBlock.background_track_volume` defaults to **50** here, while the active background‑music mix uses a different volume in the audio path — see [Audio Pipeline](audio-pipeline.md).

## Related docs

- [Repository Layer](repository-layer.md) — `AudiobookRepository` is the façade over these DAOs.
- [Concurrency & Async Model](concurrency-and-async.md) — the write executor + listener pattern.
- [System Overview & Pipeline](overview.md)
