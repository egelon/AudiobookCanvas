# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## DOX framework — the CLAUDE.md contract-doc rail

This repo uses a **DOX** documentation hierarchy in **claude mode**: nested `CLAUDE.md` files are binding, local work contracts for their subtree, and Claude Code auto-loads each one when reading files under it. This root CLAUDE.md hosts the DOX **root rail**. (The root `AGENTS.md` is auto-generated BMAD output — gitignored, not part of DOX, never hand-edit it; see "Other tooling" below.)

**Read before editing:** nested contract docs load automatically as you work in their subtree — treat whatever loads as binding. If docs conflict, the closer doc controls local details, but no child may weaken DOX.

**Update after editing:** every meaningful change needs a DOX pass before the task is done. Update the closest owning contract doc (and any affected parent/child + their Child DOX Index) when a change affects purpose, scope, ownership, durable structure, contracts, workflows, required inputs/outputs/constraints/artifacts, or a durable user preference. Delete stale or contradictory text immediately. **Contracts, not inventories** — never enumerate files/classes `ls` can produce.

**Child DOX Index** (top-level contract docs):

- [`app/CLAUDE.md`](app/CLAUDE.md) — the Android application module: all Java source, resources, tests, build config
- [`docs/CLAUDE.md`](docs/CLAUDE.md) — architecture, soundscape-implementation, and planning documentation set
- [`tools/soundscape/CLAUDE.md`](tools/soundscape/CLAUDE.md) — standalone Python ambience-bundle generator (separate from the app; licensing-gated)
- [`tools/llm_extraction/README.md`](tools/llm_extraction/README.md) — dev-PC lab that decomposes the gpt-5.4 chunk extraction into small passes for the local Gemma-4-E4B model (LM Studio), scored against the app's stored gpt-5.4 output and, for speakers, against PDNC's human labels; book text and runs are gitignored, prompts + ledger are tracked
- [`kittentts/README.md`](kittentts/README.md) — RELEASE Gradle library: the KittenTTS 2 voice engine (NDK/CMake llama.cpp speech LM + ONNX decoder on the APK's sherpa-onnx ONNX Runtime; no PyTorch). arm64 only and CPU-gated — its native library must never load before `KittenSupport.isDeviceSupported()` passes; the decoder `.onnx` is never committed
- [`soundgen/README.md`](soundgen/README.md) — RELEASE Gradle library: the sound-effect generation engine (Stable Audio 3 small-sfx text-to-audio on the phone CPU via the official LiteRT rung models, a 1:1 Java port of Stability's `optimized/tflite` runtime, plus its pure-Java tokenizer). Batches run stage-major, one model resident at a time; arm64 only; the engine must stay 1:1 with the PC mirror in `sa3spike/pc_reference`; model files are never committed
- [`sa3spike/README.md`](sa3spike/README.md) — STANDALONE SPIKE APP (own package, never shipped, nothing in `:app` references it): the on-device test harness for `:soundgen` (generate, PARITY, play), plus the PC reference mirror for parity. Models are side-loaded, never committed
- [`llamaspike/README.md`](llamaspike/README.md) — DEBUG-ONLY Gradle library: upstream llama.cpp behind a small JNI surface, for testing on-device text LLMs (GGUF) against the real extraction request. `debugImplementation` only — never ships; same CPU gate as `:kittentts`; GGUF models are side-loaded, never committed

## Architecture reference — load this before reasoning about the app's architecture

**Whenever you need to reference, explain, or change anything that depends on the app's architecture, first load the architecture index — [`docs/architecture/index.md`](docs/architecture/index.md) — then follow the link to the relevant document and read that file before relying on it.** The index is the map; each linked document is the authoritative, source-grounded deep dive (file/line references, Mermaid diagrams, and known gotchas) for one layer or concern:

- [System Overview & Pipeline](docs/architecture/overview.md) · [Presentation Layer](docs/architecture/presentation-layer.md) · [ViewModel Layer](docs/architecture/viewmodel-layer.md) · [Repository Layer](docs/architecture/repository-layer.md)
- [Data Persistence (Room)](docs/architecture/data-persistence.md) · [Network Layer (OpenAI)](docs/architecture/network-layer.md) · [Audio Pipeline](docs/architecture/audio-pipeline.md) · [Concurrency & Async Model](docs/architecture/concurrency-and-async.md) · [Build, Config & Tooling](docs/architecture/build-and-tooling.md)

The `## Architecture` summary below is a quick orientation only — defer to the docs for detail, and keep them in sync when the architecture changes.

## Deferred / future work

[`future-edits.md`](future-edits.md) (repo root) collects changes we've **deliberately deferred** — ideas considered worth doing later, each with why it's a good fit and why we chose the simpler current approach for now. Consult it before re-deciding one of those trade-offs (e.g. OpenAI background mode vs. the current synchronous-call-with-timeout), and add an entry there when you postpone a considered improvement rather than losing the reasoning.

## What this is

Audiobook Canvas is an Android app (package `com.nimbusbg.audiobookcanvas`) that turns an imported book into a multi-voice audiobook. The pipeline: import a book file (TXT/EPUB/PDF/DOCX) → detect language via OpenAI → chunk text into blocks → for each block, run Named Entity Recognition (via `gpt-6.2-sol`) to split lines into per-character dialogue/narration → assign a TTS voice per character → synthesize each line to a `.wav` → stitch lines into a per-scene audiobook page → optionally mix a scene-aware soundscape (ambience beds + one-shots) underneath, from pre-made sound packs or generated on the phone.

Despite the `org.jetbrains.kotlin.android` plugin being applied, **all source is Java** (Java 11 source level).

## Build & run

The `java` on PATH is JDK 1.8 and is too old for this Gradle. Use the JDK 21 bundled with Android Studio. From the repo root (Git Bash):

```bash
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain   # fast Java-only validation (~14s warm)
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew assembleDebug --console=plain                     # full debug APK
```

- Android SDK lives at `F:\Programs\Android_SDK`, configured in `local.properties` (`sdk.dir`, not in VCS).
- Gradle wrapper 8.10.2, AGP 8.8.0, `compileSdk 35`, `minSdk 29`, `targetSdk 33`. (AGP must stay ≥ 8.6.0 — required by `compileSdk 35` and by the `navigation`/`lifecycle` deps.)
- Tests: a real suite exists — ~90 JUnit/Robolectric unit classes under `test/` (analysis parsers, ingestion/DRM, util, repositories) and 6 instrumented classes under `androidTest/` (incl. `MigrationTest`, `SoundGenCoexistenceTest`). Run units: `./gradlew :app:testDebugUnitTest`; single instrumented test: `./gradlew :app:connectedDebugAndroidTest --tests <ClassName>`.

## Runtime configuration

The user's **OpenAI API key** is read from `SharedPreferences` (`openai_API_key`), set via the in-app Settings screen — there is no key in source. Settings → Book analysis can instead pick a free cloud model on the user's OWN account (Nemotron via "Connect OpenRouter", or the user's Gemini key), which runs the lab's multi-pass chain ported to Java (`data/extraction/`; contract in the data-layer CLAUDE.md). OpenAI endpoints and the user-facing prompts/strings live in `app/src/main/res/values/strings.xml` (`openai_completions_endpoint`, `openai_speech_endpoint`). The NER and language-detection model IDs are hardcoded in `GptApiRepository` (both use `gpt-6.2-sol`, the constant `GptApiRepository.TEXT_MODEL`). Because `gpt-6.2-sol` is a reasoning model, requests set `reasoning_effort` + `max_completion_tokens` instead of the classic sampling params (`temperature`/`top_p`/`frequency_penalty`/`presence_penalty`/`max_tokens`), which it rejects — see `GptChatRequest`.

## Architecture

> **This is a summary.** The authoritative per-layer deep dives live in [`docs/architecture/`](docs/architecture/index.md) — load the index and follow the relevant link before relying on architectural detail.

MVVM with Android Architecture Components. Layers under `com.nimbusbg.audiobookcanvas`:

- **`views/`** — `MainActivity` (single activity) + Fragments driven by the Navigation component (`res/navigation/nav_graph.xml`). Screen flow: `ProjectListFragment` → `NewProjectFragment` → `TextChunkingFragment` → `TextPreparationFragment` → `CharacterLinesFragment`; `ProjectSetupFragment` and `CharacterSettingsFragment` branch off for editing an existing project's metadata and per-character voices. `PlayerFragment` (off `ProjectSetupFragment`'s **Open Audiobook**) is the audiobook player — a thin `MediaController` UI over the background Media3 `PlaybackService` (`services/`), which plays the baked block pages in text order with a media notification (custom ±10s / X-to-stop buttons) and per-project resume points (`util/PlaybackPositionStore`).
- **`viewmodels/`** + **`viewmodelfactories/`** — each non-trivial Fragment has an `AndroidViewModel` constructed by a matching factory (factories exist because the ViewModels take constructor args like `textblockId`/`projectId`). ViewModels own the repositories and orchestrate the async work. `CharacterLinesViewModel` is the heart of the audio-generation pipeline.
- **`data/repository/`** — the real logic lives here:
  - `AudiobookRepository` — single facade over all Room DAOs; every DB write runs on `AudiobookProjectDatabase.databaseWriteExecutor` and reports back through a listener. It does NOT purge TTS clips on writes: per-line clips are content-addressed (the key covers engine, voice, language and exactly what the engine receives), so a stale-making write simply stops matching and `SceneAudioOrchestrator`'s orphan GC removes the file; `clearLineClipCache` is the one user-driven clear, of the open book's clips only (see the audio-pipeline doc). Deleting a project also removes its baked pages (app folder and the public Music copies), the line clips no other project needs and its generated sounds; the copy of the imported book stays, and a scene job still running for the deleted project publishes nothing and removes what it wrote (contract in the data-layer CLAUDE.md).
  - `TextFileRepository` — reads the uploaded file as raw bytes (UTF-8) to preserve line endings, splits it into speech/narration segments (`processText`), and combines segments into chunks bounded by the chunk size from Settings (tokens); a narration segment larger than a whole chunk is cut at its paragraphs (`util/SegmentCutter`), a dialogue span never. Note the dual strategy keyed on whether `dialogueStartChar == dialogueEndChar` (e.g. English quotes `“ ”` vs. Bulgarian em-dash `—`); the marks come from the language, and a quote-language text with none of them is read with straight quotes (contract in the data-layer CLAUDE.md). There is dead/experimental chunking code (`chunkFileData`, `sanitiseChunk`) kept around — prefer `GetSanitisedChunks` / `processText`.
  - `GptApiRepository` — builds and enqueues OpenAI requests (NER completion, language ID, TTS speech) via `OkHttpSingleton`. Responses come back through `ApiResponseListener`.
  - `TtsRepository` — on-device Android `TextToSpeech` path: filters voices to the book's `Locale`, synthesizes a line to a `.wav` file. `LocalTtsRepository` — on-device NEURAL path (Supertonic 3 via sherpa-onnx, model downloaded in-app by `SupertonicModelRepository`). `KittenTtsRepository` — on-device EXPRESSIVE path (KittenTTS 2 via `:kittentts`, English only, high-end CPUs only; model downloaded by `KittenModelRepository`; speaks each line's `[mood]` + performance markup). `SonioxTtsRepository` / `ElevenLabsTtsRepository` — the PREMIUM cloud engines (Soniox `tts-rt-v2`, ElevenLabs `eleven_v4`) on the user's own validated key, speaking each line's mood and performance events as the provider's tags. Which of the six engines voices a scene (Android / Supertonic / Kitten / OpenAI / Soniox / ElevenLabs) is the Settings "Voice engine" choice (`VoicePreferences.VoiceMode`), dispatched per line by `SceneAudioOrchestrator` (a not-ready on-device model falls back to Android for the job; a premium engine never falls back: no validated key, a rejected key, no credits or a line that still fails after its retries bakes no page and the scene's error names the provider). **Premium failures:** the failed scene STORES its error (`scene.last_error`, shown as the scene list's Failed row, cleared when its page is baked); an ACCOUNT-level failure (no validated key, rejected key, missing permission, no credits) also PAUSES that provider for the automatic path (`util/PremiumKeys`), so no scene that needs it is queued or sent automatically, while a one-off failure (a server error after retries) only fails its scene. The pause shows as a banner on the scene list and a line of the processing notification, and ends three ways: a manual Generate, a changed key, or a re-validated key (the last two resume the books with a failed scene). Contract in the data-layer CLAUDE.md.
  - `PageBakeRepository` — bakes a block's final page in ONE streaming pass with platform `MediaCodec`/`MediaMuxer` (no third-party audio library): decodes each per-line clip once, mixes the pre-rendered ambience bus (streamed via `WavStreamReader`) underneath at full narration loudness, and AAC-encodes the page once. `AmbienceRenderRepository` composes that ambience bus (scene-aligned beds + one-shots) as one page-length WAV; `PcmSupport` holds the shared decode/resample plumbing.
  - `SceneSoundSource` + `SoundGenRepository` + `BigModelGate` — the scene job's sound step. Settings → Soundscape → **Sound source** picks pre-made packs (the default) or on-device generation (Stable Audio 3 small-sfx via `:soundgen`; capable phones only, model downloaded in-app by `SoundGenModelRepository`). In generation mode each scene job first generates the sounds the BOOK does not have yet (one sound per book and cue key, reused by every scene; files under `filesDir/ambience_gen/<projectId>/`, rows are the project's `GENERATED` `ambienceAsset`s), then writes the scene's layers; a job that cannot generate uses the packs. Generation never runs beside the on-device analysis model or Kitten (`BigModelGate`), and automatic generation waits until the book's genre has settled (3 chunks). Contracts: the data-layer CLAUDE.md; map: the audio-pipeline doc.
  - `MediaStorageRepository` — file/folder management in app external storage and moving finished audio to the Music directory.
