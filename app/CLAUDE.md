# app — Android application module

Local DOX contract (auto-loaded when working under `app/`). Rail: root [CLAUDE.md](../CLAUDE.md). Architecture deep-dives: [docs/architecture/index.md](../docs/architecture/index.md).

## Purpose

The single Android app module (`com.nimbusbg.audiobookcanvas`): imports a book (TXT/EPUB/PDF/DOCX) and turns it into a multi-voice audiobook with optional background music / ambience.

## Ownership

Everything under `app/` except the data layer (own contract, see index below). Bundled ambience under `src/main/assets/ambience/` is produced by [tools/soundscape](../tools/soundscape/CLAUDE.md) — its licensing gate applies.

## Local Contracts

- **All source is Java** (Java 11 level). No Kotlin, despite the applied Kotlin plugin.
- **MVVM:** non-trivial Fragments get an `AndroidViewModel` + matching factory (factories exist for constructor args like `projectId`/`textblockId`). ViewModels own repositories and orchestrate async work.
- **Async:** repository-owned `ExecutorService` + listener interfaces → `LiveData.postValue`. No RxJava/coroutines — match this pattern.
- **Language drives everything:** the detected ISO code (e.g. `en_US`, `bg_BG`) selects dialogue chars for chunking and the TTS locale filter; stored on `AudiobookData`.
- **Secrets:** the OpenAI key comes from `SharedPreferences` (`openai_API_key`) via Settings — never hardcode or log keys. Endpoints live in `res/values/strings.xml`.
- **Per-line file naming** is deterministic from `projectID`/textblock id/line start index — stitching globs by id; don't break the scheme.
- AGP must stay ≥ 8.6.0 (`compileSdk 35` + navigation/lifecycle floor).

## Work Guidance

- UI uses the Material 3 "Indigo" theme tokens (color/type/shape/spacing) — no ad-hoc values.

## Verification

- Fast check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`

## Child DOX Index

- [data/](src/main/java/com/nimbusbg/audiobookcanvas/data/CLAUDE.md) — the data layer: repositories, Room, OpenAI POJOs, scene/soundscape analysis
