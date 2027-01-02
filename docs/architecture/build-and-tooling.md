# Build, Config & Tooling

This document describes how Audiobook Canvas is built, configured at runtime, and what auxiliary (non-app) tooling lives in the repo. It is the reference for the Gradle toolchain, dependency catalog, JDK requirements, runtime configuration (API key + endpoints + model IDs), the foreground-service/permission setup, and the BMAD agent scaffolding that is *not* part of the shipped app.

## Responsibilities

- Define the Android/Gradle build: plugin versions, SDK levels, Java source level, dependencies.
- Document the exact commands to compile and assemble the app, including the JDK pitfall.
- Capture runtime configuration that lives outside source (OpenAI/ElevenLabs API keys, endpoints, prompts, model IDs).
- Delineate what in the repo is *app* vs. *agent tooling* (BMAD/Cursor/Codex artifacts).

## Key types & files

| File | Role | Path |
|------|------|------|
| Root build script | Declares plugin versions (`apply false`) | `build.gradle` |
| App module build script | SDK levels, `compileOptions`, Room schema arg, dependency list | `app/build.gradle` |
| Settings | Repositories (incl. JitPack), module includes (`:app`, `:kittentts`, `:bgtts`, `:soundgen`, the never-shipped `:llamaspike` and `:sa3spike`, and the never-shipped `:npuspike` only where its native half is built) | `settings.gradle` |
| KittenTTS 2 engine library | NDK/CMake native build (llama.cpp LM + ONNX decoder), CPU gate, decoder conversion tools | `kittentts/` ([README](../../kittentts/README.md)) |
| Bulgarian voice engine library | bgmtts2: Java frontend port + a small JNI ONNX runner, parity fixtures and their generators | `bgtts/` ([README](../../bgtts/README.md)) |
| Sound-generation engine library | Stable Audio 3 small-sfx on LiteRT (pure Java + LiteRT's prebuilt natives; no NDK build of its own) | `soundgen/` ([README](../../soundgen/README.md)) |
| Gradle properties | JVM args, AndroidX flags, `buildconfig` toggle | `gradle.properties` |
| Wrapper config | Gradle distribution version | `gradle/wrapper/gradle-wrapper.properties` |
| Manifest | Permissions, foreground service, Application class, single Activity | `app/src/main/AndroidManifest.xml` |
| Exported Room schemas | Versioned schema JSON (committed) | `app/schemas/<dbFqcn>/{6,7,8}.json` |
| SDK location | `sdk.dir` (NOT in VCS) | `local.properties` |
| User-facing strings + endpoints | OpenAI/ElevenLabs endpoint URLs, prompts | `app/src/main/res/values/strings.xml` |

## How it works / data flow

### Toolchain versions (verified against source)

- **Gradle wrapper**: `gradle-8.10.2-bin.zip` (`gradle/wrapper/gradle-wrapper.properties:3`).
- **Android Gradle Plugin (AGP)**: `8.8.0` (`build.gradle:3-4`). **Must stay ≥ 8.6.0** — required by `compileSdk 35` and the navigation/lifecycle deps.
- **Kotlin Android plugin**: `1.8.10` applied (`build.gradle:6`) — but **all source is Java**; the plugin is applied without any Kotlin sources.
- **Navigation SafeArgs**: `2.5.3` (`build.gradle:5`).
- **SDK levels** (`app/build.gradle:9-14`): `compileSdk 35`, `minSdk 29`, `targetSdk 33`.
- **Java source/target**: `VERSION_11` (`app/build.gradle:33-36`).
- **App identity**: `applicationId "com.nimbusbg.audiobookcanvas"`, `versionCode 1`, `versionName "1.0.0"`.
- **Build features**: `viewBinding true` **and** `dataBinding.enabled = true` (both on); `testOptions.unitTests.includeAndroidResources = true` so Robolectric unit tests can read resources.
- **Room schema export**: `room.schemaLocation = "$projectDir/schemas"` (`app/build.gradle:20-24`); `exportSchema = true` on the `@Database`. Versioned JSON (`6/7/8.json`) is committed under `app/schemas/` for migration validation.

### JDK pitfall and build commands

The `java` on `PATH` is JDK 1.8 and is **too old** for this Gradle. Use the JDK 21 bundled with Android Studio (`F:\Programs\Android Studio\jbr`). From the repo root in Git Bash:

```bash
# Fast Java-only validation (~14s warm)
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain

# Unit tests (JUnit + Robolectric + Room annotation processor)
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain

# Full debug APK
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew assembleDebug --console=plain

# Release gate: lint's fatal checks. assembleRelease runs it; no debug task does,
# so a resource mistake (e.g. a dimen declared only under values-w840dp) shows up here first
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:lintVitalRelease --console=plain

# Single instrumented test (e.g. Room MigrationTest — needs a device/emulator)
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests <ClassName>
```

The Android SDK lives at `F:\Programs\Android_SDK`, configured via `local.properties` (`sdk.dir`, not committed).

```mermaid
flowchart LR
    Dev["Developer / Git Bash"] -->|"JAVA_HOME = Android Studio JBR 21"| GW["gradlew 8.10.2"]
    GW --> AGP["AGP 8.8.0"]
    AGP -->|compileSdk 35| APK["Debug APK / compiled classes"]
    SDK["Android SDK at F:/Programs/Android_SDK"] -.->|"local.properties sdk.dir"| AGP
    APK --> Run["Install on minSdk 29+ device"]
```

### Dependency catalog (from `app/build.gradle:50-98`)

| Area | Artifact(s) |
|------|-------------|
| Room | `room-runtime:2.5.1`, `room-compiler:2.5.1` (annotationProcessor), `room-testing:2.5.1` (androidTest), `room-common:2.4.2` |
| Lifecycle / LiveData | `lifecycle-livedata-ktx:2.6.1`, `lifecycle-viewmodel-ktx:2.6.1`, `lifecycle-viewmodel:2.6.1`, `lifecycle-livedata:2.6.1`, `lifecycle-compiler:2.6.1`, `lifecycle-extensions:2.2.0` |
| Navigation | `navigation-fragment-ktx:2.9.8`, `navigation-ui-ktx:2.9.8`, **and** `navigation-fragment:2.3.5`, `navigation-ui:2.3.5` |
| HTTP | `okhttp:4.11.0`, `com.android.volley:volley:1.2.1` (legacy/unused) |
| JSON | `gson:2.10.1` |
| **Document ingestion** | `org.jsoup:jsoup:1.17.2` (EPUB/HTML parsing), `com.tom-roush:pdfbox-android:2.0.27.0` (PDF text), `org.apache.commons:commons-text:1.12.0` (DOCX/text cleanup) |
| **Tokenisation** | `com.knuddels:jtokkit:1.1.0` (GPT token counting for chunk sizing) |
| UI | `material:1.14.0` (Material 3 Expressive themes for Views), `appcompat:1.6.1`, `cardview:1.0.0`, `recyclerview:1.2.1`, `constraintlayout:2.1.4`, `preference:1.2.0`, `legacy-support-v4:1.0.0` |
| **Playback** | `androidx.media3:media3-exoplayer:1.5.1`, `media3-session:1.5.1` (background audiobook player — `PlaybackService`; playback only, the bake stays raw `MediaCodec`/`MediaMuxer`) |
| **On-device TTS** | `com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.1` (Supertonic; also ships the `libonnxruntime.so` 1.28.2 that `:kittentts` reuses), `commons-compress:1.27.1`, `project(':kittentts')` (KittenTTS 2), `project(':bgtts')` (bgmtts2, Bulgarian) |
| **On-device sound generation** | `project(':soundgen')`, which exports `com.google.ai.edge.litert:litert:2.4.1` as `api` with Play `ai-delivery` excluded (models are opened from file paths; `ai-delivery` would add asset-delivery, WorkManager and a boot receiver). LiteRT's natives are packaged for the ABIs `:app`'s `abiFilters` allow and share the process with sherpa-onnx's and `libkittenjni` |
| Test | `junit:4.13.2`, `robolectric:4.11.1` (`testImplementation`), `androidx.test:core:1.5.0`, `androidx.arch.core:core-testing:2.2.0`, `androidx.test.ext:junit:1.1.5`, `espresso-core:3.5.1` |

`settings.gradle` declares `RepositoriesMode.FAIL_ON_PROJECT_REPOS` with `google()`, `mavenCentral()`, and `maven { url 'https://jitpack.io' }` (kept although the former `android_audio_mixer` JitPack dependency is removed — audio decode/mix/encode is all platform `MediaCodec`/`MediaMuxer` now).

> **No DOCX-specific heavyweight library** (e.g. Apache POI) is on the classpath — DOCX extraction is done by reading the `.docx` zip's `word/document.xml` directly (jsoup/commons-text), keeping the APK small. See `DocxFileRepository` in the [Repository Layer](repository-layer.md).

### Native code: the `:kittentts` module

`:kittentts` is the only module with native code of its own (see its [README](../../kittentts/README.md)). It needs NDK `27.2.12479018` + CMake `3.22.1` from the SDK and network on the first configure (FetchContent pulls kitten-tts-2-cpp and three ONNX Runtime C API headers, all pinned by commit/sha256). It builds arm64-v8a only with `-march=armv8.6-a+dotprod+i8mm+fp16`, links NO ONNX Runtime (it `dlopen`s sherpa-onnx's copy) and has no PyTorch. `app/build.gradle` sets the same `ndkVersion` so AGP can strip the library's debug symbols. The decoder `.onnx` is produced on a PC by `kittentts/tools/` and never committed (`*.onnx`, `*.onnx.data` gitignored).

`:bgtts` has a small native library too (`libbgttsjni.so`, see its [README](../../bgtts/README.md)). It is a generic ONNX tensor runner that `dlopen`s the same sherpa-onnx ONNX Runtime and compiles against the ORT headers vendored in `:kittentts` (one copy, the same SHA-256 pins). It is plain C++17 with no `-march` flags, so it has no CPU gate. It is built for arm64-v8a and x86_64 with `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES` (16 KB-aligned) and needs no network to configure. Its three graphs are downloaded in-app and never committed. Its Java frontend's parity tests (`./gradlew :bgtts:testDebugUnitTest`) replay fixtures generated from the Python package.

`:llamaspike` (debug builds only, see its [README](../../llamaspike/README.md)) builds upstream llama.cpp the same way. Its build for the phone's AI chip needs Qualcomm's Hexagon SDK and so runs outside Gradle: `llamaspike/chip/build.sh` writes `llamaspike/chip/out/` (git-ignored). When that folder exists, a debug APK carries those libraries, is packaged with `useLegacyPackaging` (the chip's driver opens its libraries by path) and offers the Settings switch "Use the phone's AI chip". A checkout without it builds as before, processor only.

### Runtime configuration

- **OpenAI API key**: read from `SharedPreferences` under key `openai_API_key`, set by the user in the in-app Settings screen. **There is no key in source.** The same key gates the optional LLM scene-analysis and ElevenLabs ambience-generation paths.
- **Endpoints & prompts**: `app/src/main/res/values/strings.xml` holds `openai_completions_endpoint`, `openai_speech_endpoint`, and the user-facing prompt strings.
- **Model IDs**: hardcoded in `GptApiRepository` — **`gpt-6.2-sol`** for both NER and language detection (a *reasoning* model, so requests use `reasoning_effort` + `max_completion_tokens`, not the classic sampling params), and `tts-1` for speech. See [Network Layer](network-layer.md).
- **Manifest** (`app/src/main/AndroidManifest.xml`) declares:
  - **Permissions**: `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `INTERNET`, plus (for the long processing pass) `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK`, `POST_NOTIFICATIONS`, and (for the player) `FOREGROUND_SERVICE_MEDIA_PLAYBACK`.
  - **Foreground services**: `.services.ProcessingService` (`exported=false`, `foregroundServiceType="dataSync"`) — keeps NER/synthesis alive with the screen off and posts a live progress notification (see [ViewModel Layer](viewmodel-layer.md) / [Concurrency & Async Model](concurrency-and-async.md)) — and `.services.PlaybackService` (`exported=false`, `foregroundServiceType="mediaPlayback"`, Media3 `MediaSessionService` intent-filter) — the background audiobook player (see [Audio Pipeline](audio-pipeline.md)).
  - The Application class `.MyAudiobookCanvasApplication` and a single launcher Activity `.views.MainActivity`.

## Conventions & patterns

- Always build with the Android Studio JDK 21 via `JAVA_HOME`, never the PATH `java`.
- Keep AGP ≥ 8.6.0 if you touch the build files.
- New OpenAI endpoints/prompts go in `strings.xml`, never hardcoded in Java.
- A new entity/migration must keep `exportSchema` happy: commit the new `app/schemas/<n>.json` and match SQL defaults with entity `@ColumnInfo(defaultValue=…)` (see [Data Persistence](data-persistence.md)).
- `gradle.properties` enables `android.defaults.buildfeatures.buildconfig=true`, `android.nonTransitiveRClass=true`, `android.nonFinalResIds=false`; daemon runs with `-Xmx2048m`.

## Interactions / dependencies

- The build wires Room codegen (annotation processors) + schema export used by [Data Persistence](data-persistence.md).
- The document-ingestion libs (`jsoup`, `pdfbox-android`, `commons-text`, `jtokkit`) feed the import repositories in the [Repository Layer](repository-layer.md).
- Runtime OpenAI/ElevenLabs config feeds the [Network Layer](network-layer.md).

## Gotchas & tech debt

- **`MyAudiobookCanvasApplication` is an empty stub** — `onCreate` does no initialization beyond `super.onCreate()`. No process-wide setup happens here; singletons self-initialize lazily (see [Concurrency & Async Model](concurrency-and-async.md)).
- **Duplicate/conflicting Navigation deps**: both the `2.9.8` `-ktx` artifacts and the older `2.3.5` non-ktx artifacts are declared. Gradle resolves to the highest, but the explicit `2.3.5` lines are misleading and should be removed.
- **`com.android.volley:volley:1.2.1` is declared but the active HTTP path is OkHttp** (`OkHttpSingleton`). Volley appears unused/legacy.
- **`lifecycle-extensions:2.2.0` is long-deprecated** and pulls in stale transitive lifecycle artifacts.
- **Room version skew**: `room-common:2.4.2` is pinned older than `room-runtime`/`room-compiler:2.5.1`.
- **Both `viewBinding` and `dataBinding` are enabled** — pick one to reduce build cost.
- `versionCode` is still `1` / `versionName "1.0.0"` — release plumbing is untouched (`minifyEnabled false`, no R8/ProGuard rules for the new reflection-using libs).
- **Bundled ambience inflates the APK** — `app/src/main/assets/ambience/bed/` is ~17 MB of CC0 loops; the licensing of the redistributed clips is asserted, not independently verified (see `docs/soundscape-implementation/AMBIENCE_MANIFEST.md`).
- The migration chain starts at `2→3`, so a true v1 install still hits the destructive fallback — see [Data Persistence](data-persistence.md).

### Non-app tooling in the repo (do not confuse with the app)

`.bmad-core/`, `AGENTS.md`, `.cursor/rules/`, and `web-bundles/` are the **BMAD-METHOD** agent framework (for Codex/Cursor). They are auto-generated and **not part of the app**. In particular, **do not hand-edit `AGENTS.md`**. `docs/superpowers/plans/` and `docs/soundscape-implementation/` hold planning/TDD documents, also not shipped code.

## Related docs

- [System Overview & Pipeline](overview.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Data Persistence (Room)](data-persistence.md)
</content>
