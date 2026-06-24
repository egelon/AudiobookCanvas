# System Overview & Pipeline

Audiobook Canvas (`com.nimbusbg.audiobookcanvas`) is an Android app that turns a plain‑text book into a **multi‑voice audiobook**. A user imports a `.txt` file; the app detects its language, splits it into blocks, uses a fine‑tuned GPT model to attribute every line to a character (or narration), assigns a text‑to‑speech voice per character, synthesizes each line to a `.wav`, stitches the lines into a per‑block "page," and can mix in background music.

This is the **entry point** for the architecture reference. Read it first, then follow the links into the per‑layer documents. Despite the `org.jetbrains.kotlin.android` plugin being applied, **all source is Java** (Java 11).

## Responsibilities

- Give the big‑picture data flow (the production pipeline) end to end.
- Map the layered MVVM architecture and how layers depend on each other.
- Enumerate the source packages under `com.nimbusbg.audiobookcanvas`.
- Point to the deep‑dive document for each part.

## Key types & files

| Concern | Anchor | Path |
|---------|--------|------|
| App entry point | `MyAudiobookCanvasApplication` (empty stub) | `app/src/main/java/.../MyAudiobookCanvasApplication.java` |
| Single Activity | `MainActivity` | `app/src/main/java/.../views/MainActivity.java` |
| Navigation graph | screen flow + actions | `app/src/main/res/navigation/nav_graph.xml` |
| Pipeline orchestrator | `CharacterLinesViewModel` | `app/src/main/java/.../viewmodels/CharacterLinesViewModel.java` |
| DB facade | `AudiobookRepository` | `app/src/main/java/.../data/repository/AudiobookRepository.java` |
| OpenAI client | `GptApiRepository` | `app/src/main/java/.../data/repository/GptApiRepository.java` |

## How it works / data flow

### The production pipeline

```mermaid
flowchart TD
    A["Import .txt file"] --> B["Detect language via OpenAI<br/>(gpt-4o language ID)"]
    B --> C["Chunk text into TextBlocks<br/>TextFileRepository.processText"]
    C --> D["Per block: NER via fine-tuned GPT<br/>split into per-character dialogue / narration"]
    D --> E["Persist StoryCharacters + CharacterLines (Room)"]
    E --> F["Assign a TTS voice per character"]
    F --> G["Synthesize each line to a .wav<br/>(OpenAI TTS active; on-device path commented out)"]
    G --> H["Stitch line WAVs into a per-block page<br/>AudioMixingRepository.stitchWavFiles"]
    H --> I["Optionally mix background music<br/>addBackgroundMusic"]
    I --> J["Move finished audio to Music dir<br/>MediaStorageRepository"]
```

The detected **language ISO code** (e.g. `en_US`, `bg_BG`) is the spine of the pipeline: it selects the dialogue start/end characters used for chunking, the `Locale` used to filter on‑device TTS voices, and is stored on the `AudiobookData` entity. The relation `MetadataWithCharacters` exists specifically so character queries also carry that language code.

### Layered architecture (MVVM)

```mermaid
flowchart TD
    subgraph Presentation
        ACT["MainActivity + Fragments"]
        ADP["RecyclerView Adapters"]
    end
    subgraph ViewModels
        VM["AndroidViewModels + Factories"]
        ST["CharacterLinesViewState"]
    end
    subgraph Repositories
        AR["AudiobookRepository"]
        TFR["TextFileRepository"]
        GPT["GptApiRepository"]
        TTS["TtsRepository"]
        MIX["AudioMixingRepository"]
        MS["MediaStorageRepository"]
    end
    subgraph Sources
        ROOM["Room DB"]
        OAI["OpenAI HTTP"]
        DEVTTS["Android TextToSpeech"]
        FS["External storage / files"]
    end

    ACT --> VM
    ADP --> VM
    VM --> ST
    VM --> AR & TFR & GPT & TTS & MIX & MS
    AR --> ROOM
    GPT --> OAI
    TTS --> DEVTTS
    MIX --> FS
    MS --> FS
```

