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

_(no entries yet — Task 01 is first)_