- **`data/local/`** — Room. `AudiobookProjectDatabase` (`version = 15`; additive migrations `MIGRATION_2_3`…`MIGRATION_10_11` written and guarded by `MigrationTest`. **Pre-release stance from v12 onward (v13 = the Phase-5 destructive cut; v14 = nullable `characterLine.mood`/`performance` for Kitten; v15 = nullable `scene.last_error`, the stored premium failure; neither has a migration):** schema changes deliberately ship WITHOUT new migrations — `fallbackToDestructiveMigration()` wipes dev installs; additive migrations become mandatory again at the first published release). Entities include `AudiobookProject`, `AppInfo`, `AudiobookData` (holds the detected language ISO code), `StoryCharacter`, `CharacterLine` (span-anchored to `BookSource` by byte offsets; FK → project), `LineTranslation` (per-line per-language overlay), `TextBlock`, `Scene`, `EditHistory` — see the data-persistence doc for the full 16. `relations/` holds Room `@Relation` POJOs (e.g. `ProjectWithMetadata`, `TextBlockWithData`, `MetadataWithCharacters`) and the DAOs are split per-relation. A `TextBlock`'s lifecycle is tracked by the `BlockState` enum (`NOT_REQUESTED → WAITING_RESPONSE → NOT_REVIEWED → REVIEWED`, plus `ERROR`).
- **`data/network/`** — Gson POJOs for OpenAI chat/TTS requests & responses, including the strict JSON-Schema response-format objects (`CharacterLinesResponseSchema`, `TextLanguageResponseSchema`, `LineProperties`, etc.) that force structured output from the model.
- **`data/listeners/`** — callback interfaces used to bridge background executors / OkHttp callbacks back to ViewModels (there is no RxJava/coroutines; concurrency is raw `ExecutorService` + listeners + `LiveData.postValue`).
- **`data/singletons/`** — `OkHttpSingleton`, `TtsSingleton` (process-wide shared clients).

### Key cross-cutting conventions

- **Async model:** repositories never block the caller. They run on a repository-owned `ExecutorService` (or OkHttp's dispatcher) and deliver results via a listener interface; ViewModels turn those into `LiveData`/`MutableLiveData` with `postValue`. Follow this pattern rather than introducing coroutines.
- **Language drives everything:** the detected ISO code (e.g. `en_US`, `bg_BG`) selects the dialogue start/end characters for chunking, the locale for on-device TTS voice filtering, and is stored on `AudiobookData`. `MetadataWithCharacters` exists specifically so character queries also carry the language code.
- **Per-line file naming:** audio file paths are derived deterministically from `projectID` / textblock id / line start index (e.g. `<projectID>_textBlock_<i>.wav`), so the page bake just globs matching files for an id.

## Other tooling in the repo

`.bmad-core/`, `AGENTS.md`, `.cursor/rules/`, and `web-bundles/` are the BMAD-METHOD agent framework (for Codex/Cursor) — they are not part of the app and are auto-generated; don't hand-edit `AGENTS.md`.
