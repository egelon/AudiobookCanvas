# ViewModel Layer

Each non‑trivial screen has an `AndroidViewModel` that owns the repositories it needs, orchestrates the asynchronous work, and exposes results as `LiveData`. ViewModels that require constructor arguments (a `projectId`, `textblockId`, or file URI) are built by a matching `ViewModelProvider.Factory`. This is where OpenAI responses are parsed, where the multi‑step audio/soundscape pipeline is sequenced, and where the **sequential cast‑reconciliation + NER + scene‑detection** loop is driven.

## Responsibilities

- Hold and coordinate repositories; expose screen state as `LiveData`/`MutableLiveData`.
- Parse OpenAI responses (Gson) into entities and persist them.
- Sequence multi‑step flows (extract → language → chunk → write source; cast → NER → scene per block; record → render ambience → bake → publish).
- Bridge repository listener callbacks into observable state via `postValue`.
- Drive (and survive) the long processing pass via the foreground `ProcessingService`.

## Key types & files

| ViewModel | Backing Fragment | Scope | Factory | Constructor args |
|-----------|------------------|-------|---------|------------------|
| `ProjectWithMetadataViewModel` | `ProjectListFragment`, `ProjectSetupFragment` (nav‑graph) **and** `NewProjectFragment` (fragment) | mixed | none | `Application` only |
| `TextChunkingViewModel` | `TextChunkingFragment` | fragment | `TextChunkingViewModelFactory` | `projId`, `textFileUri` |
| `ProcessTextFileViewModel` | `TextPreparationFragment` | nav‑graph | `ProcessTextFileViewModelFactory` | `projId` |
| `CharacterLinesViewModel` | `CharacterLinesFragment` | fragment | `CharacterLinesViewModelFactory` | `sceneId`, `projectId` (scene‑keyed: scene via `SceneDao.getSceneById`, lines via `switchMap` → `CharacterLineDao.getLinesInRange`; `generateSceneAudio` drives the shared `SceneAudioOrchestrator` job chain and surfaces `sceneAudioProgress`; `setSceneReviewed` stores the review decision on `scene.state`; the old block‑keyed record/bake machinery was deleted in Phase 5) |
| `CharacterSettingsViewModel` | `CharacterSettingsFragment` | nav‑graph | `CharacterSettingsViewModelFactory` | `projectId` |
| `CharactersViewModel` | `CharactersFragment` | nav‑graph | `CharactersViewModelFactory` | `projectId` |
| `SoundBundlesViewModel` | `SoundBundlesFragment` | fragment | none | `Application` only |
| `PlayerViewModel` | `PlayerFragment` | fragment | `PlayerViewModelFactory` | `projectId` |

Factories live in `viewmodelfactories/`. `CharacterLinesViewState` (`ui_state/`) is a legacy state holder — see *Gotchas*.

## How it works / data flow

```mermaid
flowchart TD
    subgraph Fragments
        PL[ProjectListFragment]
        NP[NewProjectFragment]
        TC[TextChunkingFragment]
        TP[TextPreparationFragment]
        CL[CharacterLinesFragment]
        PS[ProjectSetupFragment]
        CS[CharacterSettingsFragment]
        CH[CharactersFragment]
        SB[SoundBundlesFragment]
        PLY[PlayerFragment]
    end
    PWM[ProjectWithMetadataViewModel]
    TCV[TextChunkingViewModel]
    PTV[ProcessTextFileViewModel]
    CLV[CharacterLinesViewModel]
    CSV[CharacterSettingsViewModel]
    CHV[CharactersViewModel]
    SBV[SoundBundlesViewModel]
    PLV[PlayerViewModel]

    PL --> PWM
    NP --> PWM
    PS --> PWM
    TC --> TCV
    TP --> PTV
    CL --> CLV
    CS --> CSV
    CH --> CHV
    SB --> SBV
    PLY --> PLV

    PWM --> AudiobookRepository
    TCV --> DocumentImportRepository & TextFileRepository & GptApiRepository & BookSourceRepository & AudiobookRepository
    PTV --> GptApiRepository & BookSourceRepository & SceneRepository & TtsRepository & AudiobookRepository
    CLV --> GptApiRepository & TtsRepository & PageBakeRepository & AmbienceLibraryRepository & MediaStorageRepository & AudiobookRepository
    CSV --> TtsRepository & GptApiRepository & MediaStorageRepository & AudiobookRepository
    CHV --> AudiobookRepository
    SBV --> BillingRepository & BundleRepository & AmbienceLibraryRepository
    PLV --> AudiobookRepository & MediaStorageRepository
```

