# Soundscape implementation — HANDOFF

**Every subagent reads THIS file + its single assigned task file, and nothing else.**
This file holds (1) the stable shared context you need, and (2) an append-only log
of what previous tasks learned. Read both top to bottom before coding.

> Full background (optional, not required): the design rationale lives in
> `docs/superpowers/plans/2026-06-29-scene-aware-soundscapes.md`. You should be
> able to complete your task from this handoff + your task file alone.

---

## 0. How to work (TDD: red → green → refactor)

1. **RED** — write the test(s) named in your task FIRST. Run them; confirm they
   **fail** for the right reason (missing/incorrect production code, not a typo
   or compile error in unrelated code).
2. **GREEN** — write the *minimum* production code to make the tests pass. Run
   the suite; confirm green.
3. **REFACTOR** — clean up names/dupes while keeping the suite green.
4. Do **not** expand scope beyond your task. If you discover adjacent work,
   record it in the log below as a follow-up — do not do it.
5. When done: update `index.md` (your task row → `Closed`) and append a log entry
   to this file (template at the bottom). If you had to stop early, set the row to
   `In development` and log exactly where you stopped.

When you START a task, set its `index.md` row to `In development` first.

---

## 1. Project facts (do not relearn these)

- **All source is Java 11** despite the Kotlin plugin. Package root:
  `com.nimbusbg.audiobookcanvas`. No Kotlin, no RxJava, **no coroutines.**
