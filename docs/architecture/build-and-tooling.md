# Build, Config & Tooling

This document describes how Audiobook Canvas is built, configured at runtime, and what auxiliary (non-app) tooling lives in the repo. It is the reference for the Gradle toolchain, dependency catalog, JDK requirements, runtime configuration (API key + endpoints), and the BMAD agent scaffolding that is *not* part of the shipped app.

## Responsibilities

- Define the Android/Gradle build: plugin versions, SDK levels, Java source level, dependencies.
- Document the exact commands to compile and assemble the app, including the JDK pitfall.
- Capture runtime configuration that lives outside source (OpenAI API key, endpoints, prompts).
- Delineate what in the repo is *app* vs. *agent tooling* (BMAD/Cursor/Codex artifacts).

## Key types & files

| File | Role | Path |
|------|------|------|
| Root build script | Declares plugin versions (`apply false`) | `build.gradle` |
| App module build script | SDK levels, `compileOptions`, dependency list | `app/build.gradle` |
| Settings | Repositories (incl. JitPack), module include | `settings.gradle` |
| Gradle properties | JVM args, AndroidX flags, `buildconfig` toggle | `gradle.properties` |
| Wrapper config | Gradle distribution version | `gradle/wrapper/gradle-wrapper.properties` |
| Manifest | Permissions, Application class, single Activity | `app/src/main/AndroidManifest.xml` |
| SDK location | `sdk.dir` (NOT in VCS) | `local.properties` |
| User-facing strings + endpoints | OpenAI endpoint URLs, prompts | `app/src/main/res/values/strings.xml` |

## How it works / data flow

### Toolchain versions (verified against source)

- **Gradle wrapper**: `gradle-8.9-bin.zip` (`gradle/wrapper/gradle-wrapper.properties:3`).
- **Android Gradle Plugin (AGP)**: `8.6.0` (`build.gradle:3-4`). **Must stay ≥ 8.6.0** — required by `compileSdk 35` and the navigation/lifecycle deps.
- **Kotlin Android plugin**: `1.8.10` applied (`build.gradle:6`) — but **all source is Java**; the plugin is applied without any Kotlin sources.
- **Navigation SafeArgs**: `2.5.3` (`build.gradle:5`).
- **SDK levels** (`app/build.gradle`): `compileSdk 35`, `minSdk 29`, `targetSdk 33`.
- **Java source/target**: `VERSION_11` (`app/build.gradle:27-30`).
- **App identity**: `applicationId "com.nimbusbg.audiobookcanvas"`, `versionCode 1`, `versionName "1.0.0"`.
- **Build features**: `viewBinding true` **and** `dataBinding.enabled = true` (both on).

### JDK pitfall and build commands

The `java` on `PATH` is JDK 1.8 and is **too old** for this Gradle. Use the JDK 21 bundled with Android Studio (`F:\Programs\Android Studio\jbr`). From the repo root in Git Bash:

```bash
# Fast Java-only validation (~14s warm)
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain

# Full debug APK
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew assembleDebug --console=plain

# Single instrumented test
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests <ClassName>
```

The Android SDK lives at `F:\Programs\Android_SDK`, configured via `local.properties` (`sdk.dir`, not committed).

```mermaid
flowchart LR
    Dev["Developer / Git Bash"] -->|"JAVA_HOME = Android Studio JBR 21"| GW["gradlew 8.9"]
    GW --> AGP["AGP 8.6.0"]
    AGP -->|compileSdk 35| APK["Debug APK / compiled classes"]
    SDK["Android SDK at F:/Programs/Android_SDK"] -.->|"local.properties sdk.dir"| AGP
    APK --> Run["Install on minSdk 29+ device"]
```

### Dependency catalog (from `app/build.gradle:39-79`)

