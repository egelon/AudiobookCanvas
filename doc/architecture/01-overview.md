# 01 — Architecture Overview

Audiobook Canvas is a **single-module native Android app** (Java, package root `com.nimbusbg.audiobookcanvas`) that turns a plain-text book into a multi-voice narrated audiobook. It is a thin-client app: persistence is local (Room/SQLite), and the "intelligence" (speaker recognition, optional speech synthesis) is delegated to OpenAI and ElevenLabs HTTP APIs.

## The big picture

The app is a classic **single-Activity + Navigation-component MVVM** stack. Data flows in one direction up through layers and reactive `LiveData` flows back down:

```
            ┌─────────────────────────────────────────────────────┐
  views/    │ MainActivity (NavHost) + Fragments + RecyclerAdapters│  observe LiveData,
            │ ui_state/                                            │  fire navigation actions
            └───────────────┬─────────────────────────────────────┘
                            │ ViewModelProvider.Factory (constructor args)
            ┌───────────────▼─────────────────────────────────────┐
  viewmodels/  AndroidViewModel subclasses                         │  hold LiveData,
  viewmodelfactories/  orchestrate repositories, own UI state      │  orchestrate work
            └───────────────┬─────────────────────────────────────┘
                            │ plain method calls + listener callbacks
            ┌───────────────▼─────────────────────────────────────┐
  data/repository/  AudiobookRepository, TtsRepository,            │  wrap each external
                    GptApiRepository, ElevenlabsApiRepository,     │  system; do the work
                    AudioMixingRepository, MediaStorageRepository, │
                    TextFileRepository, Converters                 │
            └──┬──────────────┬───────────────┬───────────────┬────┘
               │              │               │               │
        ┌──────▼─────┐ ┌──────▼──────┐ ┌──────▼──────┐ ┌──────▼───────┐
  data/local/    data/network/   data/singletons/   android_audio_mixer
  Room: entities  Gson DTOs for   OkHttpSingleton    (3rd-party lib),
  dao, relations  OpenAI+11Labs   TtsSingleton       Android TextToSpeech,
                                                      filesystem / MediaStore
```

Cross-cutting glue lives in `data/listeners/` — a set of single-method callback interfaces used everywhere instead of coroutines, RxJava, or futures. **All asynchrony in this codebase is callback-based** (OkHttp `enqueue`, Android `TextToSpeech` utterance callbacks, executor-posted Room writes that report back through a listener).

## Package map

| Package | Responsibility |
|---|---|
| `views/` | `MainActivity` (single host), all Fragments, and the two RecyclerView adapters (`ProjectAdapter`, `TextBlockAdapter`). UI only. |
| `ui_state/` | `CharacterLinesViewState` — a state holder (currently defined but not wired in). |
| `viewmodels/` | Five `AndroidViewModel`s, one per major screen/task. |
| `viewmodelfactories/` | `ViewModelProvider.Factory` per ViewModel that needs constructor args (IDs, URIs). |
| `data/repository/` | All business logic and external-system access. |
| `data/local/` | Room: `entities/` (tables), `dao/`, `relations/` (`@Relation` aggregate POJOs), and the `AudiobookProjectDatabase`. |
| `data/network/` | Gson DTOs for OpenAI and ElevenLabs request/response bodies and JSON schemas. |
| `data/singletons/` | `OkHttpSingleton` (tuned HTTP clients) and `TtsSingleton` (Android TTS wrapper). |
| `data/listeners/` | Callback interfaces for every async operation. |
| `MyAudiobookCanvasApplication` | `Application` subclass (currently boilerplate; no DI container or global init). |

## Tech stack

- **Language:** Java (source/target compatibility 11). No Kotlin in app code despite the Kotlin Gradle plugin being applied.
- **Min/target/compile SDK:** 29 / 33 / 33.
- **Persistence:** Room 2.5.1 (SQLite), `LiveData`-returning queries.
- **UI:** AndroidX AppCompat + Material, ViewBinding **and** DataBinding both enabled, Navigation component 2.3.5 with Safe Args, Preference library for settings.
- **Networking:** OkHttp 4.11.0 + Gson 2.10.1 (Volley is also on the classpath but the API repositories use OkHttp).
- **Audio mixing:** `com.github.ZeroOneZeroR:android_audio_mixer:v1.1` (JitPack).
- **Speech synthesis:** Android on-device `TextToSpeech`, OpenAI TTS, and ElevenLabs TTS — three interchangeable paths.

## Where to read next

- The end-to-end user/data journey is the fastest way to understand how the layers cooperate → see **[09-processing-pipeline.md](09-processing-pipeline.md)**.
- The threading/lifecycle rules that pervade the ViewModel and Fragment code → see **[10-concurrency-and-lifecycle.md](10-concurrency-and-lifecycle.md)**.