- **Async model:** repositories never block. They run on a repo-owned
  `ExecutorService` (or OkHttp's dispatcher) and return via a **listener
  interface**; ViewModels turn results into `LiveData` with `postValue`. Mirror
  this pattern; do not introduce coroutines. Listener interfaces live in
  `data/listeners/`.
- **Persistence:** Room (SQLite). DB class
  `data/local/AudiobookProjectDatabase.java`. **Currently `version = 5`** with an
  additive migration chain `MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5` in
  `.addMigrations(...)`, plus `.fallbackToDestructiveMigration()`. **All new
  migrations MUST be additive explicit `ALTER`/`CREATE` — never rely on the
  destructive fallback; existing user projects must survive.**
- Entities in `data/local/entities/`, DAOs in `data/local/dao/`, relation POJOs
  in `data/local/relations/`, type converters in
  `data/repository/Converters.java`. Column names are explicit snake_case
  `@ColumnInfo`; entity fields camelCase.
- **Coordinate decision (load-bearing for the whole effort):** the full book is
  an **immutable UTF-8 file**; chunks and scenes are **UTF-8 BYTE offsets** into
  it (never character offsets — a Cyrillic char is 2 bytes; this app supports
  Bulgarian + other non-ASCII). Always slice on byte boundaries and decode the
  range; never index a byte buffer as a String.

## 2. Build & test commands (PATH `java` is JDK 1.8 — too old; use AS's JDK 21)

Run from repo root in **Git Bash** (the `Bash` tool), not PowerShell:

```bash
# fast Java-only compile gate (~14s warm) — run after every change
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain
# unit tests + Room annotation processor
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain
# a single instrumented test (only if your task needs a device/emulator)
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests <ClassName>
```

## 3. Testing infrastructure — read this, it constrains your RED step

- Unit tests: `app/src/test/java/...` (JUnit). Existing pure-logic examples to
  copy the style of: `util/ChunkingPreferences` tests, `util/RetryBackoff` tests.
  **Prefer pure-JVM unit tests** — extract logic into a plain class with no
  Android/Room deps so it is unit-testable.
- **Android-dependent code** (Room DAOs, `Context`, `SharedPreferences`,
  `RandomAccessFile` is fine on JVM) generally needs **Robolectric** or an
  **instrumented** test. Robolectric is **not currently a dependency**. If your
  task's RED test needs Room/Context:
  1. First try to factor the logic into a pure class and unit-test that.
  2. If a real Room/migration test is unavoidable, add it under
     `app/src/androidTest/` using `androidx.room:room-testing`
     `MigrationTestHelper` (add the `androidTestImplementation` dep if missing,
     and the `exportSchema`/`room.schemaLocation` setup — log what you changed).
     Mark it clearly; CI may run it only on a device.
  3. Whatever you cannot execute headlessly, still WRITE the test, and at minimum
     make the **compile gate** pass; log that the test is instrumented-only.
- Room schema export: `exportSchema = false` today. Migration tests need exported
  schemas — if you turn on `exportSchema`, set `room.schemaLocation` in
  `app/build.gradle` and commit the JSON; **log this** so later tasks know.

## 4. Existing files you will likely touch / reference

| Concern | File |
|---|---|
| DB + migrations + version | `data/local/AudiobookProjectDatabase.java` (v5) |
| Block entity (offsets go here) | `data/local/entities/TextBlock.java` — has `text`(@NonNull), `generated_audio_path`, `background_track_id`(FK MusicTrack SET_NULL), `background_track_volume`(default 50), `state`; `getLineAudioPath(i)` → `textBlock_<id>_Line_<i>.mp3` |
| Per-project metadata (genre goes here) | `data/local/entities/AudiobookData.java` — `book_title`,`author`,`book_language`,`description` |
| Legacy music entity | `data/local/entities/MusicTrack.java` — `primary_atmosphere`,`secondary_atmosphere`,`music_path` (no project_id) — becomes legacy |
| Room façade | `data/repository/AudiobookRepository.java` — `insertTextBlocks(projID, ArrayList<String> chunks, listener)` derives audioPath `<projID>_textBlock_<i>.mp3` |
| Chunker | `data/repository/TextFileRepository.java` — `GetSanitisedChunks(...)`, reads upload as raw UTF-8 bytes |
| OpenAI client | `data/repository/GptApiRepository.java` — `getCompletion` (NER), `updateCast`, model `gpt-5.4`, reasoning model (uses `reasoning_effort`+`max_completion_tokens`) |
| NER strict schema | `data/network/CharacterLinesResponseSchema.java` (hardcoded JSON string) |
| Sequential driver | `viewmodels/ProcessTextFileViewModel.java` — `processChunk` chain: updateCast→applyCastUpdate→buildRosterForProject→getCompletion→persistNerResult; holds `block.getText()` |
| Audio mixer wrapper | `data/repository/AudioMixingRepository.java` — `stitchAudioFiles(...)` (SEQUENTIAL concat), `addBackgroundMusic(out, page, bg, volume, listener)` (PARALLEL, looping, per-input volume, `setStartTimeUs`) |
| Hardcoded bg-music call site (to remove) | `viewmodels/CharacterLinesViewModel.java` ~line 375: `addBackgroundMusic(..., R.raw.enchanted_duel ..., 20, ...)` |
| Prefs pattern to copy | `util/ChunkingPreferences.java` (+ `res/xml/root_preferences.xml`, `strings.xml`) |

## 5. Conventions to follow

- New entity → register in `AudiobookProjectDatabase` `@Database(entities={...})`
  AND bump `version` AND add the matching `MIGRATION_x_y` to `.addMigrations(...)`.
- New non-primitive column type → add a `@TypeConverter` in `Converters`.
- DAOs extend `BaseDao<T>` where useful (`insert`/`update`/`delete`).
- Cross-entity reads → a relation POJO + `@Transaction` DAO method.
- Keep each task's production code in the package implied by its layer
  (`data/local/entities`, `data/repository`, `util`, etc.).

---

## 6. APPEND-ONLY LOG (newest entries at the BOTTOM)

> Template — copy for each task you complete:
>
> ### Task NN — <title> — <Closed | In development>
> - **Outcome:** <what now exists / works>
> - **What worked:** …
> - **Problems & resolutions:** …
> - **Gotchas for later tasks:** …
> - **Follow-ups discovered (not done):** …
> - **Tests added:** <paths> — <unit | instrumented-only>; how to run.
> - **Build/test status at handoff:** <compile gate green? unit suite green?>

### Task 01 — BookSource entity + Room v6 migration — Closed
- **Outcome:** Room is now `version = 6` with `exportSchema = true`. New `bookSource`
  table (one row per project: `id`, `project_id` FK→`audiobookProject` CASCADE +
  `index_bookSource_project_id`, `file_path`, `byte_length`, `encoding` default
  `'UTF-8'`, `created_on` Date↔Long). `textBlock` gains byte-offset columns
  `start_offset`/`end_offset` (`INTEGER NOT NULL DEFAULT 0`). `MIGRATION_5_6` is
  additive (CREATE TABLE + CREATE INDEX + 2× ALTER) and appended to
  `.addMigrations(...)`. New `BookSourceDao extends BaseDao<BookSource>` with a
  **synchronous** `getByProjectId(int)` (returns `BookSource`, not LiveData) and is
  exposed via `bookSourceDao()`. Schema JSON generated at
  `app/schemas/com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase/6.json`.
- **What worked:** Followed the `roster_frozen` precedent exactly — matched each
  migration `DEFAULT` with a `@ColumnInfo(defaultValue=...)` on the entity so Room's
  exported schema (and runtime identity check) matches the migrated DB byte-for-byte.
  Verified the generated `6.json` `createSql` for both `bookSource` and `textBlock`
  matches the hand-written `MIGRATION_5_6` SQL (column order, types, NOT NULL,
  defaults, FK). Main compile gate and androidTest compile both BUILD SUCCESSFUL.
- **Problems & resolutions:**
  - `encoding` must be `@NonNull` (not a plain nullable `String`) so Room emits
    `notNull:true` to match `encoding TEXT NOT NULL DEFAULT 'UTF-8'`. A nullable
    String would have mismatched the migration → schema-validation failure.
  - `start_offset`/`end_offset` REQUIRE `@ColumnInfo(defaultValue = "0")` on the
    entity. Without it the entity column has no default but the ALTER adds `DEFAULT
    0`, and Room's `Column.equals` compares defaults (entity vs DB) → mismatch.
- **build.gradle CHANGES (later migration tasks reuse these — do NOT redo):**
  - `exportSchema = true` (was false) in `@Database`.
  - Added to `android.defaultConfig`:
    `javaCompileOptions { annotationProcessorOptions { arguments =
    ["room.schemaLocation": "$projectDir/schemas".toString()] } }`. Schemas now land
    in `app/schemas/<dbFqcn>/<version>.json` and should be committed (orchestrator
    commits). Future versions (v7, v8 in tasks 07/11) will auto-export their JSON.
  - Added `androidTestImplementation "androidx.room:room-testing:$room_version"`
    (room_version = 2.5.1). Robolectric/`androidx.test:core` were ALREADY present as
    `testImplementation` (handoff §3 said Robolectric isn't a dep — it actually IS,
    `org.robolectric:robolectric:4.11.1` at build.gradle line ~78).
- **Gotchas for later tasks:**
  - **No `5.json` exists** (exportSchema was off for v5). The migration test uses
    `MigrationTestHelper.createDatabase(TEST_DB, 5)`, which loads `5.json` at RUNTIME
    — so the v5→v6 test cannot actually run until a `5.json` is provided (hand-author
    it from the v5 entity defs, or create the v5 DB via raw SQL in the test). It
    COMPILES fine; it's instrumented-only and was not run headlessly. From v6 onward
    every version auto-exports, so v6→v7 etc. won't have this gap.
  - `MigrationTestHelper` 4-arg constructor used:
    `(Instrumentation, Class, List<AutoMigrationSpec>, FrameworkSQLiteOpenHelperFactory)`
    — compiles & resolves against room-testing 2.5.1.
  - **PRE-EXISTING BUILD BREAKAGE (not task 01):** three untracked drawables
    `app/src/main/res/drawable/chip_role_{background,protagonist,villain}.xml`
    reference colors `role_*_background` that are defined NOWHERE, so a clean
    `:app:processDebugResources` (and therefore the compile gate) FAILS with AAPT
    "resource color/... not found". These came in with the working tree (untracked,
    Indigo design-system WIP). I could not touch them (out of scope). To validate my
    work I temporarily replaced the three broken color refs with a literal `#00000000`,
    ran the build, then restored the exact original content — those files are left
    UNCHANGED. **Until the missing `role_*_background` colors are defined, the compile
    gate will not pass on a clean tree.** Whoever owns the design-system task must add
    those colors.
- **Follow-ups discovered (not done):** (1) Define the missing `role_background_background`,
  `role_protagonist_background`, `role_villain_background` colors (design-system task,
  not soundscape). (2) Provide a `5.json` (or rewrite the migration test to build v5
  via raw SQL) so the migration test can actually execute on a device.
- **Tests added:** `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/local/MigrationTest.java`
  — **instrumented-only** (needs device/emulator + a `5.json`). Run with
  `JAVA_HOME=... ./gradlew :app:connectedDebugAndroidTest --tests
  com.nimbusbg.audiobookcanvas.data.local.MigrationTest`. It COMPILES
  (`:app:compileDebugAndroidTestJavaWithJavac` BUILD SUCCESSFUL) but was not run
  headlessly. No pure-JVM unit test (the change is schema-only Room/Context code).
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` and
  `:app:compileDebugAndroidTestJavaWithJavac` both BUILD SUCCESSFUL **once the
  pre-existing broken `chip_role_*` drawables are unblocked** (see gotcha). `6.json`
  generated and verified. Migration test compiled; not executed (instrumented-only,
  also needs `5.json`).

### Task 02 — readSpan byte-range reader — Closed
- **Outcome:** New `data/repository/BookSourceRepository.java` with a pure static
  `String readSpan(File file, long startByte, long endByte) throws IOException`.
  Opens with `RandomAccessFile("r")` (try-with-resources), `seek(startByte)`,
  `readFully(new byte[endByte-startByte])`, decodes the whole range via
  `new String(buffer, StandardCharsets.UTF_8)`. Bounds are validated by a private
  `checkBounds` helper: throws `IllegalArgumentException` unless
  `0 <= start <= end <= file.length()`. Only the synchronous pure core exists (no
  `Context`, no listener/executor surface yet — deferred to task 04/05 per the task
  spec).
- **What worked:** Pure-JVM JUnit per handoff §3 (no Robolectric needed). Computed
  fixture offsets from `getBytes(UTF_8).length` inside the test rather than
  hardcoding, so the test documents the byte facts itself. Compile gate + unit test
  both BUILD SUCCESSFUL.
- **Problems & resolutions:** None. RED confirmed via "cannot find symbol" before
  the production class existed; GREEN on first implementation.
- **Gotchas for later tasks:**
  - The PRE-EXISTING `chip_role_*` drawable break logged by Task 01 is now RESOLVED
    on this working tree: `app/src/main/res/values/colors.xml` defines
    `role_protagonist_background` (#331FA463), `role_villain_background` (#33E0413E),
    `role_background_background` (#338A8CA6). The compile gate and `testDebugUnitTest`
    now pass cleanly with NO workaround. (Unit tests do depend on resource
    processing, so this matters for every pure-JUnit task going forward.)
  - `readSpan` declares `throws IOException` (checked). Callers (the future instance
    wrapper / ViewModels in task 04/05) must handle/wrap it. Bounds violations are
    UNCHECKED `IllegalArgumentException`, deliberately distinct from I/O failures.
  - `endByte` is EXCLUSIVE; `[start, end)`. `count = (int)(end - start)` — spans are
    assumed to fit in an int (a single book chunk, not the whole multi-GB file), fine
    for this app's chunk sizes.
- **Byte-length facts for the fixture (reuse in task 03):** content
  `"Hello, Иван! 🔥 fin"` encodes to: `"Hello, "` = 7 bytes (ASCII), `"Иван"` = 8
  bytes (4 Cyrillic chars × 2), `"! "` = 2 bytes, `"🔥"` = 4 bytes (one 4-byte
  astral codepoint), `" fin"` = 4 bytes. Offsets used: Cyrillic word = `[7, 15)`,
  emoji = `[17, 21)`, total file length = 25 bytes.
- **Follow-ups discovered (not done):** Instance wrapper resolving
  `BookSource.file_path` for a projectId + the listener/executor async surface
  (explicitly deferred to task 04/05 by the task spec).
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/BookSourceRepositoryTest.java`
  — **pure JVM unit** (6 tests: full-file round-trip, Cyrillic-word span, emoji span,
  and three bounds-violation throws). Run with
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.data.repository.BookSourceRepositoryTest --console=plain`.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (the new class) BUILD SUCCESSFUL (all 6 green). No
  build.gradle changes. No source touched outside task 02 scope (+ index.md, handoff.md).

### Task 03 — Chunker emits byte offsets — Closed
- **Outcome:** New pure helper `util/ChunkOffsets.java` with one static method
  `List<long[]> byteSpans(List<String> chunks)`. It accumulates a running UTF-8
  byte cursor over each chunk's `getBytes(StandardCharsets.UTF_8).length`, emitting
  one `[startByte, endByte)` `long[2]` per chunk (end EXCLUSIVE, consistent with
  Task 02's `readSpan`). When the supplied chunks are a partition of the source
  (their concatenation == the source), the spans are contiguous/gap-free, cover
  `[0, totalBytes)`, reconstruct the source byte-for-byte, and always land on whole-
  character boundaries (a chunk string is a whole number of chars, so no boundary
  can split a multibyte sequence). Empty chunks are tolerated as zero-length spans
  without breaking contiguity.
- **What worked:** Pure-JVM JUnit per handoff §3 — no Context, no Room, no
  Robolectric. RED first (`cannot find symbol ChunkOffsets`), then minimal GREEN.
  The "UTF-8 of a concatenation == concatenation of the encodings" identity (called
  out in the task) is what makes cumulative byte lengths give exact boundaries.
- **Design decision — why a `util/` helper, not a new method on TextFileRepository:**
  The task's REFACTOR step demands the offset math be "a static helper independent of
  `Context`/file IO so it stays unit-testable." `TextFileRepository.GetSanitisedChunks`
  is async (executor + `FileOperationListener`) AND needs `Context`
  (`ChunkingPreferences.getChunkSizeTokens(appContext)`), so it is not pure-unit-
  testable. I therefore put the new contract (offsets) in `util/ChunkOffsets` next to
  the other pure-logic utils (`RetryBackoff`, `ChunkingPreferences`). I deliberately
  did NOT wire `TextFileRepository`/`GetSanitisedChunks` to call it yet — emitting +
  persisting offsets on the real chunking path is Task 04's job (DB insert) and Task
  05's (ViewModel wiring). The pure math is ready for them to call.
- **Chunking paths covered:** BOTH strategies are exercised by the test fixtures —
  English-style (`dialogueStartChar != dialogueEndChar`, quote-delimited speech) and
  Bulgarian-style (`dialogueStartChar == dialogueEndChar`, em-dash speech). The offset
  accumulation is path-agnostic (it only sees the resulting chunk strings), so both
  fixtures share one code path; they differ only in how the source was partitioned and
  both include ASCII + Cyrillic + an emoji + multiple paragraphs, with multibyte chars
  placed adjacent to chunk boundaries.
- **CAUTION for Task 04/05 (load-bearing):** `ChunkOffsets.byteSpans` is only correct
  when its input chunks form a PARTITION of the immutable source. The current
  `GetSanitisedChunks`/`processText` pipeline does NOT produce a partition — it CLEANS
  text (`cleanText` collapses `\s+`→" ", trims, re-joins segments with `\n`,
  drops empties), so the cleaned chunk strings do NOT concatenate back to the uploaded
  file. So you CANNOT just feed today's cleaned chunks into `byteSpans` and expect the
  offsets to index the uploaded file. Task 04 must reconcile this: either (a) define
  the canonical immutable source written by `writeSource` to BE the concatenation of
  the chunk strings the chunker emits (so offsets index that written file), or (b)
  track byte offsets of each kept segment within the ORIGINAL bytes during
  `processText` instead of accumulating cleaned-string lengths. Decide this in Task 04
  before back-filling. The dead chunkers (`chunkFileData`/`sanitiseChunk`) were avoided
  per the task note; only `GetSanitisedChunks`/`processText` are live.
- **Follow-ups discovered (not done):** Wire the live chunker to emit offsets and
  resolve the clean-vs-partition mismatch above (Task 04). No build.gradle changes
  needed for this task.
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/util/ChunkOffsetsTest.java`
  — **pure JVM unit** (6 tests: reconstruction, contiguity, char-boundary safety ×
  English + Bulgarian fixtures). Run with
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.util.ChunkOffsetsTest --console=plain`.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (new class all 6 green, no
  regressions). No build.gradle changes. No source touched outside task 03 scope
  (+ index.md, handoff.md). The `chip_role_*` break logged by Task 01 remains resolved
  (Task 02 gotcha) — compile gate and unit tests pass cleanly with no workaround.

### Task 04 — writeSource + insert offsets + legacy back-fill — Closed
- **Outcome:** `BookSourceRepository` now has the full surface:
  - **Pure static core (unit-testable):** `concatSource(List<String>)` (byte-exact
    no-separator join, the canonical source string), `writeSourceFile(File, String)`
    (writes UTF-8, no BOM, returns `byte_length`), plus the pre-existing
    `readSpan(File, long, long)`.
  - **Async/DB instance surface** (constructed with `Application`, runs on
    `databaseWriteExecutor`): `writeSource(int projectId, String fullText,
    InsertedItemListener)` → writes the per-project file + inserts a `BookSource`
    row, reports the new row id (or -1); `readSpan(int projectId, long, long)`
    instance wrapper resolving the file via `BookSourceDao.getByProjectId`;
    `backfillLegacyProject(int projectId, InsertedItemListener)`; and
    `sourceFileFor(int projectId)`.
  - `AudiobookRepository.insertTextBlocks(...)` now sets each `TextBlock`'s
    `start_offset`/`end_offset` from `ChunkOffsets.byteSpans(textChunks)` (audio path
    derivation unchanged). **Signature unchanged.**
  - `ProjectWithTextBlocksDao` gained two methods: `getTextBlocksByProjectIdSync(int)`
    (ascending-id `List<TextBlock>`, for off-main-thread back-fill) and
    `setTextBlockOffsets(int id, long startOffset, long endOffset)`.
- **DECISION implemented (per task's "DECISION — read first"):** the canonical
  `BookSource` file IS `concatSource(chunks)` (the cleaned chunk strings joined with
  NO separator), NOT the raw upload. Offsets come from `ChunkOffsets.byteSpans` over
  those same strings, so `readSpan(start,end)` returns exactly a block's stored `text`.
  Back-fill applies the identical rule to existing blocks (ascending id order).
- **FILE NAMING / LOCATION (Task 05 depends on this):** one source file per project at
  **`<context.getFilesDir()>/book_<projectId>.txt`** (app INTERNAL storage, not the
  external `getExternalFilesDir` that `MediaStorageRepository` uses for audio). Written
  ONCE by `writeSource`/`backfillLegacyProject`, never mutated. `BookSource.file_path`
  stores the absolute path; `readSpan` reads it back from the row.
- **BACK-FILL TRIGGER POINT (Task 05 must wire this):** `backfillLegacyProject` is
  idempotent and self-guarding — it first checks `bookSourceDao.getByProjectId` and
  no-ops (returning the existing id) if a source already exists. Intended trigger:
  call it lazily when a pre-v6 project is opened / when text is first needed via
  `readSpan` and no `BookSource` exists (e.g. from `ProcessTextFileViewModel`/
  `TextChunkingViewModel` init, Task 05). I did NOT wire any ViewModel call site
  (that is Task 05's scope) — only the repository method exists.
- **NEW-IMPORT trigger:** for fresh imports Task 05 should call
  `writeSource(projectId, concatSource(chunks), ...)` and then
  `insertTextBlocks(projectId, chunks, ...)` so the file and the per-block offsets
  share the same partition. `insertTextBlocks` already stamps offsets on its own; it
  does NOT write the file — keep the two calls paired.
- **readSpan signature note:** task text said `readSpan(int bookSourceId, ...)` but the
  only DAO accessor is `getByProjectId`, so the instance wrapper is keyed by
  **projectId** (`readSpan(int projectId, long, long)`). Blocks store offsets into
  their own project's single source, so per-project lookup is the natural key.
- **What worked:** Kept all IO + offset MATH in pure static helpers and unit-tested
  the round-trip headlessly (handoff §3). RED confirmed via "cannot find symbol
  writeSourceFile/concatSource"; minimal GREEN.
- **Problems & resolutions:** None. No schema/version bump was needed — the two new
  DAO methods are queries against EXISTING columns (`start_offset`/`end_offset` added
  in Task 01's v6) so no `7.json` and no migration here. Room annotation processor
  accepts the new `@Query` methods (full `testDebugUnitTest` BUILD SUCCESSFUL).
- **Gotchas for later tasks:**
  - `databaseWriteExecutor` is an 8-thread pool: do NOT call `insertTextBlocks` and
    `writeSource` and expect ordering between them across submissions. `backfillLegacyProject`
    does its read-check → write-file → insert-row → update-offsets as ONE runnable, so it
    is self-consistent. If Task 05 needs the source row visible before reading spans,
    chain the next step inside the `InsertedItemListener` callback (don't fire-and-forget).
  - `BookSourceRepository.readSpan(int, long, long)` throws `IOException` if no
    `BookSource` row exists for the project — call back-fill first for legacy projects.
  - The static `writeSourceFile` OVERWRITES; only ever call it once per project (the
    instance methods guard new files but do not delete-protect — respect immutability).
- **Follow-ups discovered (not done):** (1) Task 05: wire the new-import pair
  (`writeSource`+`insertTextBlocks`) and the lazy `backfillLegacyProject` trigger into
  the ViewModels, and route text reads through `readSpan`. (2) Optional: a synchronous
  `writeSourceSync` if Task 05 wants to write+insert+chunk-insert atomically in one
  executor runnable rather than via listener chaining.
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/BackfillOffsetsTest.java`
  — **pure JVM unit** (4 tests: back-fill spans reconstruct each block incl. Cyrillic+emoji;
  writeSource writes exact UTF-8 bytes; concatSource joins without separators; empty
  blocks tolerated). Run with `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew
  :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.data.repository.BackfillOffsetsTest --console=plain`.
  DB-touching parts (`BookSourceDao.insert`/`getByProjectId`,
  `getTextBlocksByProjectIdSync`, `setTextBlockOffsets`) are instrumented-only and were
  NOT separately tested here — covered by the compile gate + Room AP; deferred a smoke
  instrumented test.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (new class all 4 green, no
  regressions). No build.gradle changes. No source touched outside task 04 scope
  (`BookSourceRepository`, `AudiobookRepository.insertTextBlocks`,
  `ProjectWithTextBlocksDao`, the new test) + index.md, handoff.md.

### Task 05 — Wire ViewModels to spans — Closed  (closes Phase A)
- **Outcome:** The running app no longer relies on the copied `TextBlock.text`
  column as the source of truth — block text + `prev` context for NER now come
  from the immutable per-project source file via `readSpan(offsets)`. The cutover
  is wired at exactly TWO live ViewModels (the import producer and the processing
  consumer) plus a back-fill guard for legacy projects. `TextBlock.text` is kept
  as a cache/legacy column (still populated by `insertTextBlocks`, still used by
  the back-fill reconstruction).
- **New pure helper:** `util/SpanResolver.java` — `static long[] prevSpanFor(
  List<TextBlock> blocks, int i)` returns `{blocks[i-1].startOffset,
  blocks[i-1].endOffset}` for `i>0`, else `{0,0}` (empty span = old `prev=""`).
  Null/out-of-range inputs return `{0,0}` defensively. This is the extracted
  non-trivial decision (prev-span resolution); the "needs back-fill?" decision was
  NOT re-extracted because Task 04's `backfillLegacyProject` is already idempotent
  and self-guarding (it checks `getByProjectId` and no-ops if a source exists).
- **CALL SITES CHANGED (the Phase A integration record):**
  1. **Import — `TextChunkingViewModel`** (constructor + `OnLanguageResponse`'s
     nested `FileOperationListener.OnFileChunked`): added a `BookSourceRepository`
     field; on chunking complete it now calls
     `bookSourceRepository.writeSource(projID, BookSourceRepository.concatSource(chunks), ...)`
     FIRST, and inserts the blocks (`databaseRepository.insertTextBlocks`) INSIDE
     that `writeSource` callback. This guarantees the `BookSource` row + file exist
     before the user can navigate to the processing screen (areTextBlocksInserted,
     which drives navigation, is now only set after both succeed). `insertTextBlocks`
     stamps offsets over the SAME `chunks` partition (Task 04), so they index the
     written `concatSource` file exactly.
  2. **Processing — `ProcessTextFileViewModel.processChunk`**: replaced
     `block.getText()` (NER input, 2 sites: `updateCast` + `getCompletion`) and the
     in-memory `prev = blocks.get(i-1).getText()` with two `readSpan` reads at the
     top of `processChunk`: `blockText = readSpan(projectId, block.start, block.end)`
     and `prev = readSpan(projectId, SpanResolver.prevSpanFor(blocks,i))`. On
     `IOException` it routes to `failChunk(...)` (treated as a chunk failure → retry/
     halt, consistent with other failures). Added a `BookSourceRepository` field.
  3. **BACK-FILL TRIGGER POINT:** new private `ensureSourceThenProcess(blocks,
     startIndex)` in `ProcessTextFileViewModel` calls
     `bookSourceRepository.backfillLegacyProject(projectId, cb)` and only runs
     `processChunk(blocks, startIndex)` inside the callback. BOTH processing entry
     points — `startProcessing()` AND `retryErrorTextBlocks()` — were changed to call
     `ensureSourceThenProcess(...)` instead of `processChunk(...)` directly. So every
     processing run (first run, resume, retry) first ensures a source exists.
- **THREADING (load-bearing):** `processChunk` now does synchronous file I/O
  (`readSpan`) at its top, so it MUST run off the main thread. After this change it
  always does: (a) first call comes from `backfillLegacyProject`'s callback (DB
  write executor), (b) recursion from `onChunkPersisted` runs inside
  `persistNerResult`'s `InsertedMultipleItemsListener` (DB executor), (c) retry from
  `backoffExecutor.schedule`. No call path reaches `processChunk` on the main
  thread anymore. (Previously `startProcessing`/`retry` called it directly on the
  main thread — that's why the back-fill wrapper doubles as the thread hop.)
- **Behaviour equivalence:** for a fresh import the source file == `concatSource(
  chunks)` and offsets == `byteSpans(chunks)` (Task 04), so `readSpan(block.start,
  block.end)` == old `block.getText()` byte-for-byte, and `prev` == old previous-
  block text. NER input + `prev` semantics are unchanged. For legacy (pre-v6)
  projects, back-fill reconstructs the identical bytes from the cached `text`
  before the first read, so they keep working.
- **What I did NOT touch (scope):**
  - **Preview (`TextChunkingFragment`):** the task lists "preview reads spans for
    display", but the fragment does NOT render chunk text — it only observes the
    `TextBlock` list to know when to navigate to processing. There is no on-screen
    chunk text to re-source, so no preview change was needed/made.
  - **Dead code:** `ProcessTextFileViewModel.insertTextBlocks/getTextChunks/
    setTextChunks/chunkInputFile` have NO callers (the live import path is
    `TextChunkingViewModel`). Left untouched (out of scope; not deleting).
- **Gotchas for later tasks:**
  - `TextBlock.text` is now a CACHE, not the source of truth. Read block/scene text
    via `BookSourceRepository.readSpan(projectId, start, end)` off the main thread.
    `readSpan(int,...)` throws `IOException` if no `BookSource` row exists — call
    `backfillLegacyProject` first (it's idempotent) when opening an arbitrary
    project.
  - `databaseWriteExecutor` is an 8-thread pool: in the import path I CHAIN
    `insertTextBlocks` inside the `writeSource` callback (not two fire-and-forget
    submissions) precisely so the source row is guaranteed before blocks/navigation.
    Keep that pairing if you touch the import flow.
- **Follow-ups discovered (not done):** (1) Remove the dead
  `ProcessTextFileViewModel.insertTextBlocks/getTextChunks/setTextChunks/
  chunkInputFile` cluster. (2) If a future screen wants to DISPLAY block text, add
  an async `readSpan`-backed accessor rather than reviving `getText()` in adapters
  (avoid main-thread I/O).
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SpanResolverTest.java`
  — **pure JVM unit** (5 tests: i==0 empty span, i==1→block[0] span, i==2→block[1]
  span, empty-span zero length, null/out-of-range guard). Run with
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest
  --tests com.nimbusbg.audiobookcanvas.util.SpanResolverTest --console=plain`.
  The ViewModel wiring itself is NOT unit-tested (per task: no faked LiveData/OkHttp)
  — gated by the compile gate + manual reasoning above.
- **End-to-end verification:** NOT run on a device (headless environment, no
  emulator). Verified by: compile gate green, full unit suite green, and the
  byte-equivalence argument above (fresh-import `readSpan` == old `getText()`).
  **NEEDS DEVICE VERIFICATION** of one fresh import→process run (confirm NER output
  still produced) and one legacy-project resume (confirm back-fill populates the
  source and processing proceeds).
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD
  SUCCESSFUL; `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (SpanResolver
  5/5 green, no regressions). No build.gradle changes. Source touched:
  `viewmodels/TextChunkingViewModel`, `viewmodels/ProcessTextFileViewModel`,
  new `util/SpanResolver` (+ its test) + index.md, handoff.md. **Phase A complete.**

### Task 06 — MoodVocabulary util — Closed  (opens Phase B)
- **Outcome:** New pure helper `util/MoodVocabulary.java` (no Android imports,
  fully unit-testable). Public API:
  - `Set<String> families()` — stable insertion-ordered family names.
  - `double[] anchorOf(String family)` — defensive-copy `{valence, arousal}`
    anchor, or `null` for an unknown family (reverse lookup for selection task 13).
  - `String nearestFamily(double v, double a)` — Euclidean-nearest anchor (linear
    scan, squared distance — no `sqrt` needed for ordering).
  - `String[] atmospherePair(double v, double a)` — `[primary, secondary]` =
    nearest + 2nd-nearest DISTINCT family (feeds `primary`/`secondary` atmosphere
    columns).
  - `int levelCount()` — discrete intensity-level count, returns 4.
  - `int intensityLevel(double arousal)` — bucket arousal → `1..levelCount()`;
    out-of-range arousal clamped to `[0,1]`.
- **FINAL FAMILY LIST + V-A ANCHORS (verbatim — tasks 08, 09, 10, 13 depend on
  these EXACT names & values; valence first, arousal second):**

  | family    | valence | arousal |
  |-----------|---------|---------|
  | `calm`    |  +0.6   |  0.15   |
  | `tender`  |  +0.7   |  0.35   |
  | `wonder`  |  +0.5   |  0.60   |
  | `triumph` |  +0.7   |  0.85   |
  | `tension` |  −0.4   |  0.60   |
  | `dread`   |  −0.7   |  0.50   |
  | `fear`    |  −0.6   |  0.90   |
  | `grief`   |  −0.7   |  0.20   |
  | `mundane` |   0.0   |  0.30   |
  | `action`  |  −0.1   |  0.95   |

  10 families total. Insertion order above == `families()` iteration order.
- **AROUSAL → INTENSITY BUCKET THRESHOLDS (verbatim; `levelCount()==4`):**
  `[0, 0.25) → 1`, `[0.25, 0.5) → 2`, `[0.5, 0.75) → 3`, `[0.75, 1.0] → 4`.
  Implementation: `level = floor(clamp(arousal,0,1) * 4) + 1`, capped at 4 (so the
  upper boundary `arousal == 1.0` lands in bucket 4, and lower bucket boundaries
  `0.25/0.5/0.75` open the NEXT bucket). Verified: `0.1→1, 0.4→2, 0.6→3, 0.95→4`;
  boundaries `0.0→1, 0.25→2, 0.5→3, 0.75→4, 1.0→4`.
- **What worked:** Pure-JVM JUnit per handoff §3 (no Robolectric). RED confirmed
  via compile failure ("cannot find symbol MoodVocabulary"); minimal GREEN with a
  `LinkedHashMap` anchor table + linear scan. Used the anchor set suggested verbatim
  in the task background, unchanged.
- **Problems & resolutions:** None. Sanity-checked the task's RED case 2: point
  `(v=-0.5, a=0.9)` → nearest is `fear` (anchor `(-0.6,0.9)`, dist 0.1), within the
  negative-high set and not `calm`/`tender`; `atmospherePair` there returns
  `[fear, action]` (distinct).
- **Gotchas for later tasks:**
  - `nearestFamily`/`atmospherePair` use SQUARED Euclidean distance over the raw
    `(valence, arousal)` numbers — valence spans `[-1,1]` (range 2) while arousal
    spans `[0,1]` (range 1), so the axes are NOT normalized; a 0.1 valence
    difference weighs the same as a 0.1 arousal difference. If task 13 wants
    setting/intensity-weighted matching, it must layer that on top, not assume an
    isotropic normalized metric here.
  - `families()` returns the LIVE unmodifiable keyset (read-only view); don't try
    to mutate it. `anchorOf` returns a fresh array each call (safe to mutate).
  - Ties in nearest-distance resolve to the FIRST family in insertion order
    (strict `<` comparison keeps the earlier entry).
- **Follow-ups discovered (not done):** None. Anchors/thresholds are intentionally
  named constants in one file for easy tuning if downstream calibration needs it.
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/util/MoodVocabularyTest.java`
  — **pure JVM unit** (8 tests: exact-anchor self-map for all 10 families,
  negative-high quadrant → threat family, atmospherePair distinct+primary==nearest,
  intensity bucketing, intensity boundaries, levelCount==4, anchorOf round-trip,
  anchorOf unknown→null). Run with `JAVA_HOME='/f/Programs/Android Studio/jbr'
  ./gradlew :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.util.MoodVocabularyTest --console=plain`.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD
  SUCCESSFUL; `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (MoodVocabulary
  8/8 green, no regressions). No build.gradle changes. Source touched: new
  `util/MoodVocabulary` (+ its test) + index.md, handoff.md.

### Task 07 — Scene tables + Room v7 — Closed
- **Outcome:** Room is now `version = 7`. Two new entities registered in
  `@Database` and a new `MIGRATION_6_7` (additive: 2× CREATE TABLE + 4× CREATE INDEX
  + 2× ALTER) appended to `.addMigrations(...)`. New surface:
  - `data/local/entities/Scene.java` — table `scene`: `id` (PK auto), `project_id`
    (FK→`audiobookProject(id)` CASCADE, `index_scene_project_id`), `book_source_id`
    (FK→`bookSource(id)` CASCADE, `index_scene_book_source_id`), `start_offset`/
    `end_offset` (`INTEGER NOT NULL`, byte offsets, **no default** — primitive `long`),
    `scene_uid`/`description`/`primary_atmosphere`/`secondary_atmosphere`/
    `analysis_source` (nullable `TEXT`), `valence`/`arousal`
    (`REAL NOT NULL DEFAULT 0`), `intensity_level` (`INTEGER NOT NULL DEFAULT 1`),
    `state` (`TEXT NOT NULL DEFAULT 'DETECTED'`, `@NonNull`, field init `"DETECTED"`).
  - `data/local/entities/SceneCharacterCrossRef.java` — composite PK
    `(scene_id, character_id)` via `@Entity(primaryKeys=...)` (no `@PrimaryKey` on
    fields), FKs to `scene(id)` and `storyCharacter(id)` CASCADE, index on each column.
  - `data/local/dao/SceneDao.java extends BaseDao<Scene>`:
    `getScenesByProjectId(int)` (LiveData) + `getScenesByProjectIdSync(int)` (List),
    `deleteScenesInRange(projectId,start,end)` and `getScenesOverlapping(...)` — both
    use the half-open overlap predicate `start_offset < :end AND end_offset > :start`.
    Exposed via `sceneDao()`.
  - `data/local/entities/AudiobookData.java` gained `@ColumnInfo("genre") String genre`
    and `@ColumnInfo("musical_world") String musicalWorld` (nullable TEXT, +getters/
    setters). They are set via setters (not added to the existing constructor).
- **PK / column-name confirmations (for the FKs):** `storyCharacter` PK column is
  **`id`** (`@PrimaryKey int id`, `@ColumnInfo("id")`); `audiobookProject` PK is `id`;
  `bookSource` PK is `id`. All three FKs reference `id`. `storyCharacter` also already
  has its own `index_storyCharacter_*` indices (unrelated to this task).
- **V7 SCHEMA EXPORTED & VERIFIED:** `app/schemas/.../7.json` auto-generated by the
  Room AP (exportSchema was turned on in Task 01 — no build.gradle change needed). I
  diffed the generated `createSql` for `scene` and `sceneCharacterCrossRef` against the
  hand-written `MIGRATION_6_7` SQL: **identical** column order, types, NOT NULL,
  defaults (`DEFAULT 0`, `DEFAULT 1`, `DEFAULT 'DETECTED'`), composite PK, both FKs
  (`ON DELETE CASCADE`), and all four index `createSql`s. `audiobookData` now exports
  cols `[id, project_id, book_title, author, book_language, description, genre,
  musical_world]`.
- **What worked:** Followed Task 01's precedent exactly — every migration `DEFAULT`
  matched by a `@ColumnInfo(defaultValue=...)` on the entity so the runtime identity
  check / TableInfo comparison passes. `long`/`int` primitives with no SQL default
  (`start_offset`/`end_offset`) get NO `defaultValue` (and Room emits none) — match.
- **Problems & resolutions:** None. RED step: the v6→v7 `MigrationTest` method
  references `AudiobookProjectDatabase.MIGRATION_6_7` (didn't compile before the prod
  code existed); GREEN after adding the migration. Pre-existing AAPT `chip_role_*`
  break stays RESOLVED (Task 02 gotcha) — compile gate + unit suite pass cleanly.
- **Gotchas for later tasks:**
  - Task 08 (`persistScenes`): the idempotent delete-then-insert maps directly onto
    `SceneDao.deleteScenesInRange` + `BaseDao.insert(List)`. Overlap is HALF-OPEN
    (`start < end AND end > start`), consistent with `readSpan`/`ChunkOffsets` `[start,end)`.
  - `Scene.state` defaults to `"DETECTED"` (field init + DB default). Set `"MIXED"` per
    task 10 when LLM + on-device disagree.
  - `SceneCharacterCrossRef` is just the join row — a relation POJO (`@Relation` /
    `@Junction`) for "scene with its characters" was NOT added (no task needs it yet).
  - Task 11 will be v7→v8; it can reuse this `MigrationTest` harness with a v7→v8 step
    (a `6.json` AND `7.json` now both exist, so v6→v7 can actually run on a device,
    unlike the v5→v6 step which still lacks `5.json` per Task 01).
- **Follow-ups discovered (not done):** (1) `genre`/`musical_world` have no UI/write
  path yet (populated by later analysis tasks). (2) No `SceneWithCharacters` relation
  POJO yet — add when a screen needs the character roster per scene.
- **Tests added:** extended
  `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/local/MigrationTest.java`
  with `migrate6To7_addsSceneTablesAndAudiobookDataColumns` — **instrumented-only**
  (needs device/emulator; validates against `7.json` via `runMigrationsAndValidate`,
  asserts `scene`/`sceneCharacterCrossRef` tables, scene mood/offset columns, crossref
  composite-key columns, and `audiobookData.genre`/`musical_world`). COMPILES
  (`:app:compileDebugAndroidTestJavaWithJavac` BUILD SUCCESSFUL); not run headlessly.
  No pure-JVM unit test (schema-only Room change).
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` and
  `:app:compileDebugAndroidTestJavaWithJavac` both BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (no regressions). `7.json`
  generated and verified against `MIGRATION_6_7`. No build.gradle changes. Source
  touched: new `entities/Scene`, `entities/SceneCharacterCrossRef`, `dao/SceneDao`;
  edited `entities/AudiobookData`, `local/AudiobookProjectDatabase`; extended
  androidTest `MigrationTest`; + index.md, handoff.md.

### Task 08 — SceneRepository.persistScenes (idempotent) — Closed
- **Outcome:** New `data/network/SceneDraft.java` (plain holder) + new
  `data/repository/SceneRepository.java`. Scenes can now be persisted idempotently
  from analyzer output. No schema/version bump (uses the v7 `scene` /
  `sceneCharacterCrossRef` tables + DAO from Task 07). `SceneDao` gained one method:
  `insertSceneCharacterCrossRefs(List<SceneCharacterCrossRef>)` (`@Insert REPLACE`).
- **SceneDraft shape (what analyzers 09/10 MUST emit — and ONLY this):** immutable
  holder with `long startOffset`, `long endOffset` (UTF-8 BYTE offsets, end
  EXCLUSIVE `[start,end)`, same convention as `readSpan`/`ChunkOffsets`/`Scene`),
  `double valence`, `double arousal`, plus OPTIONAL `String description`,
  `List<String> participantNames`, `List<Integer> participantIds`. Three
  constructors: `(start,end,v,a)`, `(…,description)`, and the full 7-arg. **Analyzers
  emit V-A only** — they do NOT supply atmosphere families or intensity (see derive
  rule below), so the free on-device (09) and LLM (10) analyzers stay consistent.
- **persistScenes signature:** `persistScenes(int projectId, int bookSourceId,
  List<SceneDraft> drafts, String analysisSource, InsertedMultipleItemsListener
  listener)`. Reuses the existing `InsertedMultipleItemsListener` (returns
  `List<Long>` = the inserted scene row ids). Runs as ONE runnable on
  `databaseWriteExecutor`. Empty/null `drafts` → no delete, no insert, callback with
  an empty list.
- **IDEMPOTENCY rule (delete-then-insert):** compute the covered window
  `[min(draft.start), max(draft.end))` across all drafts, call
  `SceneDao.deleteScenesInRange(projectId, minStart, maxEnd)` FIRST, then insert the
  fresh scenes. Overlap predicate is the half-open one baked into the DAO
  (`start_offset < :end AND end_offset > :start`). So re-running analysis over the
  SAME window converges to the same rows — no dupes. **Caller contract:** the drafts
  passed in one call must be the full set for the window you intend to replace; a
  partial re-run only clears the window its own drafts span (Task spec gotcha).
- **DERIVE-AT-PERSIST rule (load-bearing for 09/10/13):** `primary_atmosphere` +
  `secondary_atmosphere` come from `MoodVocabulary.atmospherePair(valence, arousal)`
  (`[0]`=primary nearest family, `[1]`=secondary 2nd-nearest distinct) and
  `intensity_level` from `MoodVocabulary.intensityLevel(arousal)` (buckets 1..4) —
  both computed HERE in `SceneRepository`, NOT supplied by analyzers. `valence`,
  `arousal`, `description`, `analysisSource` are copied straight from the draft;
  `state` keeps its `"DETECTED"` default.
- **scene_uid SANITIZATION RULE (exact — pure `SceneRepository.buildSceneUid(int id,
  String primary, String secondary)`):** assemble `"scene_" + id + "_" + primary +
  "_" + secondary` (null family → `""`), then `.toLowerCase(Locale.ROOT)` and
  `.replaceAll("[^a-z0-9]+", "_")` — i.e. lowercase + collapse every RUN of
  non-alphanumeric (ASCII) chars to a SINGLE underscore. The deliberate `_`
  separators survive (run of one). Examples: `buildSceneUid(7,"Epic Combat","High
  Tension")` → `"scene_7_epic_combat_high_tension"`; `buildSceneUid(1,"a--b","c!@d")`
  → `"scene_1_a_b_c_d"`; `buildSceneUid(3,"calm","tender")` → `"scene_3_calm_tender"`
  (already-clean unchanged). The uid is stamped AFTER insert (needs the autogen id):
  insert with null uid → read back the `(int)` row id → `setSceneUid(...)` →
  `sceneDao.update(scene)`.
- **Participants → crossrefs:** `participantIds` are used directly; `participantNames`
  are resolved via `ProjectWithTextBlocksDao.getCharacterByNameAndProject(projectId,
  name.trim())` (unknown names skipped). Character ids are de-duplicated within a
  scene so the composite PK `(scene_id, character_id)` never collides. Crossref
  insert uses `OnConflictStrategy.REPLACE` so a re-run is a no-op on identical pairs.
- **What worked:** `buildSceneUid` + the atmosphere/intensity derivation are PURE
  (`buildSceneUid` is a static method; derivation just delegates to the pure
  `MoodVocabulary`), so the decision logic is unit-tested headlessly. RED confirmed
  via "cannot find symbol SceneRepository"; minimal GREEN.
- **Problems & resolutions:** None. The crossref table had no DAO (Task 07 added only
  `SceneDao` for `Scene`), so I added `insertSceneCharacterCrossRefs` to `SceneDao`
  rather than create a new DAO file — within task 08 scope (persist needs it).
- **Gotchas for later tasks:**
  - `persistScenes` clears ONLY the `[min,max]` window the supplied drafts span. If a
    future caller wants to wipe a whole project's scenes, pass drafts covering it or
    call `deleteScenesInRange(projectId, 0, Long.MAX_VALUE)` separately.
  - Atmosphere families written to `primary_atmosphere`/`secondary_atmosphere` are the
    EXACT `MoodVocabulary` family names (`calm`,`tender`,`wonder`,`triumph`,`tension`,
    `dread`,`fear`,`grief`,`mundane`,`action`) — Task 13 (layer selection) can key
    off these strings or re-derive from V-A; both are stored.
  - `intensity_level` is 1..4 (`MoodVocabulary.levelCount()==4`).
- **Follow-ups discovered (not done):** (1) No ViewModel wires `persistScenes` yet —
  the analyzers (09/10) will call it. (2) No `SceneWithCharacters` relation POJO yet
  (still none needed). (3) Name→id participant resolution does an exact
  case-insensitive lookup only (no alias/fuzzy) — fine for analyzer-emitted canonical
  names; revisit if analyzers emit surface forms.
- **Tests added:**
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SceneUidTest.java`
    — **pure JVM unit** (4 tests: exact example, run-collapse, already-clean unchanged,
    mixed-case). Run with `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew
    :app:testDebugUnitTest --tests
    com.nimbusbg.audiobookcanvas.data.repository.SceneUidTest --console=plain`. GREEN.
  - `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/SceneRepositoryIdempotencyTest.java`
    — **instrumented-only** (needs device/emulator). Inserts parent project +
    bookSource rows (FKs), persists the same 3 drafts twice, asserts the scene count
    stays 3 (no dupes) and that each `scene_uid` is set/lowercase/`scene_<id>_`-prefixed
    with derived atmospheres + intensity in 1..4; tears down via project CASCADE delete.
    COMPILES (`:app:compileDebugAndroidTestJavaWithJavac` BUILD SUCCESSFUL); NOT run
    headlessly. Run with `JAVA_HOME=... ./gradlew :app:connectedDebugAndroidTest
    --tests com.nimbusbg.audiobookcanvas.data.repository.SceneRepositoryIdempotencyTest`.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` and
  `:app:compileDebugAndroidTestJavaWithJavac` both BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (SceneUidTest 4/4 green, no
  regressions). No build.gradle changes. Source touched: new `network/SceneDraft`,
  new `repository/SceneRepository`, edited `dao/SceneDao`; new unit + androidTest;
  + index.md, handoff.md.

### Task 09 — OnDeviceSceneAnalyzer (free, offline) — Closed
- **Outcome:** New pure analyzer `data/analysis/OnDeviceSceneAnalyzer.java` (NO
  Android / Context / network / IO — fully unit-testable). Turns raw book text into
  ordered, non-overlapping `SceneDraft`s with **V-A only** (atmosphere family +
  intensity stay derived at persist time by `SceneRepository`, per Task 08's
  contract). `description` carries the segment's dominant setting `effectKey` as a
  HINT (or `null` if no setting word appears). It does NOT yet call
  `SceneRepository.persistScenes` and is NOT wired into any ViewModel (production
  wiring — loading the asset dictionary via `Context` + persisting — is a thin
  wrapper, deferred; out of task-09 scope).
- **Public API:**
  - `OnDeviceSceneAnalyzer(Map<String,List<String>> settingDict)` — production
    ctor; uses `defaultLexicon()` + the default tuning constants.
  - `OnDeviceSceneAnalyzer(settingDict, lexicon, windowTokens, overlap, emaAlpha,
    vaThreshold)` — full ctor, everything injectable (tests pass a small window so a
    couple of short paragraphs exercise segmentation without 400-token fixtures).
  - `List<SceneDraft> analyze(String source)` — the pipeline.
  - `static List<SceneDraft> analyzeText(String source, Map<String,List<String>>
    dict)` — pure convenience entry (default lexicon + default tuning), as the task
    spec named.
  - `static Map<String,List<String>> defaultSettingDictionary()` and
    `static Map<String,Double> defaultLexicon()` — bundled pure-data defaults
    (production may instead load an asset JSON; the ctor takes the map either way).
- **TUNING DEFAULTS (the recorded ones):** `DEFAULT_WINDOW_TOKENS = 400`,
  `DEFAULT_OVERLAP = 0.15` (15%, so `step = round(window*(1-overlap))`),
  `DEFAULT_EMA_ALPHA = 0.4`, `DEFAULT_VA_THRESHOLD = 0.35` (Euclidean V-A drift from
  the **segment anchor**, NOT window-to-window, so gradual drift accumulates until it
  crosses). Arousal model weights (sum to 1.0 → arousal stays in [0,1]):
  charged-word density 0.50, exclamation-per-sentence 0.25, ALL-CAPS ratio 0.15,
  short-sentence cadence 0.10; `CHARGED_THRESHOLD = 0.5` (|lexicon score| at/above
  which a word counts as charged); `REF_SENTENCE_WORDS = 25` (sentences shorter than
  this ramp arousal up). Valence = mean lexicon score of matched words, clamped to
  [-1,1] (no matches → 0.0 neutral).
- **LEXICON SOURCE:** a compact, hand-curated **AFINN-style** word→score table
  (scores normalized to **[-1,1]**), shipped inline as `defaultLexicon()`.
  **Deliberately NOT NRC** (licensing, per the task). ~110 entries across +0.3..+0.8
  (love/joy/happy/laughed/calm/warm…) and -0.3..-0.8 (kill/terror/blood/fear/
  battle/grief…); matched by **EXACT lowercased token** (a few inflections —
  laughed/screamed/killed/wounded — listed explicitly) to avoid stem false positives
  like winter→win.
- **SHIPPED SETTING DICTIONARY (`defaultSettingDictionary()`, insertion order =
  tie-break order):** `fireplace:[fire,hearth,campfire,flame,ember]`,
  `rain:[rain,storm,thunder,downpour,drizzle]`,
  `tavern:[tavern,inn,ale,alehouse,mead,tankard]`,
  `forest:[forest,woods,trees,birds,grove,leaves]`,
  `combat:[sword,battle,clash,blade,blood,spear,shield]`,
  `ocean:[sea,waves,ship,harbor,tide,shore]`, `wind:[wind,gale,blizzard,breeze]`,
  `city:[street,market,crowd,bell,carriage]`. Setting stems are matched by
  **`startsWith`** (so `rain`→`rainy`, `fire`→`fireplace`) — intentionally different
  from the lexicon's exact match. Dominant effect = max hit-count, strict `>` so ties
  keep the earlier dictionary entry; `null` when no stem hits.
- **BYTE-OFFSET / BOUNDARY correctness (the load-bearing part):** tokenization walks
  the string by code point, tracking a UTF-8 byte cursor (`utf8Len(cp)` = 1/2/3/4),
  so each token records both char spans (for `substring`) and **byte** spans. Cut
  positions are snapped to candidate **safe boundaries** = the byte offset
  immediately AFTER each `\n` (so `bytes[offset-1]=='\n'`); a `\n\n` run flags a
  PARAGRAPH boundary. `snapToBoundary` prefers the nearest paragraph boundary and
  falls back to nearest single-line boundary ONLY when the doc has zero paragraph
  breaks; ties → the earlier (floor) boundary for determinism; no newline at all →
  the cut is dropped (text stays one scene). Segments are built from
  `{0, snapped-cuts…, byteLen}` → ordered, contiguous, non-overlapping, covering
  `[0, byteLen]`. Per-segment V-A = mean of member windows' smoothed V-A (window
  membership by anchor byteStart ∈ segment), with a direct range-recompute fallback
  if a segment has no window anchor.
- **What worked:** Pure-JVM JUnit per handoff §3 (no Robolectric). RED confirmed via
  "cannot find symbol OnDeviceSceneAnalyzer"; minimal GREEN passed first run (6/6).
  Reused the same UTF-8 byte-cursor idea as `ChunkOffsets` (Task 03).
- **Problems & resolutions:** None. Sized the test fixtures (two ~16-word paragraphs
  split by `\n\n`, small window=12) so the rain→tavern setting change forces a single
  paragraph-snapped cut → exactly two segments with dominant `rain` then `tavern`.
- **Gotchas for later tasks (10/13):**
  - Analyzer emits `description` = dominant setting `effectKey` (a HINT). Task 10's
    LLM analyzer emits its own `SceneDraft`s; Task 13 selection can use the setting
    hint when present but must tolerate `null`.
  - Segmentation is intentionally coarse/low-accuracy (task says acceptable). The
    safe-boundary snap + EMA smoothing are what keep beds from being jarring — do not
    "tighten" the threshold expecting precise scene cuts.
  - The lexicon/dictionary are INJECTABLE; the inline defaults are a fallback. If a
    bundled asset JSON is added (Task 12-ish), feed it through the ctor — keep the
    pure core untouched.
- **Follow-ups discovered (not done):** (1) Thin `Context` wrapper that loads the
  setting dictionary (and optionally a richer lexicon) from a bundled asset and calls
  `SceneRepository.persistScenes(...)` with `analysisSource="on-device"`. (2) No
  per-language lexicon/dictionary yet (English only; structure already keyed for it).
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/OnDeviceSceneAnalyzerTest.java`
  — **pure JVM unit** (6 tests: rain/tavern dominant-setting-per-segment; upbeat
  valence>0; violent arousal > calm arousal; every boundary on `\n`/doc-end; drafts
  ordered+contiguous+cover `[0,byteLen]`; determinism). Run with
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest
  --tests com.nimbusbg.audiobookcanvas.data.analysis.OnDeviceSceneAnalyzerTest
  --console=plain`. All 6 GREEN.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (analyzer 6/6 green, no
  regressions). No build.gradle changes. Source touched: new
  `data/analysis/OnDeviceSceneAnalyzer` (+ its test) + index.md, handoff.md.

### Task 10 — LlmSceneAnalyzer (BYO-key) — Closed  (closes Phase B)
- **Outcome:** The per-chunk NER call now ALSO returns scenes. New pure analyzer
  `data/analysis/LlmSceneAnalyzer.java` (NO Android/Room/IO) parses them, maps
  within-chunk line ranges to ABSOLUTE byte offsets, and carries an open scene across
  chunk boundaries so a scene spanning chunks becomes ONE `Scene`. Wired into the live
  processing pipeline; scenes persist idempotently via `SceneRepository.persistScenes`
  (Task 08) with `analysisSource = "llm"`.
- **SCHEMA — NEW class, did NOT extend the existing one:** added
  `data/network/SceneAwareNerResponseSchema.java` (a sibling of
  `CharacterLinesResponseSchema`, same hardcoded-JSON style) = the full NER schema
  (`characterLines` + `characters`) PLUS a top-level `scenes` array. Kept
  `strict:true`, `additionalProperties:false`, ALL properties required (incl. `scenes`
  at top level and every scene field). `GptApiRepository.createCompletionRequestBody`
  now uses this schema and appends a `sceneAnalysisPrompt` block to the system prompt.
  I chose a NEW class (not a flag on the old one) because the old schema is still
  referenced by `CharacterLinesResponseSchema` consumers/tests and a separate class is
  the cleanest diff; the existing `GptCompletion` Gson POJO simply IGNORES the extra
  `scenes` field, so NER parsing is unchanged.
- **Scene object shape (what the model emits, ALL required):** `start_line`(integer),
  `end_line`(integer), `valence`(number), `arousal`(number), `primary`(string),
  `secondary`(string), `description`(string), `participants`(array of string),
  `continues_open`(bool), `open_at_end`(bool). The analyzer parses V-A +
  description + participants + the two flags; `primary`/`secondary` are parsed but
  IGNORED (atmosphere families + intensity stay DERIVED at persist time from V-A by
  `SceneRepository`/`MoodVocabulary`, per Task 08 — analyzers emit V-A only, exactly
  like the on-device analyzer). `SceneDraft`s are built with
  `participantNames = participants`, `participantIds = null`.
- **LINE CONVENTION (pinned in tests + the prompt) — `end_line` is INCLUSIVE:**
  line indices are 0-based WITHIN the chunk (one per `[Input]` line; `[Preceding
  context]` lines are NOT counted — the prompt says so explicitly). A scene
  `[start_line, end_line]` covers from the first byte of `start_line` up to AND
  INCLUDING the `'\n'` that terminates `end_line`; its byte end equals the start byte
  of `end_line + 1`. For the chunk's LAST line, `byteOffsetOfLine(size)` returns the
  chunk's exclusive end (NO phantom trailing newline). This keeps consecutive scene
  spans contiguous/gap-free and matches the half-open `[start,end)` convention of
  `readSpan`/`ChunkOffsets`/`Scene`. Pure API:
  `byteOffsetOfLine(chunkStartOffset, lines, i)` (cumulative UTF-8, `'\n'` separator
  after every line except the last) and `sceneByteSpan(chunkStart, lines, startInc,
  endInc)` → `byteOffsetOfLine(start)..byteOffsetOfLine(end+1)`. Absolute offset =
  chunk `start_offset` + within-chunk byte offset. `parseChunkScenes` defensively
  CLAMPS stray line indices into `[0, lines.size()-1]` and keeps `start <= end` so a
  bad model index can never produce an out-of-bounds byte span.
- **CARRY-FORWARD MERGE RULE (pure `carryForward(OpenScene incoming, List<ParsedScene>)`
  → `CarryResult{toPersist, openScene}`):** if the chunk has scenes AND its FIRST
  scene has `continues_open=true` AND an `incoming` open scene exists, the first
  scene is EXTENDED backward to `incoming.startOffset` → ONE merged
  `SceneDraft[incoming.start, firstScene.end]` with V-A AVERAGED (arithmetic mean of
  the two) and descriptions merged (non-empty joined with a space, deduped); it is
  NOT emitted as two scenes. If `incoming` exists but the first scene does NOT
  continue it, the open scene is simply DROPPED here (it was already persisted as its
  own row in its own chunk → stays a distinct scene). If the LAST scene has
  `open_at_end=true`, that (possibly-merged) draft becomes the new carried `OpenScene`;
  otherwise nothing carries. An EMPTY/absent chunk keeps carrying `incoming`
  unchanged. `OpenScene` holder = `{sceneId(-1, unused by the pure logic),
  startOffset, endOffset, description, valence, arousal}`.
- **IDEMPOTENCY + the merge interplay (load-bearing):** when chunk N+1's first scene
  continues chunk N's open scene, the merged draft spans `[chunkN.openStart,
  chunkN+1.firstEnd]`, so its window starts BEFORE chunk N+1. `persistScenes` deletes
  every scene OVERLAPPING the drafts' `[min(start), max(end))` window FIRST, which
  removes the partial open-scene row chunk N persisted, then inserts the merged scene.
  So re-running converges and the cross-boundary scene ends up as a single row. No
  `sceneId`-based DB extend is needed (the idempotent delete-then-insert handles it).
- **WIRING (thin glue, compile-gate only — NOT unit-tested):**
  `ProcessTextFileViewModel` gained a `SceneRepository` field, an `int bookSourceId`
  (captured from `ensureSourceThenProcess`'s `backfillLegacyProject` callback —
  returns the existing/just-created BookSource id for fresh OR legacy projects), and a
  `LlmSceneAnalyzer.OpenScene openScene` field. New private
  `persistChunkScenes(block, blockText, nerContent)` is called from the NER
  `persistNerResult` `onInsert` (i.e. on the DB write executor, AFTER NER persists):
  it splits `blockText` by `"\n"` (limit -1) into the chunk's lines, parses scenes
  from the SAME `nerContent` string, runs `carryForward`, persists via
  `persistScenes(projectId, bookSourceId, drafts, "llm", null)`, and ADVANCES
  `openScene = result.openScene` ONLY on this success path. Scene analysis is wrapped
  in try/catch and is best-effort: a failure is logged and NEVER fails the chunk's NER
  flow. `openScene` is reset to `null` at the top of `startProcessing` (a fresh run
  restarts carry-forward).
- **CARRY-FORWARD SURVIVES A CHUNK RETRY:** `openScene` is advanced only in
  `persistChunkScenes` (chunk success). A failed chunk routes through
  `failChunk → backoffExecutor → processChunk(same i)` WITHOUT touching `openScene`,
  so the retry re-uses the same incoming open scene. Idempotent `persistScenes` makes
  a re-persist of the same window a no-op (delete-then-insert converges).
- **What worked:** Pure-JVM JUnit per handoff §3 (no Robolectric). RED confirmed via
  "cannot find symbol LlmSceneAnalyzer" (38 compile errors across the 3 test files);
  minimal GREEN passed first run (8/8). Reused the UTF-8 byte-length idea from
  `ChunkOffsets`/`readSpan`.
- **Problems & resolutions:** None. Verified the example offsets by hand (Cyrillic
  "Иван каза." = 18 bytes) and pinned the inclusive `end_line` + contiguity in
  `LineToByteOffsetTest`.
- **Gotchas for later tasks (13+):**
  - Scenes from this analyzer carry `analysis_source = "llm"`; the on-device analyzer
    (task 09) would write `"ondevice"`. A project could in principle have both — Task
    13 selection should pick a source (or the persist windows will overwrite each other
    where they overlap, since `persistScenes` deletes by offset range regardless of
    source). No de-dup across sources is implemented here.
  - `participantNames` resolve to crossrefs via the project roster at persist time
    (Task 08 `resolveCrossRefs`); the LLM is instructed to use the SAME canonical names
    as `characterLines`, so they should match roster entries. Unknown names are skipped.
  - `bookSourceId` is captured per processing run; if it is still `-1` (back-fill
    returned -1, e.g. a project with no blocks) scenes are silently NOT persisted.
  - The on-device analyzer (task 09) is still NOT wired to any ViewModel — only the LLM
    path persists scenes today. A settings toggle to choose analyzer (free vs BYO-key)
    is a future task.
- **Follow-ups discovered (not done):** (1) Wire the free `OnDeviceSceneAnalyzer`
  (task 09) + a free/BYO-key analyzer-selection setting. (2) No instrumented test for
  the cross-boundary merge against a real Room DB (the carry-forward + idempotency are
  unit-tested purely; the DB interplay is reasoned about, not executed headlessly).
  (3) The merged-scene description join is naive ("a b"); a smarter summary could be
  better. (4) Cross-`analysis_source` scene de-dup (see gotcha).
- **Tests added (all pure JVM unit, in
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/`):**
  - `LineToByteOffsetTest` (3) — cumulative byte offset incl. Cyrillic; inclusive
    `end_line` span; consecutive-scene contiguity.
  - `SceneParseTest` (2) — sample `scenes` JSON → drafts with correct absolute offsets,
    V-A, description, participants, flags; missing/empty `scenes` → empty list.
  - `CarryForwardTest` (3) — cross-boundary merge → one scene `[chunk1.start,
    chunk2.firstEnd]` with averaged V-A; non-continuing first scene stays distinct;
    empty chunk keeps carrying the open scene.
  Run with `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest
  --tests "com.nimbusbg.audiobookcanvas.data.analysis.LineToByteOffsetTest" --tests
  "com.nimbusbg.audiobookcanvas.data.analysis.SceneParseTest" --tests
  "com.nimbusbg.audiobookcanvas.data.analysis.CarryForwardTest" --console=plain`.
  All 8 GREEN.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (LlmSceneAnalyzer 8/8 green,
  no regressions). No build.gradle changes. Source touched: new
  `data/analysis/LlmSceneAnalyzer`, new `data/network/SceneAwareNerResponseSchema`;
  edited `data/repository/GptApiRepository` (schema + scene prompt) and
  `viewmodels/ProcessTextFileViewModel` (scene field/glue); new 3 unit tests +
  index.md, handoff.md. **Phase B complete.**