Layers communicate downward only. Repositories never block the caller: they run on an owned `ExecutorService` (or OkHttp's dispatcher) and report back through listener interfaces; ViewModels turn those callbacks into `LiveData`/`MutableLiveData` via `postValue`; Fragments observe. There is **no RxJava or coroutines** — see [Concurrency & Async Model](concurrency-and-async.md).

### Screen flow

Single‑Activity app driven by the Navigation component. Start destination is `ProjectListFragment`.

```mermaid
flowchart LR
    PL["ProjectListFragment"] -->|actionProjectAdded| NP["NewProjectFragment"]
    PL -->|actionProjectSelected| PS["ProjectSetupFragment"]
    NP -->|actionStartProcessing| TC["TextChunkingFragment"]
    TC -->|actionTextChunked| TP["TextPreparationFragment"]
    PS -->|actionContinueProcessing| TP
    PS -->|actionChangeCharacterVoices| CS["CharacterSettingsFragment"]
    TP -->|actionProcessedTextBlockSelected| CL["CharacterLinesFragment"]
```

`SettingsFragment` and `AboutFragment` are reachable via the options menu (no graph actions). Details in [Presentation Layer](presentation-layer.md).

### Package map (`app/src/main/java/com/nimbusbg/audiobookcanvas/`)

| Package | Contents | Deep dive |
|---------|----------|-----------|
| *(root)* | `MyAudiobookCanvasApplication` (empty `Application`) | [Build & Tooling](build-and-tooling.md) |
| `views/` | `MainActivity`, all Fragments, `ProjectAdapter`, `TextBlockAdapter` | [Presentation Layer](presentation-layer.md) |
| `ui_state/` | `CharacterLinesViewState` (immutable-ish UI state holder) | [Presentation Layer](presentation-layer.md) |
| `viewmodels/` | 5 `AndroidViewModel`s | [ViewModel Layer](viewmodel-layer.md) |
| `viewmodelfactories/` | 4 `ViewModelProvider.Factory`s | [ViewModel Layer](viewmodel-layer.md) |
| `data/repository/` | `AudiobookRepository`, `TextFileRepository`, `GptApiRepository`, `TtsRepository`, `AudioMixingRepository`, `MediaStorageRepository`, `Converters` | [Repository Layer](repository-layer.md) |
| `data/local/` | Room DB, `entities/`, `relations/`, `dao/` | [Data Persistence](data-persistence.md) |
| `data/network/` | Gson POJOs for OpenAI requests/responses + JSON‑Schema response formats | [Network Layer](network-layer.md) |
| `data/listeners/` | 9 callback interfaces bridging executors/OkHttp to ViewModels | [Concurrency & Async Model](concurrency-and-async.md) |
| `data/singletons/` | `OkHttpSingleton`, `TtsSingleton` | [Concurrency & Async Model](concurrency-and-async.md) |

## Conventions & patterns

- **MVVM with Architecture Components**: Fragment ↔ ViewModel (via a factory when the ViewModel needs constructor args) ↔ Repository.
- **Async by listener + `postValue`**, never blocking calls; concurrency is raw `ExecutorService` + listeners + `LiveData`.
- **Language drives everything** — the detected ISO code selects chunking characters, TTS locale, and is persisted on `AudiobookData`.
- **Deterministic per‑line file names** derived from `projectID`/textblock id/line index, so stitching just globs matching files.

## Interactions / dependencies

Every other architecture document elaborates one slice of the diagrams above. The orchestration hub is `CharacterLinesViewModel`, which coordinates `GptApiRepository`, `TtsRepository`/network TTS, `AudioMixingRepository`, and `MediaStorageRepository`.

## Gotchas & tech debt

- The `Application` subclass does nothing — there is no central init; cross-cutting setup is lazy in singletons.
- Network (OpenAI) TTS is the **active** synthesis path; the on‑device `TextToSpeech` path is currently commented out (see [Audio Pipeline](audio-pipeline.md)).
- `TextFileRepository` carries dead/experimental chunking code alongside the live path (see [Repository Layer](repository-layer.md)).
- Room uses `fallbackToDestructiveMigration` — schema changes wipe data (see [Data Persistence](data-persistence.md)).

## Related docs

- [Presentation Layer (Views & Navigation)](presentation-layer.md)
- [ViewModel Layer](viewmodel-layer.md)
- [Repository Layer](repository-layer.md)
- [Data Persistence (Room)](data-persistence.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Concurrency & Async Model](concurrency-and-async.md)
- [Build, Config & Tooling](build-and-tooling.md)
