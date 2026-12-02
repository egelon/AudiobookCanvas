# Audiobook Canvas — Architecture Index

This is the index for the Audiobook Canvas architecture reference. **Start here**, then follow the link to the document that covers the part of the system you care about — each document is a self‑contained deep dive into one layer or concern, grounded in the actual source with file/line references and Mermaid diagrams.

Audiobook Canvas (`com.nimbusbg.audiobookcanvas`) is an Android app that turns a book file (TXT/EPUB/PDF/DOCX) into a multi‑voice, **scene‑aware soundscaped** audiobook via an OpenAI (+ optional ElevenLabs) + Android‑TTS pipeline. It is MVVM with Android Architecture Components, and — despite the Kotlin plugin being applied — **all source is Java (Java 11)**.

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
| 1 | [System Overview & Pipeline](overview.md) | The entry point: the end‑to‑end production pipeline (import → extract → language → chunk → cast → NER → scenes → voice → synthesize → bake), the layered MVVM architecture, the package map, the screen flow, and the tech stack. Links to everything else. |
| 2 | [Presentation Layer (Views & Navigation)](presentation-layer.md) | The single `MainActivity` (incl. its app‑start entitlement sync), the Navigation‑graph screen flow, every Fragment (incl. `CharactersFragment`, the sound‑pack store `SoundBundlesFragment`, and the audiobook player `PlayerFragment`) and its ViewModel binding/scope, the `Project`/`TextBlock`/`Characters`/`SoundBundles` adapters, the live‑progress processing screen, and the "Bookcloth" Material 3 Expressive design system (cloth + cast colours). |
| 3 | [ViewModel Layer](viewmodel-layer.md) | The seven `AndroidViewModel`s and their factories: which Fragment each backs and what each orchestrates. `ProcessTextFileViewModel` drives the cast/NER/scene pass under the foreground service; `CharacterLinesViewModel` drives audio + soundscape; `SoundBundlesViewModel` backs the store. |
| 4 | [Repository Layer](repository-layer.md) | The non‑blocking, listener‑based repository pattern; in‑depth on `AudiobookRepository` (DB façade + cast reconciliation), `TextFileRepository` (chunking), `BookSourceRepository` (immutable byte‑offset source), `SceneRepository`, the soundscape engine (incl. the scene job's sound step, on‑device sound generation and the big‑model lease), multi‑format document ingestion, and the Play Billing sound‑pack entitlements (`BillingRepository`/`BundleRepository`). |
| 5 | [Data Persistence (Room)](data-persistence.md) | The Room database (**v15**; additive migrations for `2→11`, deliberately none from `11` onward while pre‑release), the 16 entities and their foreign‑key graph, the `@Relation` read POJOs, the per‑relation/per‑entity DAOs, the `BlockState` lifecycle, and the type converters. |
| 6 | [Network Layer (OpenAI)](network-layer.md) | `GptApiRepository`, `OkHttpSingleton`, the request/response Gson POJOs, the strict `json_schema` formats (NER/scene/cast/language), the `gpt-6.2-sol` reasoning params, the canonical‑name attribution model, and the ElevenLabs generation path. |
| 7 | [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md) | Synthesize each line (on‑device **or** OpenAI, per‑character voice), render the scene‑aware ambience bus (beds + one‑shots, from the pre‑made packs, generated on the phone with Stable Audio 3, or bought from ElevenLabs on the user's own key), bake the page in ONE decode→mix→encode pass (`PageBakeRepository`), and publish to the Music directory; the deterministic file‑naming scheme; **playback** of the baked pages via the background Media3 `PlaybackService` (media notification, resume points, wake‑lock guarantees). |
| 8 | [Concurrency & Async Model](concurrency-and-async.md) | The app‑wide async model with **no RxJava/coroutines**: repository‑owned `ExecutorService`s + OkHttp's dispatcher + the retry/backoff scheduler, the 19 listener interfaces, the singletons, the two foreground services (processing + playback), and `LiveData`/`postValue`. |
| 9 | [Build, Config & Tooling](build-and-tooling.md) | Gradle/AGP/SDK/JDK toolchain and build commands, the dependency catalog (incl. document‑ingestion libs), runtime config (API key in `SharedPreferences`, endpoints/model IDs), the foreground‑service permissions, schema export, and the non‑app BMAD tooling. |

## Cross-cutting themes

- **Language drives everything.** The detected ISO code (e.g. `en_US`, `bg_BG`) selects the dialogue start/end characters for chunking, the `Locale` for on‑device TTS voice filtering, and is stored on `AudiobookData`. See [Network Layer](network-layer.md) and [Repository Layer](repository-layer.md).
- **Immutable byte‑offset source of truth.** The book is written once to an immutable UTF‑8 file (`BookSource`); blocks and scenes index it by UTF‑8 **byte** offset `[start, end)`, and text is read back via `readSpan`. See [Repository Layer](repository-layer.md) and [Data Persistence](data-persistence.md).
- **Consistent cast across chunks.** A per‑chunk cast‑update + reconciliation step (canonical names, aliases, reversible merges) keeps one coherent character roster even though chunks are processed independently. See [Repository Layer](repository-layer.md) and [Network Layer](network-layer.md).
- **Async is listeners + `postValue`.** Repositories never block; results flow back through listener interfaces that ViewModels turn into `LiveData`. The long text pass runs under a foreground service with retry/backoff. See [Concurrency & Async Model](concurrency-and-async.md).
- **Pure logic in `util/`.** Byte math, mood quantization, cast diffs, alias similarity, and licensing checks are `Context`‑free and unit‑tested.
- **Known tech debt** is called out per‑document under "Gotchas & tech debt" (e.g. no ambience ducking under speech, the `2→3` migration floor, mixed ViewModel scoping, dead chunking code, asserted CC0 licensing).

The TDD task breakdown that built the scene‑aware soundscape lives under `docs/soundscape-implementation/` (planning/handoff docs, not shipped code).

---
*Maintenance: when the architecture changes, update the affected document and keep this index's catalog row in sync. Keep Mermaid diagrams valid.*