### Task 11 — AmbienceAsset + SceneLayer tables + Room v8 — Closed  (opens Phase C)
- **Outcome:** Room is now `version = 8`. Two new entities registered in `@Database`
  and a new additive `MIGRATION_7_8` (2× CREATE TABLE + 3× CREATE INDEX) appended to
  `.addMigrations(...)`. New surface:
  - `data/local/entities/AmbienceAsset.java` — table `ambienceAsset` (soundscape asset
    catalog): `id` (PK auto, `@NonNull int`), **`project_id` NULLABLE** (boxed
    `Integer`; `null` = global bundled CC0 asset, set = generated-per-project) FK →
    `audiobookProject(id)` CASCADE + `index_ambienceAsset_project_id`, `effect_key`
    (`@NonNull TEXT`), `category` (`@NonNull TEXT`, `"BED"|"ONESHOT"|"MUSIC"`),
    `intensity_level` (`INTEGER NOT NULL DEFAULT 1`), `file_path` (`@NonNull TEXT`),
    `valence`/`arousal` (`REAL NOT NULL DEFAULT 0`), `source` (`@NonNull TEXT DEFAULT
    'BUNDLED'`, field-init `"BUNDLED"`, `"BUNDLED"|"GENERATED"`), `license`/`provenance`
    (nullable `TEXT`).
  - `data/local/entities/SceneLayer.java` — table `sceneLayer` (per-scene mix rows):
    `id` (PK auto), `scene_id` (FK → `scene(id)` CASCADE, `index_sceneLayer_scene_id`),
    `asset_id` (FK → `ambienceAsset(id)` CASCADE, `index_sceneLayer_asset_id`), `role`
    (`@NonNull TEXT`, `"BED"|"ONESHOT"|"MUSIC"`), `volume` (`INTEGER NOT NULL DEFAULT
    15`, 0–100), **`oneshot_frequency_per_min` NULLABLE** (boxed `Integer`; one-shots
    only), `seed` (`INTEGER NOT NULL DEFAULT 0`, `long`, deterministic scheduling).
  - `data/local/dao/AmbienceAssetDao extends BaseDao<AmbienceAsset>`: `getBundled()`
    (`WHERE project_id IS NULL`), `findByEffectAndLevel(String effect, int level,
    Integer projectId)` (`effect_key=:effect AND intensity_level=:level AND (project_id
    IS NULL OR project_id=:projectId)` — globals + that project; pass `null` projectId →
    globals only), `getForProject(int projectId)`. Exposed via `ambienceAssetDao()`.
  - `data/local/dao/SceneLayerDao extends BaseDao<SceneLayer>`: `getLayersForScene(int
    sceneId)`, `deleteLayersForScene(int sceneId)` (idempotent re-selection). Exposed
    via `sceneLayerDao()`.
