# System Overview & Pipeline

Audiobook Canvas (`com.nimbusbg.audiobookcanvas`) is an Android app that turns a book file into a **multi‑voice, scene‑aware audiobook**. A user imports a document (TXT, EPUB, PDF, or DOCX); the app extracts and stores the text as an immutable source, detects its language, splits it into blocks, uses a reasoning GPT model to grow a consistent character cast and attribute every line to a character (or narration), detects narrative scenes and their mood, assigns a text‑to‑speech voice per character, synthesizes each line to audio, and bakes the lines into a per‑block "page" with a scene‑driven ambience soundscape under the narration — a single decode→mix→encode pass per block.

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
| Text‑analysis orchestrator | `ProcessTextFileViewModel` | `app/src/main/java/.../viewmodels/ProcessTextFileViewModel.java` |
| Audio/soundscape orchestrator | `CharacterLinesViewModel` | `app/src/main/java/.../viewmodels/CharacterLinesViewModel.java` |
| Foreground processing service | `ProcessingService` (+ `ProcessingController`) | `app/src/main/java/.../services/*.java` |
| DB facade | `AudiobookRepository` | `app/src/main/java/.../data/repository/AudiobookRepository.java` |
| Immutable source store | `BookSourceRepository` | `app/src/main/java/.../data/repository/BookSourceRepository.java` |
| OpenAI client | `GptApiRepository` | `app/src/main/java/.../data/repository/GptApiRepository.java` |

## How it works / data flow

### The production pipeline

```mermaid
flowchart TD
    A["Import document (TXT/EPUB/PDF/DOCX)<br/>DocumentImportRepository"] --> B["Extract text + detect language<br/>(gpt-6.2-sol language ID)"]
    B --> C["Chunk into TextBlocks (token-budgeted)<br/>+ write immutable BookSource (byte offsets)"]
    C --> D["Per block, sequentially:<br/>updateCast → applyCastUpdate (reconcile roster)"]
    D --> E["NER via gpt-6.2-sol → attribute each line<br/>(canonical_name; dialogue→Unknown, never Narrator)"]
    E --> F["Detect scenes + mood (LLM if key, else on-device)<br/>→ persist Scenes (valence/arousal → atmosphere)"]
    F --> G["Assign a TTS voice per character"]
    G --> H["Synthesize each line to .mp3<br/>(on-device TTS or OpenAI gpt-4o-mini-tts)"]
    H --> I["Render scene-aware ambience bus<br/>(beds + one-shots) AmbienceRenderRepository"]
    I --> J["Single-pass bake: decode clips, mix ambience, encode page<br/>PageBakeRepository.bakePage"]
    J --> K["Publish to Music dir<br/>MediaStorageRepository"]
```

Two spine concepts run through the pipeline:

- **Language drives everything.** The detected **ISO code** (e.g. `en_US`, `bg_BG`) selects the dialogue start/end characters used for chunking and prompting, the `Locale` used to filter on‑device TTS voices, and is stored on `AudiobookData`.
- **The immutable source is the coordinate system.** The full book is written once to an immutable UTF‑8 file (`BookSource`); every `TextBlock` and `Scene` indexes it by **UTF‑8 byte offset** `[start, end)`. Block text is read back via `BookSourceRepository.readSpan`; the `TextBlock.text` column is only a cache.

The text‑analysis pass (cast → NER → scenes) runs **strictly one chunk at a time** under a foreground `ProcessingService` (wake lock + live notification + Stop action) so it survives screen‑off, with retry/backoff per chunk and skip‑already‑done resumption.

### Layered architecture (MVVM)

```mermaid
flowchart TD
    subgraph Presentation
        ACT["MainActivity + Fragments"]
        ADP["RecyclerView Adapters"]
        SVC["ProcessingService"]
    end
    subgraph ViewModels
        VM["AndroidViewModels + Factories"]
    end
    subgraph Repositories
        AR["AudiobookRepository"]
        TFR["TextFileRepository"]
        DIR["DocumentImportRepository (+extractors)"]
        BSR["BookSourceRepository"]
        SR["SceneRepository"]
        GPT["GptApiRepository"]
        TTS["TtsRepository"]
        MIX["PageBakeRepository"]
        AMB["Ambience* repositories"]
        MS["MediaStorageRepository"]
    end
    subgraph Sources
        ROOM["Room DB (v8)"]
        OAI["OpenAI / ElevenLabs HTTP"]
        DEVTTS["Android TextToSpeech"]
        FS["Internal/external storage + assets"]
    end

    ACT --> VM
    ADP --> VM
    SVC -.stop bridge.-> VM
    VM --> AR & TFR & DIR & BSR & SR & GPT & TTS & MIX & AMB & MS
    AR & BSR & SR --> ROOM
    GPT & AMB --> OAI
    TTS --> DEVTTS
    DIR & MIX & AMB & MS & BSR --> FS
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
    PS -->|actionOpenCharacters| CH["CharactersFragment"]
    TP -->|actionProcessedTextBlockSelected| CL["CharacterLinesFragment"]
```