| Area | Artifact(s) |
|------|-------------|
| Room | `room-runtime:2.5.1`, `room-compiler:2.5.1` (annotationProcessor), `room-common:2.4.2` |
| Lifecycle / LiveData | `lifecycle-livedata-ktx:2.6.1`, `lifecycle-viewmodel-ktx:2.6.1`, `lifecycle-viewmodel:2.6.1`, `lifecycle-livedata:2.6.1`, `lifecycle-compiler:2.6.1`, `lifecycle-extensions:2.2.0` |
| Navigation | `navigation-fragment-ktx:2.9.8`, `navigation-ui-ktx:2.9.8`, **and** `navigation-fragment:2.3.5`, `navigation-ui:2.3.5` |
| HTTP | `okhttp:4.11.0`, `com.android.volley:volley:1.2.1` |
| JSON | `gson:2.10.1` |
| Audio mixing | `com.github.ZeroOneZeroR:android_audio_mixer:v1.1` (JitPack) |
| UI | `material:1.9.0`, `appcompat:1.6.1`, `cardview:1.0.0`, `recyclerview:1.2.1`, `constraintlayout:2.1.4`, `preference:1.2.0`, `legacy-support-v4:1.0.0` |
| Test | `junit:4.13.2`, `androidx.test.ext:junit:1.1.5`, `espresso-core:3.5.1`, `core-testing:2.2.0` |

`settings.gradle` declares `RepositoriesMode.FAIL_ON_PROJECT_REPOS` with `google()`, `mavenCentral()`, and `maven { url 'https://jitpack.io' }` (the last is required for `android_audio_mixer`).

### Runtime configuration

- **OpenAI API key**: read from `SharedPreferences` under key `openai_API_key`, set by the user in the in-app Settings screen. **There is no key in source.**
- **Endpoints & prompts**: `app/src/main/res/values/strings.xml` holds `openai_completions_endpoint`, `openai_speech_endpoint`, and the user-facing prompt strings.
- **Model IDs**: hardcoded in `GptApiRepository` (a fine-tuned `ft:gpt-4o-...` model for NER, a `gpt-4o-...` model for language detection). See [Network Layer](network-layer.md).
- **Manifest** declares three permissions: `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `INTERNET`; the Application class `.MyAudiobookCanvasApplication`; and a single launcher Activity `.views.MainActivity`.

## Conventions & patterns

- Always build with the Android Studio JDK 21 via `JAVA_HOME`, never the PATH `java`.
- Keep AGP ≥ 8.6.0 if you touch the build files.
- New OpenAI endpoints/prompts go in `strings.xml`, never hardcoded in Java.
- `gradle.properties` enables `android.defaults.buildfeatures.buildconfig=true`, `android.nonTransitiveRClass=true`, `android.nonFinalResIds=false`; daemon runs with `-Xmx2048m`.

## Interactions / dependencies

- The build wires Room codegen (annotation processors) used by [Data Persistence](data-persistence.md).
- The `android_audio_mixer` JitPack dependency is consumed by [Audio Pipeline](audio-pipeline.md).
- Runtime OpenAI config feeds the [Network Layer](network-layer.md).

## Gotchas & tech debt

- **`MyAudiobookCanvasApplication` is an empty stub** — `onCreate` does no initialization beyond `super.onCreate()`. No process-wide setup happens here; singletons self-initialize lazily (see [Concurrency & Async Model](concurrency-and-async.md)).
- **Duplicate/conflicting Navigation deps**: both the `2.9.8` `-ktx` artifacts and the older `2.3.5` non-ktx artifacts are declared. Gradle will resolve to the highest, but the explicit `2.3.5` lines are misleading and should be removed.
- **`com.android.volley:volley:1.2.1` is declared but the active HTTP path is OkHttp** (`OkHttpSingleton`). Volley appears unused/legacy.
- **`lifecycle-extensions:2.2.0` is long-deprecated** and pulls in stale transitive lifecycle artifacts.
- **Room version skew**: `room-common:2.4.2` is pinned older than `room-runtime`/`room-compiler:2.5.1`.
- **Both `viewBinding` and `dataBinding` are enabled** — pick one to reduce build cost.
- `versionCode` is still `1` / `versionName "1.0.0"` — release plumbing is untouched (`minifyEnabled false`).
- The Room DB uses `fallbackToDestructiveMigration` — schema changes wipe data; see [Data Persistence](data-persistence.md).

### Non-app tooling in the repo (do not confuse with the app)

`.bmad-core/`, `AGENTS.md`, `.cursor/rules/`, and `web-bundles/` are the **BMAD-METHOD** agent framework (for Codex/Cursor). They are auto-generated and **not part of the app**. In particular, **do not hand-edit `AGENTS.md`**. `docs/superpowers/plans/` holds planning documents, also not shipped code.

## Related docs

- [System Overview & Pipeline](overview.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Data Persistence (Room)](data-persistence.md)