- **V8 SCHEMA EXPORTED & VERIFIED:** `app/schemas/.../8.json` auto-generated by the
  Room AP (exportSchema on since Task 01 — no build.gradle change). I diffed the
  generated `createSql` for `ambienceAsset` and `sceneLayer` against the hand-written
  `MIGRATION_7_8` SQL: **identical** column order, types, NOT NULL, defaults
  (`DEFAULT 1`, `DEFAULT 0`, `DEFAULT 'BUNDLED'`, `DEFAULT 15`), nullability
  (`project_id` and `oneshot_frequency_per_min` emit NO `notNull`), both/all FKs
  (`ON DELETE CASCADE`), and all three index `createSql`s.
- **What worked:** Followed Task 01/07 precedent — every migration `DEFAULT` matched by
  a `@ColumnInfo(defaultValue=...)` on the entity; NULLABLE columns are boxed
  (`Integer`) with NO `@NonNull` so Room emits `notNull:false` to match the no-`NOT
  NULL` SQL. RED step: the v7→v8 `MigrationTest` method references
  `AudiobookProjectDatabase.MIGRATION_7_8` (didn't compile before the prod code
  existed); GREEN after adding the migration. `chip_role_*` AAPT break stays RESOLVED
  (Task 02 gotcha) — compile gate + unit suite pass cleanly.