`SoundBundlesFragment` (the sound‑pack store), `SettingsFragment`, and `AboutFragment` are reachable via the options menu. Details in [Presentation Layer](presentation-layer.md).

### Package map (`app/src/main/java/com/nimbusbg/audiobookcanvas/`)

| Package | Contents | Deep dive |
|---------|----------|-----------|
| *(root)* | `MyAudiobookCanvasApplication` (empty `Application`) | [Build & Tooling](build-and-tooling.md) |
| `views/` | `MainActivity`, all Fragments, `ProjectAdapter`, `TextBlockAdapter`, `CharactersAdapter`, `SoundBundlesAdapter`, `ConfirmationDialogFragment` | [Presentation Layer](presentation-layer.md) |
| `services/` | `ProcessingService` (foreground) + `ProcessingController` (stop bridge) | [Presentation Layer](presentation-layer.md) / [Concurrency](concurrency-and-async.md) |
| `ui_state/` | `CharacterLinesViewState` (legacy holder, unused) | [Presentation Layer](presentation-layer.md) |
| `feature_project/` | empty — reserved for a future feature module | — |
| `viewmodels/` | 7 `AndroidViewModel`s | [ViewModel Layer](viewmodel-layer.md) |
| `viewmodelfactories/` | 5 `ViewModelProvider.Factory`s | [ViewModel Layer](viewmodel-layer.md) |
| `data/repository/` | DB façade, chunking, document import + extractors, source store, scene/soundscape repos, billing/bundle entitlements, OpenAI/TTS/mixing/storage, `Converters` | [Repository Layer](repository-layer.md) |
| `data/local/` | Room DB (v8), `entities/` (14), `relations/`, `dao/` | [Data Persistence](data-persistence.md) |
| `data/network/` | Gson POJOs for OpenAI/ElevenLabs requests/responses + strict JSON‑Schema response formats | [Network Layer](network-layer.md) |
| `data/listeners/` | 18 callback interfaces bridging executors/OkHttp/billing to ViewModels | [Concurrency & Async Model](concurrency-and-async.md) |
| `data/singletons/` | `OkHttpSingleton`, `TtsSingleton` | [Concurrency & Async Model](concurrency-and-async.md) |
| `util/` | Pure helpers: byte offsets, mood vocab, cast reconciler, alias matcher, backoff, preference readers | [Repository Layer](repository-layer.md) |

## Conventions & patterns

- **MVVM with Architecture Components**: Fragment ↔ ViewModel (via a factory when the ViewModel needs constructor args) ↔ Repository.
- **Async by listener + `postValue`**, never blocking calls; concurrency is raw `ExecutorService` + listeners + `LiveData`.
- **Language drives everything** — the detected ISO code selects chunking characters, TTS locale, and is persisted on `AudiobookData`.
- **Immutable byte‑offset source of truth** — text is read from `BookSource` by byte span, not from copied strings.
- **Pure logic in `util/`** — byte math, mood quantization, cast diffs, alias similarity, licensing are `Context`‑free and unit‑tested.
- **Deterministic per‑line/per‑block file names** derived from ids, so the page bake just globs matching files.

## Interactions / dependencies

Every other architecture document elaborates one slice of the diagrams above. The two orchestration hubs are `ProcessTextFileViewModel` (extract → cast → NER → scenes, under the foreground service) and `CharacterLinesViewModel` (record → render ambience → bake → publish).

## Gotchas & tech debt

- The `Application` subclass does nothing — there is no central init; cross-cutting setup is lazy in singletons.
- Both on‑device and OpenAI TTS paths are live and **selectable** (`VoicePreferences`); voices are now per‑character (the old random‑per‑line behavior is fixed).
- The soundscape has **no dynamic ducking** of ambience under speech (see [Audio Pipeline](audio-pipeline.md)).
- Room is now **v8 with a real additive migration chain**, but it starts at `2→3` — a true v1 install still hits the destructive fallback (see [Data Persistence](data-persistence.md)).
- `TextFileRepository` carries dead/experimental chunking code alongside the live token‑budgeted path (see [Repository Layer](repository-layer.md)).
- Bundled CC0 ambience (~17 MB) ships under an asserted, not independently verified, license (see [Build & Tooling](build-and-tooling.md)).

## Related docs

- [Presentation Layer (Views & Navigation)](presentation-layer.md)
- [ViewModel Layer](viewmodel-layer.md)
- [Repository Layer](repository-layer.md)
- [Data Persistence (Room)](data-persistence.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Concurrency & Async Model](concurrency-and-async.md)
- [Build, Config & Tooling](build-and-tooling.md)
</content>