### Why factories exist

`ViewModelProvider` can only instantiate a ViewModel with an empty (or `Application`‑only) constructor. The six ViewModels that take extra arguments each need a `ViewModelProvider.Factory` whose `create()` returns `new XxxViewModel(application, …args)`. `ProjectWithMetadataViewModel` and `SoundBundlesViewModel` take only `Application` (the store is global, not per‑project — nothing beyond `Application` to inject), so they are created without a custom factory.

### `ProjectWithMetadataViewModel` — project CRUD

Builds an in‑memory `ProjectWithMetadata` (`createEmptyNewProject` seeds defaults, `BuildConfig.VERSION_NAME`, device info, `Locale.getDefault()` language tag), exposes `getAllProjectsWithMetadata()`, inserts, updates (appends `.mp3` to the audiobook name), deletes, and gates the UI via `hasApiKey()` (reads `openai_API_key` from `SharedPreferences`). Two small pieces of UI state live here so they survive a rotation or fold: the pending new project's **auto‑filled names** (`namesForPickedFile` → `util/NewProjectAutoFill`: a picked book file fills the project name and the book title, each unless the user typed one; that the app's real default names count as untouched is Robolectric‑tested in `NewProjectNamesFromPickedFileTest`), and the **one‑shot delete confirmations** (`requestProjectDeleteConfirmation` / `requestShelfDeleteConfirmation` → `AudiobookRepository.loadProjectDeleteSummaries` → a `util/DeleteConfirmation` posted to that screen's own LiveData and consumed by the screen when it opens its dialog) — see [Presentation Layer § Delete dialogs](presentation-layer.md).

### `TextChunkingViewModel` — extract → language → chunk → write source

Now the ingestion hub. For a picked document it routes through `DocumentImportRepository` (TXT/EPUB/PDF/DOCX) to extract plain text (surfacing failures via `extractionError`, including DRM‑protected files), reads a sample, sends it to `GptApiRepository.getTextLanguage`, parses `GptLanguageIdentification` (`OnLanguageResponse`), sets dialogue start/end chars, stores the language, then calls `GetSanitisedChunks`. On chunking complete it **writes the immutable source file first** (`bookSourceRepository.writeSource(projId, concatSource(chunks), …)`) and inserts the blocks **inside that callback**, so the `BookSource` row + per‑block byte offsets exist before navigation. One‑shot guards (`chunkingStarted`, `navigatedToProcessing`) prevent re‑entry on rotation; `onCleared()` deletes the project if no blocks were inserted.

### `ProcessTextFileViewModel` — the cast/NER/scene orchestrator

The heart of the text‑analysis pass. It iterates the project's `TextBlock`s and runs a **strictly sequential, one‑chunk‑at‑a‑time** chain (`processChunk`), skipping any block already `NOT_REVIEWED`/`REVIEWED` (resume support), and keeping the work alive through the foreground `ProcessingService`:

```mermaid
flowchart TD
    A["ensureSourceThenProcess<br/>(backfillLegacyProject + start service/wake lock)"] --> B["readSpan(block) + readSpan(prev)<br/>from immutable BookSource"]
    B --> C["updateCast(roster, blockText, prev)<br/>→ parse CastUpdate"]
    C --> D["applyCastUpdate<br/>(voiceNameProvider assigns voices, push CastChangeEvent)"]
    D --> E["buildRosterForProject<br/>(name | gender | age)"]
    E --> F["getCompletion(blockText, roster, prev)<br/>→ parse GptCompletion (NER)"]
    F --> G["persistNerResult(allowMint=false)<br/>→ block NOT_REVIEWED"]
    G --> H["runSceneDetection<br/>(LLM detectScenes if key, else OnDeviceSceneAnalyzer)"]
    H -->|next block| B
    F -.failure.-> R["failChunk → RetryBackoff.schedule<br/>(or ERROR + halted on max retries)"]
```

Key behaviours:

- **Source‑of‑truth reads:** block text and the previous‑block context come from `BookSourceRepository.readSpan(projectId, start, end)` (byte spans), not the cached `TextBlock.text`; `SpanResolver.prevSpanFor` resolves the previous span. `IOException` routes to `failChunk`.
- **Cast reconciliation:** `updateCast` asks the model for additions/renames/merges; `applyCastUpdate` persists them (assigning voices through a `VoiceNameProvider`) and emits a newest‑first `castFeed` (capped at 20) for the UI. NER then runs with `allowMint=false` so downstream chunks attribute to the existing canonical roster rather than minting new characters.
- **Scene detection:** with an API key, `detectScenes` runs as a **separate key‑gated LLM call**; chunk‑relative byte spans are shifted to absolute offsets and an open scene is carried forward, then persisted via `SceneRepository`. Without a key, `OnDeviceSceneAnalyzer` produces scenes offline.
- **Retry/ETA/stop:** `RetryBackoff` schedules retries on `backoffExecutor`; `etaMillis` is posted from a running average of chunk durations; the notification **Stop** action reaches the ViewModel through `ProcessingController` (a process‑wide stop‑handler bridge) to revert in‑flight blocks and cancel OkHttp calls.

### `CharacterLinesViewModel` — the audio/soundscape pipeline heart

Coordinates `GptApiRepository` (TTS), `PageBakeRepository`, `AmbienceRenderRepository`, `AmbienceLibraryRepository`, `MediaStorageRepository`, and `TtsRepository`:

- **Voice‑mode routing:** `recordAllCharacterLines` branches on the configured provider — **ON_DEVICE** (`recordCharacterLine` → `TtsRepository.speakCharacterLine`) or **OPENAI** (`recordOpenAiVoiceCharacterLine` → `GptApiRepository.getSpeech`). Both resolve the per‑character voice via `getVoiceByCharacterName` and increment an `AtomicInteger` published as `processedUtterances`.
- **Single‑pass bake:** `bakePageAudio` (guarded against rotation re‑entry) globs the block's per‑line files, captures their real durations, renders the ambience bus when `SoundscapePreferences.isEnabled()` (`renderAmbienceForBlock`: `SceneDao.getScenesOverlapping` → resolved `SceneLayer`s → bundled asset files → deterministic placements → ONE page‑length WAV), then calls `PageBakeRepository.bakePage` (decode each clip once, mix the streamed ambience, encode once) and publishes to the preview file + Music directory. Full detail in [Audio Pipeline](audio-pipeline.md).

### `CharacterSettingsViewModel` — voice assignment

Exposes `MetadataWithCharacters` (active characters + language), plays voice samples (on‑device or online), and persists per‑character voice changes (`updateCharacterVoice`).

### `CharactersViewModel` — roster & merges

Backs the new `CharactersFragment`. Builds `CharacterRow`s by merging the active roster with their `CharacterAlias` rows (a `MediatorLiveData` that rebuilds when either source changes), and applies user‑selected character merges (`mergeSelectedCharacters` → `applyMergeTransaction`, reversible).

### `SoundBundlesViewModel` — the sound‑pack store

Backs `SoundBundlesFragment` over `BundleRepository`, `BillingRepository`, and `AmbienceLibraryRepository`.

- **Ctor‑time catalog seeding:** the constructor submits `ambienceLibraryRepository::ensureSeeded` to `databaseWriteExecutor`. The store can be opened before any bake ever ran, and seeding otherwise only happens deep in the bake pipeline — without this a fresh install would show an empty catalog. Idempotent, so re‑construction is harmless.
- **LiveData:** `bundles` comes straight from Room (`BundleRepository.getAllBundlesLive()` — billing's ownership flips re‑emit here, which is how purchase results reach the screen); `pricesBySku` is posted from `queryPrices`; `billingMessage` is a **one‑shot** user‑facing message — the fragment shows it, then calls `consumeBillingMessage()` (resets to `null`) so it doesn't re‑fire on rotation.
- **`refreshEntitlements(notifyUser)`:** `notifyUser` doubles as the `authoritative` flag handed to `BillingRepository`. The explicit "Restore purchases" (`true`) gets a confirmation/error message **and** may revoke refunded bundles; the silent screen‑open sync (`false`) is grant‑only and **logs** errors instead of surfacing them — a device without Play services would otherwise toast an unrequested billing error on every screen open and rotation.
- **`loadPrices(bundleList)`** queries only purchasable bundles (`IAP` tier with a non‑null sku); **`buy(activity, bundle)`** no‑ops for sku‑less or already‑owned bundles and does nothing in `onFlowLaunched` — Play's UI takes over and the result lands as a Room flip.

### `PlayerViewModel` — the playback queue

Backs `PlayerFragment`. Observes the project (`getProjectWithMetadataById` — book title/author + `output_audiobook_path`) and its `TextBlock`s, and resolves them into the ordered playable queue on a ViewModel‑owned single‑thread executor (the file‑existence probes are disk I/O): `PlaybackQueue.buildPlayableBlocks(blocks, folder)` — ascending block id, keeping only pages whose baked file exists non‑empty (pure, JVM‑tested in `PlaybackQueueTest`). No Media3 types here — the fragment turns `PlayableBlock`s into `MediaItem`s for `PlaybackService` (see [Audio Pipeline](audio-pipeline.md)).

## Conventions & patterns

- Extend `AndroidViewModel` (needs `Application` for repositories/resources).
- Construct repositories in the ViewModel constructor; never expose them to the View.
- Turn listener callbacks into `LiveData` with `postValue`; expose read‑only `LiveData` getters.
- Put a `ViewModelProvider.Factory` next to any ViewModel that needs constructor args.
- Long, resumable passes register a stop handler with `ProcessingController` and drive `ProcessingService` for foreground survival.

## Interactions / dependencies

- Down to [Repository Layer](repository-layer.md); response shapes from [Network Layer](network-layer.md); entities from [Data Persistence](data-persistence.md).
- Up to [Presentation Layer](presentation-layer.md), which observes the `LiveData`.
- Threading/foreground service via [Concurrency & Async Model](concurrency-and-async.md).

## Gotchas & tech debt

- **Inconsistent scoping of `ProjectWithMetadataViewModel`**: `ProjectListFragment`/`ProjectSetupFragment` resolve it at **nav‑graph** scope, but `NewProjectFragment` uses fragment scope — a *different* instance, so the in‑progress new project isn't the shared one.
- **Response parsing lives in ViewModels** (`OnCompletionResponse`, cast/scene parsing, `OnLanguageResponse`), coupling them to the OpenAI JSON contract.
- **Synchronous `LiveData.getValue()`** is used in `CharacterLinesViewModel` (`waitForTTS`, `recordAllCharacterLines`, `bakePageAudio`) assuming data is already loaded → possible `NullPointerException`.
- **Blocking file I/O in `processChunk`** (`readSpan`) means it must never run on the main thread — every entry routes through a background callback or `backoffExecutor`.
- **Unchecked casts** in every factory's `create()` (`return (T) new …`).
- `CharacterLinesViewState` (`ui_state/`) is defined but **not used** by `CharacterLinesFragment`.
- `TextChunkingViewModel.onCleared()` deletes the project when chunks weren't inserted — navigating away mid‑chunk discards the project.

## Related docs

- [Presentation Layer (Views & Navigation)](presentation-layer.md)
- [Repository Layer](repository-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Concurrency & Async Model](concurrency-and-async.md)
</content>