- **Problems & resolutions:** None. The Room AP emits a benign warning for FK columns
  not covered by an index — `ambienceAsset.project_id` IS indexed (no warning for it);
  the 3 `project_id` warnings are PRE-EXISTING (other entities) and unrelated.
- **DAO query methods added for downstream tasks:** Task 12 (CC0 seeding) uses
  `AmbienceAssetDao.insert(...)` + `getBundled()` to seed/check bundled rows. Task 13
  (layer selection) uses `findByEffectAndLevel(effect, level, projectId)` to pick a
  candidate asset and `SceneLayerDao.deleteLayersForScene`/`insert` to write a scene's
  mix idempotently; `getLayersForScene` reads it back (Task 15/16 timeline + mixer).
  Task 17 (generation) uses `getForProject(projectId)` + `insert(...)` to cache
  generated assets.
- **Gotchas for later tasks:**
  - `ambienceAsset.project_id` is NULLABLE — always use the boxed `Integer` getter and
    null-check; `null` means a global bundled asset. `findByEffectAndLevel` returns
    BOTH globals and the given project's assets in one query (pass `null` projectId to
    get globals only — the `project_id = :projectId` clause is never true for NULL).
  - `getBundled()` keys off `project_id IS NULL` (the structural definition), which is
    consistent with `source = 'BUNDLED'` for seeded rows; if Task 17 ever inserts a
    GENERATED row with a null project_id it would wrongly appear in `getBundled()` —
    always stamp `project_id` on generated assets.
  - No relation POJO (`SceneWithLayers` / layer-with-asset join) yet — add when Task
    16's mixer needs the asset file_path alongside each layer in one query.
- **Follow-ups discovered (not done):** (1) No data seeded into `ambienceAsset` yet
  (Task 12). (2) No `SceneWithLayers` relation POJO (add when the mixer needs it).
