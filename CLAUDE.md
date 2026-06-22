# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Architecture documentation

Architecture is documented inside the `doc/architecture/` folder. **Always read `doc/architecture/index.md` first whenever you need to reference anything related to architecture.** The index summarizes each architecture document and links to it; follow the links to read only the specific parts you currently need. This keeps you loading just the relevant slice of the architecture rather than all of it at once.

## What this is

Audiobook Canvas is a native Android app (Java, single module `app`) that turns a text file into a narrated audiobook: it chunks/sanitizes the text, uses OpenAI to identify which character speaks each line (NER), synthesizes speech (on-device `TextToSpeech`, OpenAI, or ElevenLabs), and mixes the per-line WAVs (plus optional background music) into a final audio file via the `android_audio_mixer` library.

## Build & run

The `java` on PATH is JDK 1.8, which is **too old** for this build (Gradle 8.10.2 / AGP 8.8.0). Use the JDK 21 bundled with Android Studio:

```bash
# Fast Java-only compile check (~14s warm) — use this to validate changes
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain

# Full debug APK
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew assembleDebug --console=plain
```

- `compileSdk`/`targetSdk` 33, `minSdk` 29, `sourceCompatibility` 11.
- Android SDK lives at `F:\Programs\Android_SDK`, set as `sdk.dir` in `local.properties` (not in VCS).
- View binding and data binding are both enabled; Navigation Safe Args generates `*Directions`/`*Args` classes from `nav_graph.xml`.
- Tests are only the generated stubs (`ExampleUnitTest`, `ExampleInstrumentedTest`) — there is no real test suite. Run unit tests with `./gradlew test`, instrumented with `./gradlew connectedAndroidTest`.

## Architecture

Single-Activity (`MainActivity`) + Navigation component MVVM. All code is under `app/src/main/java/com/nimbusbg/audiobookcanvas/`, layered as:

- **`views/`** — `MainActivity`, Fragments, and RecyclerView Adapters. UI only; observes `LiveData` and forwards user actions to the ViewModel.
- **`viewmodels/`** + **`viewmodelfactories/`** — `AndroidViewModel`s hold UI state and orchestrate repositories. ViewModels that need constructor args (IDs) are built through a matching factory in `viewmodelfactories/`.
- **`data/repository/`** — the work happens here. Repositories wrap Room, the network APIs, on-device TTS, media storage, and audio mixing.
- **`data/local/`** — Room: `entities/` (tables), `dao/`, and `relations/` (`@Relation` POJOs). DAOs are grouped by relation aggregate (e.g. `TextBlockWithDataDao`, `ProjectWithMetadataDao`) and use `@Transaction` queries returning the relation POJOs as `LiveData`.
- **`data/network/`** — Gson DTOs for the OpenAI and ElevenLabs request/response bodies (`Gpt*`, `Elevenlabs*`, `*ResponseSchema`).
- **`data/singletons/`** — `OkHttpSingleton` (separate tuned `OkHttpClient`s for the GPT vs ElevenLabs endpoints) and `TtsSingleton`.
- **`data/listeners/`** — callback interfaces (`ApiResponseListener`, `MixingProcessListener`, `Tts*Listener`, etc.). Async results flow back through these callbacks, not coroutines/RxJava.

### User flow (nav_graph.xml)
`ProjectListFragment` (start) → `NewProjectFragment` → `TextChunkingFragment` → `TextPreparationFragment` → `CharacterLinesFragment`; `ProjectSetupFragment` and `CharacterSettingsFragment` branch off for editing an existing project's voices. This sequence mirrors the production pipeline (chunk → recognize speakers → synthesize → mix).

### Things to know before changing code
- **Room DB is `version = 1` with `fallbackToDestructiveMigration()`** (`AudiobookProjectDatabase`). Any entity/schema change wipes the on-device database — there are no migrations. New DAOs must also be declared as abstract methods on `AudiobookProjectDatabase`.
- **Threading:** DB writes go through `AudiobookProjectDatabase.databaseWriteExecutor` (fixed 8-thread pool); network calls are async OkHttp; results surface via the `data/listeners` callbacks and `MutableLiveData`. Watch for ViewModel-scoped `LiveData` re-delivering its last value to a new view after rotation — `CharacterLinesViewModel` uses explicit one-shot boolean guards (`combineVoicesStarted`, `backgroundMusicStarted`) to avoid restarting long-running stitch/mix work.
- **API keys:** OpenAI key is read from `SharedPreferences` (`PreferenceManager`, key `openai_API_key`) set in `SettingsFragment`. Note: `ElevenlabsApiRepository` currently has a **hardcoded API key** — prefer moving it to preferences rather than adding more hardcoded secrets.
- **Two TTS paths:** on-device (`TtsRepository` + `TtsSingleton`) and network (`GptApiRepository`, `ElevenlabsApiRepository`). A user preference selects the network voice provider.

## Tooling note

This repo carries a BMAD-METHOD setup (`.bmad-core/`, `AGENTS.md`, `.claude/commands/BMad/`) for agent-driven workflows. It is documentation/process tooling for Codex/BMAD agents and is unrelated to the Android build — ignore it for normal app development.
