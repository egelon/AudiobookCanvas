# Task 01 — BookSource entity + Room v6 migration

**Phase:** A (source-of-truth) · **Depends on:** none · **State:** Open

## Goal
Introduce the immutable-file backing store at the schema level: a new
`bookSource` table (one row per project) and two **byte-offset** columns on
`textBlock`. Bump Room to v6 with an additive migration. No behaviour change yet —
this is the foundation tasks 02–05 build on.

## Scope (do ONLY this)
- New entity `data/local/entities/BookSource.java`:
  - `int id` (`@PrimaryKey(autoGenerate=true)`, `@ColumnInfo("id")`, `@NonNull`)
  - `int project_id` (`@NonNull`) — `@ForeignKey` → `AudiobookProject(id)`,
    `onDelete = CASCADE`; add `@Index` on `project_id`.
  - `String file_path` (`@NonNull`), `long byte_length`, `String encoding`
    (default `"UTF-8"`), `Date created_on` (use existing `Converters` Date↔Long).
  - Constructor + getters/setters matching the entity style in
    `AudiobookData.java`.
- New DAO `data/local/dao/BookSourceDao.java` extends `BaseDao<BookSource>`:
  `getByProjectId(int projectId)` (return `BookSource`, not LiveData — sync read
  used off the write executor), plus inherited insert.
- `data/local/entities/TextBlock.java`: add `@ColumnInfo("start_offset") long
  startOffset` and `@ColumnInfo("end_offset") long endOffset` with
  getters/setters. Leave `text` as-is for now (still `@NonNull`).
- `AudiobookProjectDatabase.java`:
  - add `BookSource.class` to `@Database(entities={...})`
  - `version = 6`
  - expose `public abstract BookSourceDao bookSourceDao();`
  - add `MIGRATION_5_6` and append it to `.addMigrations(...)`.

## Migration SQL (`MIGRATION_5_6`)
```sql
CREATE TABLE IF NOT EXISTS bookSource (
  id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
  project_id INTEGER NOT NULL,
  file_path TEXT NOT NULL,
  byte_length INTEGER NOT NULL,
  encoding TEXT NOT NULL DEFAULT 'UTF-8',
  created_on INTEGER,
  FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_bookSource_project_id ON bookSource(project_id);
ALTER TABLE textBlock ADD COLUMN start_offset INTEGER NOT NULL DEFAULT 0;
ALTER TABLE textBlock ADD COLUMN end_offset INTEGER NOT NULL DEFAULT 0;
```
Match Room's expected schema EXACTLY (column order/types/defaults) or the
migration test / runtime `IllegalStateException` (schema mismatch) will fire.
Note Room represents `long` as `INTEGER`, `boolean` as `INTEGER`.

## RED (write tests first)
A real migration test needs Room schema export + `MigrationTestHelper` (see
handoff §3). Do this:
1. Turn on `exportSchema = true` and set `room.schemaLocation` in
   `app/build.gradle` (`javaCompileOptions { annotationProcessorOptions {
   arguments = ["room.schemaLocation": "$projectDir/schemas".toString()] } }`),
   add `androidTestImplementation "androidx.room:room-testing:<roomVersion>"`.
   **Log exactly what you changed** in handoff — later migration tasks reuse it.
2. Write `app/src/androidTest/java/.../MigrationTest.java`: build the DB at
   v5 with the helper, run `MIGRATION_5_6`, assert `bookSource` exists and
   `textBlock.start_offset`/`end_offset` exist. This is **instrumented-only** —
   write it, ensure it compiles; do not block on running it headlessly.

## GREEN
Implement the entity/DAO/columns/migration above until the **compile gate**
passes and the committed schema JSON for v6 is generated.

## REFACTOR
Keep `BookSource` field/getter naming consistent with `AudiobookData`.

## Done when
- Compile gate green; `schemas/.../6.json` generated.
- Migration test written (instrumented-only is acceptable).
- `index.md` row 01 → Closed; handoff log appended (note the build.gradle changes
  and that exportSchema is now ON).