- **Tests added:** extended
  `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/local/MigrationTest.java`
  with `migrate7To8_addsAmbienceAssetAndSceneLayerTables` — **instrumented-only**
  (needs device/emulator; validates against `8.json` via `runMigrationsAndValidate`,
  asserts both tables, all `ambienceAsset`/`sceneLayer` columns, and that
  `ambienceAsset.project_id` is NULLABLE via a `PRAGMA table_info` `notnull==0` check —
  new `isColumnNullable` helper). COMPILES (`:app:compileDebugAndroidTestJavaWithJavac`
  BUILD SUCCESSFUL); not run headlessly. No pure-JVM unit test (schema-only Room
  change). A `6.json`+`7.json` exist so v6→v7 can run on a device; `8.json` now also
  exists so v7→v8 can run too. Run with `JAVA_HOME=... ./gradlew
  :app:connectedDebugAndroidTest --tests
  com.nimbusbg.audiobookcanvas.data.local.MigrationTest`.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` and
  `:app:compileDebugAndroidTestJavaWithJavac` both BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (no regressions). `8.json`
  generated and verified against `MIGRATION_7_8`. No build.gradle changes. Source
  touched: new `entities/AmbienceAsset`, `entities/SceneLayer`, `dao/AmbienceAssetDao`,
  `dao/SceneLayerDao`; edited `local/AudiobookProjectDatabase`; extended androidTest
  `MigrationTest`; + index.md, handoff.md.

### Task 12 — CC0 bundle loader + manifest — Closed
- **Outcome:** The bundled CC0 ambience library now exists as data + a pure parser + a
  thin first-run seeding loader.
  - **Manifest** `app/src/main/assets/ambience/manifest.json` — top-level
    `{ "version", "_comment", "assets":[...] }`; **24 entries** (19 BED, 3 ONESHOT,
    2 MUSIC), ALL `license: "CC0-1.0"`. Each entry: `effect_key`, `category`
    (`BED|ONESHOT|MUSIC`), `intensity_level` (1..4), `file` (path under
    `assets/ambience/...`), `valence`, `arousal`, `license`, `provenance`.
  - **Pure parser** `data/repository/AmbienceManifestParser.java` (no Android/Context;
    Gson 2.10.1): `parse(String)` / `parse(InputStream)` → `List<AmbienceManifestEntry>`
    (throws `AmbienceManifestException` — a RuntimeException — on malformed JSON or a
    missing `assets` array, NEVER a silent empty list); `parseAndValidate(...)` →
    `Result{getShippable(), getRejected()}` partitioning by license; the single
    guardrail `static boolean isCc0OrPublicDomain(String)`.
  - **POJO** `data/repository/AmbienceManifestEntry.java` (`@SerializedName` snake_case
    + `isCc0()` delegating to the parser guardrail).
  - **Loader** `data/repository/AmbienceLibraryRepository.java` (ctor takes
    `Application`): `seedBundledAssetsIfEmpty(InsertedMultipleItemsListener)` runs on
    `databaseWriteExecutor`, no-ops (returns existing ids) if `AmbienceAssetDao.getBundled()`
    is non-empty, else opens the asset manifest, `parseAndValidate`s it, inserts ONE
    `AmbienceAsset(projectId=null, …, source="BUNDLED", license, provenance)` per
    **shippable** entry, logs the rejected (non-CC0) count, and reports inserted ids.
  - **License doc** `docs/soundscape-implementation/AMBIENCE_MANIFEST.md` — human table
    mirroring the manifest (effect_key/category/level/V-A/file/license/provenance) +
    the CC0-only rule + an "adding a real file" checklist.
- **LICENSING GUARDRAIL (load-bearing, exactly as the task required):** `isCc0OrPublicDomain`
  is case-insensitive and accepts `cc0`, `cc0-1.0`, `cc0 1.0 universal`, anything
  `startsWith("cc0")`, `"creative commons zero"`, `"public domain"`/`"publicdomain"`,
  and the literal `"pd"`. It REJECTS `null`/empty, `Pixabay`, `CC-BY`, `Uppbeat`, etc.
  The loader only ever inserts `Result.getShippable()`, so a non-CC0 entry can never be
  seeded/bundled.
- **PLACEHOLDER vs REAL AUDIO:** the 24 `.ogg` paths are **PLACEHOLDERS — the audio
  files are NOT committed.** Manifest + parser + loader are done and tested; sourcing
  the real CC0 clips (Kenney / OpenGameArt-CC0 / verified PD) and dropping them at the
  listed `assets/ambience/...` paths is a **separate content task** (checklist in the
  license doc). The seeding inserts rows regardless — the files just won't resolve until
  curated, which is fine until task 16's mixer needs them.
- **effect_key VOCABULARY USED (for task 13 selection):** BOTH the task-09 setting
  dictionary keys (`fireplace, rain, tavern, forest, combat, ocean, wind, city`) AND the
  task-06 `MoodVocabulary` families (`calm, tender, wonder, triumph, tension, dread,
  fear, grief, mundane, action`). Mood-family beds carry the exact `MoodVocabulary`
  anchors as V-A; setting beds carry plausible placeholder V-A. All 10 families + all 8
  setting keys are covered; intensity VARIANTS exist for `tension` (levels 2/3/4) and
  `rain` (levels 2/3). So task 13 can key `findByEffectAndLevel` off a scene's setting
  hint OR its primary atmosphere family and find a match.
- **What worked:** RED first — `AmbienceManifestParserTest` failed with "cannot find
  symbol" (22 errors) before the parser/POJO existed; minimal GREEN (5/5). Pure-JVM unit
  test per handoff §3; the loader's `Context`/Room/asset bits are thin glue gated by the
  compile gate only (NOT unit-tested — opening `AssetManager` + Room insert needs a
  device/Robolectric).
- **Problems & resolutions:** None. The real `manifest.json` was validated as well-formed
  JSON (24 assets, 0 non-CC0) out-of-band; the parser unit tests use their own inline
  sample strings (incl. a Pixabay entry) so they don't depend on the shipped manifest.
- **Gotchas for later tasks (13/16/17):**
  - Seeded bundled rows have `project_id = null` + `source = "BUNDLED"`; read them via
    `AmbienceAssetDao.getBundled()` / `findByEffectAndLevel(effect, level, projectId)`
    (globals + that project). Task 13 picks an asset; remember V-A on the asset lets you
    nearest-match WITHIN an `(effect_key, intensity_level)` bucket.
  - `seedBundledAssetsIfEmpty` is idempotent (guards on `getBundled()` non-empty) — call
    it once on app/first-run; a re-call is a cheap no-op. NOT yet wired to any
    Application/onCreate or ViewModel — wiring the first-run trigger is a follow-up (the
    method exists; pick a call site, e.g. `MainActivity`/`Application.onCreate`).
  - `AmbienceManifestEntry.file` is a manifest-relative path string; nothing verifies the
    file EXISTS at seed time (placeholders). Task 16's mixer must handle a missing asset
    file gracefully until audio is curated.
- **Follow-ups discovered (not done):** (1) Wire `seedBundledAssetsIfEmpty` into a
  first-run trigger (Application.onCreate or a splash/settings init). (2) Curate the real
  CC0 audio files (separate content task; checklist in AMBIENCE_MANIFEST.md). (3) An
  instrumented/Robolectric test for the loader's asset-open + Room insert path (only the
  pure parser is unit-tested here).
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/AmbienceManifestParserTest.java`
  — **pure JVM unit** (5 tests: valid manifest → typed entries w/ correct fields;
  non-CC0 entry rejected/not-shippable; `isCc0OrPublicDomain` accept/reject matrix;
  malformed JSON → `AmbienceManifestException`; missing `assets` array → exception).
  Run with `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest
  --tests com.nimbusbg.audiobookcanvas.data.repository.AmbienceManifestParserTest
  --console=plain`. All 5 GREEN.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (parser 5/5 green, no
  regressions). No build.gradle changes. Source touched: new
  `data/repository/AmbienceManifestParser`, `data/repository/AmbienceManifestEntry`,
  `data/repository/AmbienceLibraryRepository`, `app/src/main/assets/ambience/manifest.json`,
  `docs/soundscape-implementation/AMBIENCE_MANIFEST.md`, + the new unit test, index.md,
  handoff.md.

### Task 13 — Scene→layer selection + atmosphere dedup — Closed
- **Outcome:** New pure decision class `data/analysis/SoundscapeSelector.java` (NO
  Android/Room/IO — fully unit-testable). One entry point:
  `static List<SceneLayerSpec> selectLayers(SceneMood scene, List<AmbienceAsset>
  catalog)`. Maps a scene's mood+setting onto the bundled/generated `AmbienceAsset`
  catalog → a BED (always, if any bed exists) plus 0–2 ONESHOTs. The two value
  types are PUBLIC STATIC NESTED classes of `SoundscapeSelector` (kept in the one
  in-scope file): `SoundscapeSelector.SceneMood` and
  `SoundscapeSelector.SceneLayerSpec`. It does NOT touch the DB — Task 16's mixer/
  a future wiring task feeds it `AmbienceAssetDao.findByEffectAndLevel`/`getBundled`
  results and persists the chosen layers via `SceneLayerDao` (Task 11).
- **SceneMood shape (selection INPUT):** `{double valence, double arousal,
  int intensityLevel(1..4), String settingEffectKey(nullable), String
  primaryAtmosphere(nullable), String secondaryAtmosphere(nullable)}` — exactly the
  task spec. Construct from a persisted `Scene`: V-A from `valence`/`arousal`,
  `intensityLevel` from `intensity_level`, `settingEffectKey` from the analyzer
  setting hint (Scene `description` carries it on the on-device path; nullable),
  `primary/secondaryAtmosphere` from the `primary_atmosphere`/`secondary_atmosphere`
  columns (the exact `MoodVocabulary` family names).
