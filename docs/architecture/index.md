# Audiobook Canvas — Architecture Index

This is the index for the Audiobook Canvas architecture reference. **Start here**, then follow the link to the document that covers the part of the system you care about — each document is a self‑contained deep dive into one layer or concern, grounded in the actual source with file/line references and Mermaid diagrams.

Audiobook Canvas (`com.nimbusbg.audiobookcanvas`) is an Android app that turns a plain‑text book into a multi‑voice audiobook via an OpenAI + Android‑TTS pipeline. It is MVVM with Android Architecture Components, and — despite the Kotlin plugin being applied — **all source is Java (Java 11)**.

## How to use this index

1. Skim the layer map below to locate the area.
2. Open the matching document from the catalog.
3. Follow that document's **Related docs** links to adjacent concerns.

```mermaid
flowchart TD
    OV["overview.md<br/>system + pipeline"]:::entry

    subgraph Layers["Layered MVVM"]
        PR["presentation-layer.md<br/>Views & Navigation"]
        VM["viewmodel-layer.md<br/>ViewModels & factories"]
        RE["repository-layer.md<br/>Repositories"]
        DA["data-persistence.md<br/>Room"]
        NE["network-layer.md<br/>OpenAI"]
        AU["audio-pipeline.md<br/>TTS / mix / storage"]
    end

    subgraph Crosscut["Cross-cutting"]
        CO["concurrency-and-async.md<br/>threading model"]
        BU["build-and-tooling.md<br/>build / config / tooling"]
    end

    OV --> PR --> VM --> RE
    RE --> DA & NE & AU
    CO -.underpins.-> RE
    BU -.configures.-> NE

    classDef entry fill:#4F46E5,color:#fff;
```

## Document catalog

| # | Document | What it covers |
|---|----------|----------------|
| 1 | [System Overview & Pipeline](overview.md) | The entry point: the end‑to‑end production pipeline (import → language → chunk → NER → voice → synthesize → stitch → music), the layered MVVM architecture, the package map, the screen flow, and the tech stack. Links to everything else. |
| 2 | [Presentation Layer (Views & Navigation)](presentation-layer.md) | The single `MainActivity`, the Navigation‑graph screen flow, every Fragment and its ViewModel binding/scope, the `ProjectAdapter`/`TextBlockAdapter` lists, and the "Indigo" Material 3 design system (token locations). |
| 3 | [ViewModel Layer](viewmodel-layer.md) | The five `AndroidViewModel`s and their factories: why factories exist, which Fragment each backs, what each orchestrates, and where OpenAI responses are parsed. `CharacterLinesViewModel` is the pipeline hub. |
| 4 | [Repository Layer](repository-layer.md) | The non‑blocking, listener‑based repository pattern; in‑depth on `AudiobookRepository` (the Room façade) and `TextFileRepository` (file reading + the dual chunking strategy); a catalog of the rest. |
| 5 | [Data Persistence (Room)](data-persistence.md) | The Room database (v1, destructive migration), the 8 entities and their foreign‑key graph, the `@Relation` read POJOs, the per‑relation DAOs, the `BlockState` lifecycle, and the type converters. |
| 6 | [Network Layer (OpenAI)](network-layer.md) | `GptApiRepository`, `OkHttpSingleton`, the request/response Gson POJOs, the strict `json_schema` response formats, the hardcoded model IDs/endpoints, and the language → dialogue‑character mapping. |
| 7 | [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md) | Record each line (active: OpenAI TTS; inactive: on‑device), stitch the per‑line WAVs sequentially, mix in looping background music, and publish to the Music directory; the deterministic file‑naming scheme. |
| 8 | [Concurrency & Async Model](concurrency-and-async.md) | The app‑wide async model with **no RxJava/coroutines**: repository‑owned `ExecutorService`s + OkHttp's dispatcher, the nine listener interfaces, the singletons, and `LiveData`/`postValue` — plus the threading rules. |
| 9 | [Build, Config & Tooling](build-and-tooling.md) | Gradle/AGP/SDK/JDK toolchain and build commands, the dependency catalog, runtime configuration (API key in `SharedPreferences`, endpoints in `strings.xml`), and the non‑app BMAD agent tooling. |

## Cross-cutting themes

- **Language drives everything.** The detected ISO code (e.g. `en_US`, `bg_BG`) selects the dialogue start/end characters for chunking, the `Locale` for on‑device TTS voice filtering, and is stored on `AudiobookData`. See [Network Layer](network-layer.md) and [Repository Layer](repository-layer.md).
- **Async is listeners + `postValue`.** Repositories never block; results flow back through listener interfaces that ViewModels turn into `LiveData`. See [Concurrency & Async Model](concurrency-and-async.md).
- **Deterministic file names.** Per‑line and per‑block audio paths are derived from ids so stitching just globs matching files. See [Audio Pipeline](audio-pipeline.md).
- **Known tech debt** is called out per‑document under "Gotchas & tech debt" (e.g. the random‑voice‑per‑line synthesis bug, destructive Room migrations, mixed ViewModel scoping, dead chunking code).

---
*Maintenance: when the architecture changes, update the affected document and keep this index's catalog row in sync. Keep Mermaid diagrams valid.*
