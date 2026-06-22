# 03 — Data Model (Room Entities)

The on-device SQLite schema is defined by Room entities in `data/local/entities/`. The database (`AudiobookProjectDatabase`) registers **8 entities** at `version = 1` with `exportSchema = false`.

> ⚠️ The database is built with `fallbackToDestructiveMigration()` and there are **no migrations**. Any change to an entity (column add/rename/type change) wipes the user's database on next launch. Bump `version` and add a `Migration` only if you need to preserve data.

## Entity-relationship summary

```
AudiobookProject (1) ──┬─< AudiobookData      (project_id, CASCADE)        [1:1 in practice]
                       ├─< AppInfo            (project_id, CASCADE)        [1:1 in practice]
                       ├─< StoryCharacter     (project_id, CASCADE)        [1:many]
                       └─< TextBlock          (project_id, CASCADE)        [1:many]
                                  │
TextBlock (1) ─────────────────────< CharacterLine   (text_block_id, CASCADE)   [1:many]
                                  └── background_track_id ─> MusicTrack (id, SET_NULL)  [many:1, nullable]
CharacterLine (1) ─────────────────< EditHistory     (line_id, CASCADE)         [1:many]
MusicTrack            (standalone, referenced by TextBlock.background_track_id)
```

Every entity `implements Serializable`, uses an `autoGenerate` integer `id` primary key, and uses `@ColumnInfo` snake_case column names that differ from the camelCase Java fields (keep this in mind when writing raw `@Query` SQL — **use the column names, not the field names**).

## Entities

### `AudiobookProject` — table `audiobookProject`
The aggregate root. One row per audiobook project.
- `id`, `project_version`, `completed` (Boolean), `last_processed_block_id` (resume pointer), `name`.
- `input_file_path`, `output_XML_file_path`, `output_audiobook_path` (file locations).
- `created_on`, `last_modified` (`Date`, stored via `Converters` as epoch millis).

### `AudiobookData` — table `audiobookData`
Per-project book metadata. FK `project_id` → `audiobookProject.id` (CASCADE).
- `book_title`, `author`, `book_language` (ISO locale code, e.g. `en_US`), `description`.
- `book_language` is the locale that drives dialogue-marker selection and TTS voice locale.

### `AppInfo` — table `appInfo`
Per-project capture of the environment that created it. FK `project_id` (CASCADE).
- `app_version`, `android_version`, `device_type`.

### `StoryCharacter` — table `storyCharacter`
A speaking character within a project. FK `project_id` (CASCADE).
- `name`, `gender` (`"male"`/`"female"`/`"unknown"`), `voice` (assigned voice id/name).
- **Unique index on `(name, project_id)`** — character names are unique per project. Inserts use `OnConflictStrategy.IGNORE` to dedupe (see [04](04-persistence-layer.md)). A synthetic `"Narrator"` character is always added.

### `TextBlock` — table `textBlock`
A chunk of the source text (≈ up to 2500 chars). Two FKs:
- `project_id` → `audiobookProject.id` (CASCADE).
- `background_track_id` → `musicTrack.id` (**SET_NULL** — nullable `Integer`).
- Other columns: `background_track_volume` (default 50), `generated_audio_path`, `text`, `state` (`BlockState` enum via converter).
- **`textLines` is `@Ignore`d** (not persisted): the constructor splits `text` on `\n` into a transient `String[]`. Helpers `getLineByIndex(i)` and `getLineAudioPath(i)` derive per-line audio filenames like `textBlock_{id}_Line_{i}.mp3`.

### `CharacterLine` — table `characterLine`
One narrated line within a text block (the output of speaker recognition). FK `text_block_id` (CASCADE).
- `start_index` (line position within the block), `character_name` (who speaks it), `line` (the text).
- `(text_block_id, start_index)` is the logical key used by `updateCharacter(...)` to reassign a speaker.

### `EditHistory` — table `editHistory`
Audit/undo trail for speaker reassignments on a line. FK `line_id` → `characterLine.id` (CASCADE).
- `start_index`, `character_name`. (Defined and wired into the schema; lightly used.)

### `MusicTrack` — table `musicTrack`
A reusable background-music asset, referenced by `TextBlock.background_track_id`.
- `primary_atmosphere`, `secondary_atmosphere` (tags), `music_path`.

## `BlockState` enum
`data/local/entities/BlockState.java` drives the per-block lifecycle and the colored telltales in `TextBlockAdapter`:

```
NOT_REQUESTED  → block created, speaker recognition not yet requested
WAITING_RESPONSE → GPT request in flight ("AI is thinking…")
NOT_REVIEWED   → characters returned, awaiting user review
REVIEWED       → user confirmed / audio generated ("Generated!")
ERROR          → GPT request failed (retryable)
```

## `Converters` (Room `@TypeConverter`s)
`data/repository/Converters.java`, registered on the database via `@TypeConverters`:
- `Date` ⇄ `Long` (epoch millis) — `fromTimestamp` / `dateToTimestamp`.
- `BlockState` ⇄ `String` — `blockStateToString` (`toString()`) / `blockStateFromString` (`valueOf()`).

See **[04-persistence-layer.md](04-persistence-layer.md)** for how these tables are queried (DAOs) and joined (relation POJOs).