- **SceneLayerSpec shape (selection OUTPUT — Task 16's mixer consumes this):**
  `{int assetId, String role, int volume, Integer oneshotFrequencyPerMin}` with
  getters `getAssetId()/getRole()/getVolume()/getOneshotFrequencyPerMin()`.
  `role` is the literal `"BED"` or `"ONESHOT"` (matches `AmbienceAsset.category` /
  `SceneLayer.role`). `oneshotFrequencyPerMin` is `null` for the BED spec and set
  for ONESHOTs. The returned list is BED first (when present), then the one-shots.
  Maps 1:1 onto a `SceneLayer` row (`asset_id`, `role`, `volume`,
  `oneshot_frequency_per_min`); `seed` is NOT chosen here (Task 14's scheduler).
- **VOLUME DEFAULTS (recorded constants in `SoundscapeSelector`):**
  `BED_VOLUME = 15`, `ONESHOT_VOLUME = 25` (one-shots intentionally louder than the
  low bed). Both pushed through `clampVolume` → 0..100. (Note `SceneLayer.volume`
  defaults to 15 in the v8 schema — the bed default matches.)
- **INTENSITY → ONE-SHOT FREQUENCY SCALING (recorded):**
  `oneshotFrequencyPerMin = ONESHOT_FREQ_PER_LEVEL * intensityLevel` with
  `ONESHOT_FREQ_PER_LEVEL = 2`, so levels 1..4 → 2, 4, 6, 8 per minute (higher
  intensity → more frequent). `intensityLevel < 1` is floored to 1.
- **BED SELECTION ALGORITHM:** (1) target `effect_key` = the scene's
  `settingEffectKey` IFF non-empty AND at least one BED asset has that key;
  otherwise the `effect_key` of the BED asset NEAREST in V-A space (squared
  Euclidean over the ASSET's stored `valence`/`arousal` vs the scene's — Task 12
  gave mood-family beds the exact `MoodVocabulary` anchors as V-A, so this matches
  `anchorOf`). (2) Within that key, pick the variant at the scene's
  `intensityLevel`; if that exact level is missing, the NEAREST available level
  (`min |level - target|`, tie → LOWER level), never null. So `settingEffectKey`
  ALWAYS wins over a V-A-closer atmosphere when a matching bed exists (task RED #2),
  and a missing exact intensity always falls back, never null (task RED #5).
- **ONE-SHOT SELECTION ALGORITHM:** candidate keys in preference order
  `[settingEffectKey, primaryAtmosphere, secondaryAtmosphere]`, de-duplicated
  (a `LinkedHashSet`), skipping null/empty. For each key with ≥1 ONESHOT asset,
  take its nearest-intensity variant; stop at `MAX_ONESHOTS = 2`. So 0–2 one-shots,
  each a DISTINCT effect key.
- **DETERMINISM / IMPLICIT DEDUP (load-bearing, the task's core invariant):**
  selection depends ONLY on `(effect_key, intensity_level)` + stable tie-breaks,
  NOT on catalog ordering. Tie-breaks: V-A distance ties → LOWEST asset id;
  intensity-distance ties → LOWER level then LOWEST id; nearest-variant id ties →
  LOWEST id. Therefore two `SceneMood`s with the same atmosphere+intensity over the
  same catalog return the SAME `assetId`(s) (task RED #4) → callers reuse the asset
  across scenes; no separate de-dup pass is needed. This is documented in the class
  Javadoc.
- **TOTALITY:** returns an empty list (never null) when `scene`/`catalog` is null or
  the catalog has NO BED asset; otherwise always returns at least the BED. One-shots
  are best-effort (0 if none match).
- **What worked:** Pure-JVM JUnit per handoff §3 (no Robolectric). RED confirmed via
  69 compile errors ("cannot find symbol SoundscapeSelector/SceneMood/SceneLayerSpec")
  before the prod class existed; minimal GREEN passed first run (11/11). Tests build
  the catalog with `AmbienceAsset(... )` + `setId(...)` so asset ids are assertable.
- **Problems & resolutions:** None. Confirmed `AmbienceAsset.category` values are the
  literal `"BED"|"ONESHOT"|"MUSIC"` (Task 11) — selection filters on `"BED"`/`"ONESHOT"`
  and ignores `"MUSIC"` (musical-world beds are out of scope here).
- **Gotchas for later tasks (14/16/17):**
  - The selector reads `AmbienceAsset.valence/arousal` for V-A nearest-match — these
    are placeholder V-A for setting beds and exact `MoodVocabulary` anchors for
    mood-family beds (Task 12). If a project mixes `analysis_source` scenes or the
    catalog lacks a setting/family bed, the V-A fallback still picks SOMETHING (the
    nearest bed), so selection never fails for a non-empty bed catalog.
  - `oneshotFrequencyPerMin` is per-MINUTE; Task 14's scheduler turns it (+ `seed` +
    scene duration) into concrete placement times. The selector does NOT choose `seed`.
  - Distances are RAW/unnormalized (valence range 2, arousal range 1) — same caveat
    as `MoodVocabulary` (Task 06). Fine here because the setting hint dominates bed
    choice and one-shots match by exact effect key; V-A is only the no-hint fallback.
  - `SceneMood`/`SceneLayerSpec` are nested in `SoundscapeSelector`; import as
    `SoundscapeSelector.SceneMood` / `SoundscapeSelector.SceneLayerSpec`.
- **Follow-ups discovered (not done):** (1) No ViewModel/repository wires
  `selectLayers` yet — a wiring task must query the catalog
  (`findByEffectAndLevel`/`getBundled`), build `SceneMood` from a `Scene` row, call
  the selector, and persist `SceneLayer` rows (Task 16 territory). (2) MUSIC-category
  assets / `musical_world` beds are NOT selected here (separate concern). (3) No
  cross-`analysis_source` scene de-dup (inherited from Task 10's gotcha).
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/SoundscapeSelectorTest.java`
  — **pure JVM unit** (11 tests: the 5 task RED cases — intensity→bed level,
  setting-hint-wins-over-VA, no-hint→nearest-VA, determinism/dedup, missing-intensity
  →nearest-level — plus intensity→frequency scaling, ≤2 one-shots, volume clamp +
  bed<oneshot, empty-catalog→empty list, bed has null frequency). Run with
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelectorTest --console=plain`.
  All 11 GREEN.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (selector 11/11 green, no
  regressions). No build.gradle changes. Source touched: new
  `data/analysis/SoundscapeSelector` (+ its test) + index.md, handoff.md.

### Task 14 — One-shot scheduler (deterministic) — Closed
- **Outcome:** New pure helper `data/analysis/OneShotScheduler.java` (NO Android/Room/
  IO — fully unit-testable). Turns a scene window + one-shot frequency + seed into the
  exact firing times (µs), DETERMINISTICALLY (same inputs → identical `long[]`), so a
  baked render is reproducible. Public API:
  - `static long[] schedule(long startUs, long endUs, double frequencyPerMin, long seed)`
    — the firing times in `[startUs, endUs)`, strictly increasing, each pair ≥ `MIN_GAP_US`
    apart, none within `TAIL_MARGIN_US` of `endUs`.
  - `static int[] pickSampleVariants(int variantCount, int eventCount, long seed)` —
    deterministic per-event variant choice, each in `[0, variantCount)`; empty when
    either count ≤ 0.
- **RECORDED CONSTANTS (Task 16's timeline/mixer expectations MUST match these):**
  - `MIN_GAP_US = 1_500_000` (**1.5 s** minimum spacing between consecutive one-shots).
  - `TAIL_MARGIN_US = 500_000` (**0.5 s** reserved at the end of the window — no event
    is placed in the final 0.5 s so each one-shot has room to play out).
  - Both are `public static final` on `OneShotScheduler` — read them, don't re-hardcode.
- **COUNT BAND (so Task 16's assertions line up):** expected count =
  `round(frequencyPerMin * durationMinutes)` over the FULL `[start,end)` window. For the
  canonical case **60 s @ 6/min → expected 6, realised count lands in [4, 8]** (verified
  across seeds 1..50). General rule: for a window comfortably longer than `MIN_GAP_US`
  the realised count ≈ the expected count (stratified sampling rarely drops any); for a
  tight window the count is bounded above by `span / MIN_GAP_US` (where
  `span = (endUs - TAIL_MARGIN_US) - startUs`).
- **ALGORITHM (why the band is tight & robust):** seeded `java.util.Random(seed)` (NOT
  `Math.random()`, which is banned). `targetCount` equal-width strata across the usable
  span `[startUs, endUs - TAIL_MARGIN_US)`; ONE `random.nextDouble()` point per stratum
  (stratified sampling keeps points spread out → strictly increasing before filtering,
  variance much lower than pure-uniform). Then a greedy min-gap filter drops any point
  closer than `MIN_GAP_US` to the last kept one — this simultaneously (a) enforces the
  ≥ MIN_GAP gap, (b) guarantees STRICT increase (equal/too-close dropped), and (c)
  bounds the count for tight windows.
- **DEGENERATE HANDLING (all return empty / ≤1):** `frequencyPerMin ≤ 0` → empty;
  empty/inverted window (`endUs ≤ startUs`) → empty; usable span ≤ 0 after tail margin →
  empty; `round(freq*durMin) == 0` → empty; window shorter than `MIN_GAP_US` → ≤ 1 event
  (greedy filter keeps at most the first). `pickSampleVariants` with any non-positive
  count → empty.
- **What worked:** Pure-JVM JUnit per handoff §3 (no Robolectric). RED confirmed via 18
  "cannot find symbol OneShotScheduler" compile errors before the prod class existed;
  minimal GREEN passed first run. Stratified sampling chosen over pure-uniform precisely
  so the count band holds across ARBITRARY seeds (tested 1..50, not just a hand-picked
  few) without widening the band.
- **Gotchas for later tasks (15/16):**
  - `schedule` reserves `TAIL_MARGIN_US` at the END only — the FIRST event can be at/near
    `startUs`. If Task 15/16 wants a lead-in margin too, layer it on (don't assume one).
  - Events are absolute µs in the SAME timebase you pass in. Task 15 maps a scene's byte
    sub-range → `[startUs, endUs]`; feed that window straight into `schedule`.
  - `seed` is the per-layer `SceneLayer.seed` (Task 11, default 0); `frequencyPerMin` is
    `SceneLayer.oneshot_frequency_per_min` (Task 13 sets it = 2×intensityLevel → 2/4/6/8).
    So a level-3 scene (6/min) over a 60 s window is the canonical 6-event case above.
  - `pickSampleVariants` is OPTIONAL/independent — call it with `schedule(...).length` and
    the layer's seed to pick which sample fires each time; it uses a fresh `Random(seed)`
    (NOT the same stream as `schedule`), so variant choice is independent of placement.
- **Follow-ups discovered (not done):** None. The scheduler is self-contained pure logic;
  Task 16 wires it (window from Task 15, freq/seed from the persisted `SceneLayer`).
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/OneShotSchedulerTest.java`
  — **pure JVM unit** (9 tests: determinism; different-seed→different placement; count band
  [4,8] for 60s@6/min over seeds 1..50; in-range+strictly-increasing+min-gap over seeds
  1..50 on a 2-min window; zero-freq→empty; negative-freq→empty; empty/inverted window→
  empty; window<min-gap→≤1 event; pickSampleVariants determinism+range; pickSampleVariants
  degenerate→empty). Run with `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew
  :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.data.analysis.OneShotSchedulerTest --console=plain`. All GREEN.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (no regressions). No build.gradle
  changes. Source touched: new `data/analysis/OneShotScheduler` (+ its test) + index.md,
  handoff.md.

### Task 15 — Timeline mapping (offsets → audio time window) — Closed
- **Outcome:** New pure helper `data/analysis/TimelineMapper.java` (NO Android/Room/IO —
  fully unit-testable). Translates a scene's UTF-8 byte span into a `[startUs, endUs]`
  time window on a block's stitched page audio. Public API:
  - `static LineTimeline buildTimeline(long blockStartOffset, String[] lines,
    long[] lineDurationsUs)` — per line: ABSOLUTE `[byteStart,byteEnd)` (cumulative
    UTF-8 byte lengths offset by `blockStartOffset`) and `[timeStart,timeEnd)` µs
    (cumulative from `lineDurationsUs`).
  - `static long[] timeWindowForSpan(LineTimeline t, long sceneStartByte,
    long sceneEndByte)` → `{startUs, endUs}` covering every line that OVERLAPS the
    scene's byte span, clamped to the block; sentinel when no overlap.
  - `LineTimeline` is a PUBLIC STATIC NESTED immutable value type (mirrors
    `SoundscapeSelector.SceneMood` precedent): `lineCount()`, `byteStart(i)`,
    `byteEnd(i)`, `timeStart(i)`, `timeEnd(i)`, `totalDurationUs()`, `blockByteStart()`,
    `blockByteEnd()`. Import as `TimelineMapper.LineTimeline`.
- **SENTINEL VALUE FOR "NO OVERLAP" (Task 16 MUST consume this):**
  `TimelineMapper.NO_OVERLAP_VALUE = -1L` (a `public static final long`).
  `timeWindowForSpan` returns a 2-element array with that value in BOTH slots
  (`{-1L, -1L}`) when the scene does not overlap the block. So the return shape is
  ALWAYS length-2; Task 16 detects no-overlap via `window[0] == TimelineMapper.NO_OVERLAP_VALUE`
  (do NOT test `window.length`). A real window is `{startUs, endUs}` with both ≥ 0.
- **CONVENTIONS (load-bearing):**
  - Byte ranges are half-open `[byteStart, byteEnd)`, ABSOLUTE (offset by
    `blockStartOffset`), consistent with `readSpan`/`ChunkOffsets`/`Scene`. Time ranges
    are half-open `[timeStart, timeEnd)` µs.
  - **Line byte ranges are CONTIGUOUS — NO separator bytes.** `byteEnd(i) ==
    byteStart(i+1)`; a line's byte length is `lines[i].getBytes(UTF_8).length` and the
    cursor accumulates ONLY those lengths (it does NOT add the `'\n'` that separated the
    lines in the source). This is what the task spec ("cumulative UTF-8 byte lengths of
    the block's lines") + RED test 1 (contiguity) require. **CAVEAT for Task 16:** Task
    10's `LlmSceneAnalyzer.byteOffsetOfLine` DID add a `'\n'` byte after every line
    except the last when computing scene spans, so a scene's persisted `start/end_offset`
    includes newline bytes whereas this mapper's line spans do not. When Task 16 feeds a
    scene's byte span into `timeWindowForSpan`, it must build the `LineTimeline` from the
    SAME `lines` array used to render the per-line clips (split block text by `"\n"`, the
    same split used for synthesis) so the overlap test is consistent. The mapper only
    cares about RELATIVE overlap of contiguous line spans vs. the scene span; a uniform
    1-byte-per-newline drift does not change which lines overlap for typical scene spans,
    but Task 16 should pass `blockStartOffset = block.start_offset` and the block's own
    lines so byte coordinates share an origin.
  - Overlap predicate is the half-open one: `line.byteStart < sceneEnd && line.byteEnd >
    sceneStart` (same as `SceneDao.getScenesOverlapping`). Overlapping lines are
    contiguous, so the window is `[timeStart(firstOverlap), timeEnd(lastOverlap)]` —
    inherently clamped to the block even if the scene spills past either end.
- **TOTALITY:** null/empty `lines`/`lineDurationsUs` → empty timeline (`lineCount()==0`,
  `totalDurationUs()==0`); `timeWindowForSpan` on an empty/`null` timeline → sentinel.
  A `null` element inside `lines` counts as 0 bytes. Mismatched array lengths
  (`lines.length != lineDurationsUs.length`) → `IllegalArgumentException` (a real
  precondition bug, distinct from valid-but-degenerate input; same stance as `readSpan`'s
  `checkBounds`).
- **What worked:** Pure-JVM JUnit per handoff §3 (no Robolectric). RED confirmed via 31
  "cannot find symbol TimelineMapper" compile errors before the prod class existed;
  minimal GREEN passed first run. Reused the UTF-8 byte-length idea from
  `ChunkOffsets`/`readSpan`.
- **Problems & resolutions:** None.
- **Gotchas for later tasks (16):** see the SENTINEL + CONVENTIONS notes above —
  especially the newline-separator caveat between this mapper and Task 10's scene byte
  spans, and that `timeWindowForSpan` always returns a length-2 array (sentinel `{-1,-1}`,
  not an empty array).
- **Follow-ups discovered (not done):** None. Obtaining real per-clip durations
  (`MediaExtractor`/audio_mixer lib) + wiring scene→window→mixer is Task 16's scope; the
  pure mapping is ready to call.
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/TimelineMapperTest.java`
  — **pure JVM unit** (9 tests: the 5 task RED cases — contiguous+cumulative byte/time
  ranges; scene==line1→line1 window; straddle lines 0–1→`[0,end-of-line1]`; fully-outside
  before/after→sentinel; Cyrillic multibyte mapping — plus scene spilling past block end
  →clamped, null timeline→sentinel, mismatched lengths→IAE, empty block→total). Run with
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.data.analysis.TimelineMapperTest --console=plain`. All GREEN.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (no regressions). No build.gradle
  changes. Source touched: new `data/analysis/TimelineMapper` (+ its test) + index.md,
  handoff.md.

### Task 16 — Soundscape baking mixer + preferences — Closed  (closes Phase C)
- **Outcome:** The hardcoded single-track `R.raw.enchanted_duel` background music is GONE.
  Per block, the app now assembles a layered soundscape (per-scene beds + scheduled
  one-shots) and bakes it under the stitched narration, gated by a new Settings toggle.
  The "scenes + selected layers + timeline + scheduler -> List<SoundscapeInput>" ASSEMBLY
  is a PURE, unit-tested function; the actual `AudioMixer` call + file moves are thin glue.
- **NEW pure surface (unit-tested):**
  - `data/repository/SoundscapeInput.java` — plain POJO (no Android) the mixer consumes:
    `{File file, String role, int volume, long startUs, long endUs, boolean looping,
    long[] oneShotTimesUs}`.
  - `data/analysis/SoundscapeInputBuilder.java` — the pure assembly. Public:
    `List<SoundscapeInput> build(long blockStartOffset, String[] rawLines,
    long[] lineDurationsUs, List<SceneSpec> scenes)`, plus helpers
    `proportionalDurationsUs(rawLines, totalUs)` (public) and `linesWithNewlines(rawLines)`
    (package-private, tested). Public nested value types `LayerSpec`
    (`{filePath, role, volume, Integer oneshotFrequencyPerMin, long seed}`) and `SceneSpec`
    (`{startByte, endByte, List<LayerSpec>}`). Composes the already-pure `TimelineMapper`
    (15) + `OneShotScheduler` (14): per scene it computes the time window via
    `timeWindowForSpan` (skips scenes returning the `NO_OVERLAP_VALUE` sentinel), emits one
    BED input (looping=true, empty times) and, per ONESHOT layer, one input whose
    `oneShotTimesUs = OneShotScheduler.schedule(startUs, endUs, freq, seed)` (looping=false).
  - `util/SoundscapePreferences.java` — `ChunkingPreferences`-style reader: keys
    `soundscape_enabled` (default true), `bed_volume` (15), `oneshots_enabled` (true),
    `oneshot_volume` (25); pure `clampVolume(int)` -> [0,100]; `MIN_VOLUME`/`MAX_VOLUME`;
    `Context` getters `isEnabled`/`getBedVolume`/`areOneShotsEnabled`/`getOneShotVolume`.
- **LINE-SPAN NEWLINE CONVENTION I STANDARDIZED ON (the task-16 CONSISTENCY GOTCHA):**
  **newline-INCLUSIVE.** `TimelineMapper.buildTimeline` (task 15) accumulates raw line byte
  lengths with NO separator, but Task 10's persisted scene byte spans INCLUDE the inter-line
  `\n`. To reconcile WITHOUT editing TimelineMapper (out of scope), `SoundscapeInputBuilder`
  feeds `linesWithNewlines(rawLines)` into `buildTimeline` — it appends `\n` to every line
  EXCEPT the last, so each line's byte span includes its trailing newline byte, matching
  `LlmSceneAnalyzer.byteOffsetOfLine`. A scene's persisted `start/end_offset` therefore
  aligns with the timeline's byte coordinates. Unit-tested with a Cyrillic + multiline case
  (`"Иван каза."`=18 bytes, +`\n`=19) asserting a scene over exactly line 1 maps to that
  line's `[timeStart, timeEnd]`. (Line DURATIONS are unaffected; only byte counting changes.)
- **WHAT v1 ACTUALLY MIXES (`AudioMixingRepository.mixSoundscape(File pageAudio, File output,
  List<SoundscapeInput> inputs, ProcessingListener)`):** narration added FIRST at full volume
  (defines output format), PARALLEL mixing, stereo, **mixer-wide looping ON**
  (`setLoopingEnabled(true)`). Each BED is added once at its `volume` + `setStartTimeUs(startUs)`;
  each ONESHOT adds one input per scheduled time at the one-shot `volume` + `setStartTimeUs(t)`.
  Inputs whose file does not exist (un-curated placeholder CC0 assets, Task 12) are SKIPPED
  gracefully. Also added `getDurationUs(File)` (MediaExtractor) to measure the stitched page.
- **MIXER-CAPABILITY LIMITS HIT (honest v1, zeroonezero `android_audio_mixer`):** the lib
  exposes ONLY mixer-wide looping — **no per-input end time, no crossfade, no loop-to-fill,
  no per-input loop control.** Consequences accepted for v1, all DEFERRED as follow-ups:
  1. **One-shots also loop.** With mixer-wide looping ON (kept so a short bed fills the page,
     preserving the old single-track behaviour), a short one-shot placed via `setStartTimeUs`
     repeats across the timeline. The `SoundscapeInput.looping` flag is therefore ADVISORY —
     the v1 mixer cannot honor per-input looping. (Alternative considered: looping OFF →
     correct single-play one-shots but beds no longer fill their window; I chose looping ON
     to keep ambience present, matching today's behaviour.)
  2. **Beds are NOT trimmed/loop-filled to the exact scene window** and are NOT confined to
     `[startUs, endUs]` (no per-input end) — a bed starts at its window but plays/loops under
     the rest of the page.
  3. **Multiple overlapping scenes per block all play in parallel** (no crossfade, no
     sequencing/dominant-scene selection at the mixer). The pure builder DOES emit inputs for
     every overlapping scene; the mixer just stacks them.
  4. **No dynamic ducking** of ambience under speech.
- **PER-LINE DURATIONS ARE APPROXIMATE (v1):** `combineVoices`/`stitchAudioFiles` DELETES the
  per-line clip WAVs after stitching, so exact per-clip durations are unavailable at bake time.
  v1 measures the stitched page's total duration (`getDurationUs`) and distributes it across
  lines in proportion to UTF-8 byte length (`proportionalDurationsUs`, last line absorbs the
  rounding remainder so the sum is exact). Good enough for one-shot placement; precise windows
  would need either keeping the per-line clips or measuring each before deletion (follow-up).
- **WIRING (thin glue, compile-gate only — NOT unit-tested):** `CharacterLinesViewModel`
  gained an `AudiobookProjectDatabase` field; `addBackgroundMusic(...)` was rewritten:
  - If `SoundscapePreferences.isEnabled()` is FALSE → move the stitched narration to the Music
    dir as-is (no ambience), on `databaseWriteExecutor`.
  - Else, on `databaseWriteExecutor`: `buildSoundscapeInputs(block, mergedAudioFile)` loads
    `sceneDao().getScenesOverlapping(projectId, block.start, block.end)`, builds the catalog
    (`ambienceAssetDao().getBundled()` + `getForProject(projectId)`), runs
    `SoundscapeSelector.selectLayers(SceneMood, catalog)` per scene (task 13), resolves each
    chosen `assetId` → `AmbienceAsset.file_path`, applies the prefs volumes
    (bed/one-shot) and a deterministic per-(block,scene,asset) seed, builds `SceneSpec`s,
    then `SoundscapeInputBuilder.build(...)`; then `mixSoundscape(...)` and on `onEnd` moves
    the result to the Music dir. One-shot layers are dropped when `oneshots_enabled` is off.
    `SceneMood.settingEffectKey` is taken from `Scene.getDescription()` (on-device analyzer
    stores the setting hint there; the LLM stores prose — the selector tolerates a
    non-matching hint via its V-A fallback).
  - **NOTE:** layers are SELECTED at bake time (no task persists `SceneLayer` rows yet, per
    Task 13's gotcha), so `SceneLayer.seed`/`getLayersForScene` are not read here; the seed is
    derived deterministically instead.
- **PREFS XML/STRINGS:** added a "Soundscape" `PreferenceCategory` to
  `res/xml/root_preferences.xml` (`soundscape_enabled` switch; `bed_volume` 0–100 seekbar
  depends on it; `oneshots_enabled` switch depends on it; `oneshot_volume` 0–100 seekbar
  depends on one-shots) + the matching `strings.xml` titles/summaries. Defaults match
  `SoundscapePreferences` constants exactly.
- **What worked:** RED first — both pure tests failed with "cannot find symbol" (51 errors)
  before the production classes existed; minimal GREEN. Kept ALL non-trivial logic
  (window mapping, scheduling, newline reconciliation, proportional durations) in pure
  classes so it is unit-tested headlessly; only the `AudioMixer`/`MediaExtractor`/Room/prefs
  reads are glue behind the compile gate.
- **Gotchas for later tasks (17 / future soundscape UI):**
  - `mixSoundscape` skips inputs whose file is missing — once Task 12's placeholder CC0
    `.ogg`s are curated (or Task 17 generates assets), they will actually play. Until then a
    bake effectively produces narration-only (no ambience) but still succeeds.
  - The `looping`-vs-one-shot tension (limit #1) is the FIRST thing to fix when moving past
    v1 — it needs either a mixer that supports per-input end/loop, or pre-built per-window bed
    WAVs (loop-and-concatenate via `stitchAudioFiles`) + non-looping placement.
  - Block text is read from the cache `TextBlock.getText()` for line splitting (`split("\n",-1)`)
    — same lines the per-line clips were synthesized from. If a future change makes `getText()`
    diverge from the rendered lines, route this through `readSpan` instead.
- **Follow-ups discovered (not done) — DEFERRED:** (1) Per-input non-looping one-shots
  (mixer limit). (2) Loop-to-fill / exact-length per-window beds. (3) Crossfade between
  consecutive scenes. (4) Multi-scene-per-block sequencing / dominant-scene selection at the
  mixer (builder already emits all). (5) Dynamic ducking of ambience under speech.
  (6) Exact per-line durations (keep/measure clips before deletion) instead of the byte-
  proportional approximation. (7) Persist selected `SceneLayer` rows (Task 13 selector) and
  read them at bake time instead of re-selecting. (8) Wire `AmbienceLibraryRepository.
  seedBundledAssetsIfEmpty` into a first-run trigger (Task 12 follow-up) so the catalog is
  populated.
- **Tests added (both pure JVM unit):**
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/SoundscapeInputBuilderTest.java`
    (8 tests: Cyrillic+multiline scene→window with BED+ONESHOT incl. exact
    `OneShotScheduler` times; off-block scene skipped; absolute `blockStartOffset` honored;
    determinism; null/empty scenes→no inputs; `linesWithNewlines`; `proportionalDurationsUs`
    split+exact-sum; zero/empty→zeros).
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SoundscapePreferencesTest.java`
    (5 tests: defaults match XML; clamp passthrough; clamp <0→0; clamp >100→100; bounds).
  Run with `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest
  --tests com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeInputBuilderTest --tests
  com.nimbusbg.audiobookcanvas.util.SoundscapePreferencesTest --console=plain`.
  SoundscapeInputBuilderTest 8/8, SoundscapePreferencesTest 5/5 GREEN.
- **NEEDS DEVICE VERIFICATION:** the `mixSoundscape` audio output (placement, the
  one-shot-looping caveat, bed fill) was NOT run headlessly — no emulator + the bundled CC0
  `.ogg`s are still placeholders (Task 12). Verify on a device once real ambience files exist:
  one block with overlapping scenes produces a page with audible bed + one-shots and lands in
  the Music dir, and that toggling the Settings switch off produces narration-only.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (new 13 tests green, no regressions).
  No build.gradle changes. Source touched: new `data/repository/SoundscapeInput`,
  `data/analysis/SoundscapeInputBuilder`, `util/SoundscapePreferences` (+ their 2 tests);
  edited `data/repository/AudioMixingRepository` (+`mixSoundscape`/`getDurationUs`),
  `viewmodels/CharacterLinesViewModel` (rewired `addBackgroundMusic`, removed `enchanted_duel`),
  `res/xml/root_preferences.xml`, `res/values/strings.xml`; + index.md, handoff.md.
  **Phase C complete.**

### Task 17 — ElevenLabs generation + dedup cache (BYO-key) — Closed  (closes Phase D + the WHOLE effort)
- **Outcome:** Users who supply their OWN ElevenLabs key can now GENERATE per-project
  ambience instead of relying only on the bundled CC0 library. New surface:
  - `data/network/ElevenSfxRequest.java` — body for `POST /v1/sound-generation`
    (prompt-driven ambience/SFX). Gson fields: `text` (the prompt), `duration_seconds`
    (double), `prompt_influence` (double, default 0.3).
  - `data/network/ElevenMusicComposeRequest.java` — body for `POST /v1/music/compose`
    (prompt-driven instrumental). Gson fields: `model_id` (default `"music_v1"`),
    `prompt`, `music_length_ms` (long), `force_instrumental` (forced `true`).
  - `data/repository/AmbienceGenerationRepository.java` — **pure core** `buildPrompt(...)`
    + `shouldGenerate(...)` (no Android/IO/network) + thin async glue
    `generateForAtmosphere(...)` (DB-executor background job: dedup → HTTP → file write →
    `AmbienceAsset` insert). Also `hasApiKey()`, public endpoint/key constants.
- **EXACT ENDPOINTS + PARAMS USED (record; mid-2026 SNAPSHOT — RE-VERIFY before
  shipping):**
  - SFX/ambience: `POST https://api.elevenlabs.io/v1/sound-generation`, body
    `{text, duration_seconds, prompt_influence:0.3}`, ~$0.12/min. **This is the path the
    glue actually calls** (`requestSfx`): returns audio bytes written to internal storage
    as `.mp3`.
  - Music: `POST https://api.elevenlabs.io/v1/music/compose`, body
    `{model_id:"music_v1", prompt, music_length_ms, force_instrumental:true}`, ~$0.15/min.
    POJO exists + is serialization-tested but is NOT wired into the glue yet (future:
    route MUSIC-category beds here; SFX is used for ambience beds in v1).
  - **Auth header is `xi-api-key: <key>`** (ElevenLabs convention) — NOT
    `Authorization: Bearer` (that is OpenAI's). The glue builds its own `Request.Builder`
    with `xi-api-key` over the SHARED `OkHttpSingleton.getGptApiClient()` rather than
    `OkHttpSingleton.createRequest(...)` (which hardcodes Bearer). Key is read from
    `SharedPreferences` under **`elevenlabs_API_key`** (constant
    `AmbienceGenerationRepository.PREF_ELEVENLABS_API_KEY`), SEPARATE from
    `openai_API_key`. No key in source (BYO-key).
- **DEDUP KEY (the load-bearing decision):** `(project_id, effect_key, intensity_level)`
  over **GENERATED** assets only. `shouldGenerate(existingAssets, effectKey, level)` →
  `false` (REUSE, no API call) iff `existingAssets` already holds an asset with
  `source == "GENERATED"` AND matching `effect_key` AND matching `intensity_level`;
  `true` otherwise. A **BUNDLED** asset with the same `(effect, level)` does NOT suppress
  generation (dedup is per-project generated only). Callers pass
  `AmbienceAssetDao.getForProject(projectId)` as `existingAssets`, so each distinct
  atmosphere/intensity generates once per book → ~10–20 generations per book.
  `generateForAtmosphere` re-checks the same predicate inside its DB-executor runnable
  and, on a dedup hit, reports the EXISTING asset id (no network).
- **buildPrompt CONTRACT (pure):** `buildPrompt(genre, description, primaryAtmo,
  secondaryAtmo, intensityLevel)` composes
  `"<genre> instrumental ambience bed. Atmosphere: <primary>, <secondary>. Scene:
  <description>. Intensity <level> of 4. Background music only, fully instrumental, no
  vocals, no speech, seamless looping ambience."` — genre/description/atmosphere parts
  are skipped when null/blank, intensity floored to 1, and the instrumental instruction
  is ALWAYS appended (so a bed never carries vocals under narration). The genre is
  carried verbatim so a "fantasy" genre yields a fantasy-flavored prompt and "sci-fi"
  a sci-fi one (tests assert the genre substring is present and the other absent).
- **GENERATED AmbienceAsset shape:** `project_id = projectId` (NEVER null — a null
  project_id GENERATED row would wrongly appear in `getBundled()`, per Task 11's gotcha),
  `category = "BED"`, `source = "GENERATED"`, `license = "BYO-key (user ElevenLabs
  account)"`, `provenance = "elevenlabs:<endpoint> durationMs=<n> prompt=<prompt>"`
  (stored for reproducibility + license records, per the task gotcha). V-A left 0/0 in
  v1 (the dedup/selection key is `effect_key`+`intensity_level`, not V-A, for generated
  assets). File at `<filesDir>/ambience_gen_<projectId>_<safeEffectKey>_<level>.mp3`.
- **LICENSING GUARDRAILS HONORED (task requirement):** BYO-key only — the user's own
  ElevenLabs account holds the commercial license. Did NOT use Suno/Udio (no official API
  + litigation), MusicGen weights (CC-BY-NC), or AIVA (no output ownership). All three
  source files carry a "RE-VERIFY endpoints/prices/terms before shipping (mid-2026
  snapshot)" note in their Javadoc.
- **What worked:** RED first — `AmbienceGenerationTest` failed with 15 "cannot find
  symbol" compile errors (missing `AmbienceGenerationRepository` + the two request
  POJOs) before the prod code existed; minimal GREEN passed first run (8/8). Pure-JVM
  JUnit per handoff §3 — `buildPrompt`, `shouldGenerate`, and both POJOs' Gson
  serialization are exercised with NO network/Context/Room. The HTTP call + file write +
  Room insert are glue behind the compile gate only (a synchronous `client.newCall(...)
  .execute()` on the DB write executor, mirroring `BookSourceRepository`'s executor
  pattern).
- **Problems & resolutions:** None. Confirmed the `AmbienceAsset` 10-arg constructor
  signature `(Integer projectId, String effectKey, String category, int intensityLevel,
  String filePath, double valence, double arousal, String source, String license, String
  provenance)` (Task 11) and used it for both the GENERATED insert and the test fixtures.
- **Gotchas for later work:**
  - `generateForAtmosphere` is fire-and-forget on `databaseWriteExecutor` and takes
    ~30–60 s (latency note) — callers MUST keep falling back to the bundled bed (Task
    13/16 selection) while a generation is in flight or has failed; do NOT block playback.
    No ViewModel wires this yet (it is the BYO-key generation entry point; a future
    Settings/soundscape-UI task should trigger it, e.g. pre-generate a book's distinct
    atmospheres after scene analysis, then re-run selection so the mixer picks the
    GENERATED asset via `findByEffectAndLevel`).
  - The glue uses the SFX endpoint for ambience beds; the music-compose POJO is ready but
    unwired (route MUSIC-category / `musical_world` beds to it when that feature lands).
  - `xi-api-key` header + the endpoints/prices are a SNAPSHOT — re-verify before shipping.
- **Follow-ups discovered (not done):** (1) Wire a trigger (Settings toggle +
  post-analysis pre-generation pass) so generation actually runs; (2) wire
  `music/compose` for musical-world beds; (3) a Settings UI field to enter the
  `elevenlabs_API_key`; (4) populate generated-asset V-A (currently 0/0) if V-A nearest
  match over generated assets is ever wanted; (5) re-verify ElevenLabs
  endpoints/params/pricing/terms before shipping.
- **Tests added:**
  `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/AmbienceGenerationTest.java`
  — **pure JVM unit** (8 tests: buildPrompt fantasy-flavored+atmosphere+instrumental,
  buildPrompt sci-fi-flavored, buildPrompt null/blank tolerance; music-compose JSON shape
  incl. `force_instrumental:true`+`music_length_ms`; SFX JSON shape `text`+`duration_seconds`;
  dedup false on GENERATED match; dedup true on no-match/diff-level/diff-effect/empty/null;
  dedup true when only a BUNDLED match exists). Run with
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests
  com.nimbusbg.audiobookcanvas.data.repository.AmbienceGenerationTest --console=plain`.
  All 8 GREEN. The HTTP/file/DB glue is NOT unit-tested (no network in tests, per task) —
  compile-gate only; NEEDS DEVICE VERIFICATION of a real generation+cache round-trip with
  a valid BYO key.
- **Build/test status at handoff:** `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL;
  `:app:testDebugUnitTest` (full suite) BUILD SUCCESSFUL (new 8 tests green, no
  regressions). No build.gradle changes. Source touched: new
  `data/network/ElevenSfxRequest`, `data/network/ElevenMusicComposeRequest`,
  `data/repository/AmbienceGenerationRepository` (+ the new unit test); + index.md,
  handoff.md. **Phase D complete — this closes the WHOLE soundscape effort.**

### Post-effort fix — decouple scene detection from NER — Closed
- **Why:** on-device testing showed `NER error: timeout`. Task 10 had folded the `scenes`
  array into the NER completion, so a single gpt-5.4 reasoning response routinely exceeded
  the 60s OkHttp read timeout, stalling the sequential driver. (Also raised readTimeout
  60s→180s + connectTimeout 2s→15s in `OkHttpSingleton`.)
- **Outcome:** scene detection is now its OWN call, chosen by API-key presence:
  - NER reverted to lean `CharacterLinesResponseSchema` (no scenes, no scene prompt).
  - New `GptApiRepository.detectScenes(text, prev, openSceneHint, tag, listener)` +
    `SceneDetectionResponseSchema` (scenes-only; same scene item shape `LlmSceneAnalyzer`
    parses). New `GptApiRepository.hasApiKey()`.
  - `ProcessTextFileViewModel.runSceneDetection`: key present → LLM `detectScenes` →
    `persistLlmScenes` (reuses parseChunkScenes+carryForward, advances `openScene`);
    no key → `persistOnDeviceScenes` (offline `OnDeviceSceneAnalyzer` over the chunk,
    offsets shifted by `block.start_offset`, persisted as `"on_device"`). Both best-effort
    and advance the chunk even on scene failure.
  - Deleted dead `SceneAwareNerResponseSchema`.
- **Gotchas:** on-device path is per-chunk (no cross-chunk carry-forward — LLM-only);
  on-device drafts are chunk-RELATIVE offsets → MUST shift by `block.start_offset`.
- **Tests:** new `SceneDetectionResponseSchemaTest` (3 pure) green; full unit suite green;
  Task 10 pure scene tests still pass (they use raw JSON envelopes, not the schema class).
