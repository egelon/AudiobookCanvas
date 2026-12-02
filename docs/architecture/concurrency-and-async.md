# Concurrency & Async Model

The app has **no RxJava and no Kotlin coroutines**. All asynchrony is built from three primitives: `java.util.concurrent.ExecutorService`s owned by repositories/ViewModels (plus OkHttp's dispatcher), plain **listener interfaces** that carry results back, and `LiveData`/`MutableLiveData` that ViewModels update with `postValue`. This document is the reference for that model and the rules a contributor must follow.

## Responsibilities

- Keep blocking work (DB, file I/O, document extraction, network, TTS, mixing) off the main thread.
- Marshal results from background threads back to the UI safely.
- Define the callback contracts (`data/listeners/`) and shared engines (`data/singletons/`).
- Provide retry/backoff scheduling for the long, failure-prone NER pass.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `databaseWriteExecutor` | `newFixedThreadPool(8)` for all DB writes | `data/local/AudiobookProjectDatabase.java:66` |
| `fileOperationExecutor` | `newFixedThreadPool(1)` for file read/chunk | `data/repository/TextFileRepository.java:41` |
| `extractionExecutor` | `newFixedThreadPool(1)` for document extraction | `data/repository/BaseDocumentRepository.java:18` |
| `ttsOperationExecutor` | `newFixedThreadPool(1)` (declared, unused) | `data/repository/TtsRepository.java:28` |
| `backoffExecutor` | `newSingleThreadScheduledExecutor()` for NER retries | `viewmodels/ProcessTextFileViewModel.java:114` |
| `RetryBackoff` | Pure exponential-backoff math | `util/RetryBackoff.java` |
| `OkHttpSingleton` | Shared client + `Dispatcher` | `data/singletons/OkHttpSingleton.java` |
| `TtsSingleton` | Shared `TextToSpeech` engine | `data/singletons/TtsSingleton.java` |
| Listener interfaces | Result callbacks (19 total) | `data/listeners/*.java` |

## How it works / data flow

### The standard round trip

```mermaid
flowchart LR
    UI["Fragment (main thread)"] -->|"vm.method(args, listener)"| VM["ViewModel"]
    VM -->|"repo.op(args, listener)"| REPO["Repository"]
    REPO -->|execute| EXE["ExecutorService / OkHttp Dispatcher"]
    EXE -->|"work off main thread"| WORK["DB / file / extraction / network / TTS"]
    WORK -->|"listener.onX(result)"| VM2["ViewModel callback"]
    VM2 -->|"postValue(...)"| LD["MutableLiveData"]
    LD -->|observe| UI
```

A ViewModel method takes a listener, calls a repository, and the repository submits the work to its executor. When the work finishes (on a background thread), the listener fires inside the ViewModel, which calls `postValue` on a `MutableLiveData`. `postValue` is safe from any thread (it reposts to the main thread), so the observing Fragment receives the update on the UI thread. Room‑backed reads skip the executor: they return `LiveData<T>` that Room updates off the main thread automatically. Some reads instead expose synchronous `…Sync` DAO methods (e.g. `BookSourceDao.getByProjectId`, `SceneDao.getScenesByProjectIdSync`) that callers run **inside** an executor runnable.

### Executors

- **`AudiobookProjectDatabase.databaseWriteExecutor`** — `static final`, `newFixedThreadPool(8)`. Every write in `AudiobookRepository`/`BookSourceRepository`/`SceneRepository` runs here. Because it is an 8‑thread pool, **writes are not serialized** — don't assume ordering between independent submissions; chain dependent steps inside the previous listener callback.
- **`TextFileRepository.fileOperationExecutor`** — single thread; serializes file reads, sampling, and chunking.
- **`BaseDocumentRepository.extractionExecutor`** — single thread; all format extractors (TXT/EPUB/PDF/DOCX) submit their blocking parse here and report via `DocumentExtractionListener`.
- **`ProcessTextFileViewModel.backoffExecutor`** — single‑thread *scheduled* executor used to re‑attempt a failed NER chunk after `RetryBackoff.delayMillis(attempt)` (5 s base, doubling, capped at 120 s). This is the heartbeat of the sequential, one‑chunk‑at‑a‑time processing loop.
- **OkHttp `Dispatcher`** (in `OkHttpSingleton`) — `maxRequestsPerHost = availableProcessors()`; all OpenAI/ElevenLabs calls are `enqueue`d (async) and their callbacks land on OkHttp threads. `cancelAllRequests()` aborts in‑flight calls (used by "stop").
- **`TtsRepository.ttsOperationExecutor`** — declared `newFixedThreadPool(1)` but **unused**; on‑device synthesis (the inactive path) runs on the TTS engine's own callback threads.

### Listener catalog (`data/listeners/`)

| Listener | Methods (gist) | Bridges |
|----------|----------------|---------|
| `InsertedItemListener` | `onInsert(int itemId)` | single‑row DB insert |
| `InsertedMultipleItemsListener` | `onInsert(List<Long> itemIds)` | bulk insert (character lines, scenes) |
| `DeletedItemListener` | `onDelete()` | DB delete |
| `ProjectDeleteSummariesListener` | `onSummariesLoaded(List<ProjectDeleteSummary>)` | what the delete dialog says about the projects it is about to delete |
| `ApiResponseListener` | `OnResponse(Call, Response)`, `OnError(Call, IOException)` | OkHttp callbacks |
| `FileOperationListener` | `OnFileLoaded`, `OnFileChunked`, `OnChunkingStopped` | chunking |
| `FileSampleListener` | `OnSampleLoaded(String)` | language sample read |
| `DocumentExtractionListener` | `onExtracted`, `onDrmProtected`, `onError` | TXT/EPUB/PDF/DOCX text extraction |
| `TtsInitListener` | `OnInitSuccess`, `OnInitFailure` | TTS engine init |
| `TtsUtteranceListener` | `OnUtteranceStart/Done/Error` | on‑device synthesis progress |
| `MixingProcessListener` | `onProgress(double)`, `onEnd()`, `onError(String)` (exactly one of `onEnd`/`onError` per job) | page-audio bake |
| `CastUpdateListener` | cast‑change applied | NER cast reconciliation result |
| `MergeAppliedListener` | merge done (+ undo record) | character merge transaction |
| `RosterListener` | parsed roster string | building the cast roster for a prompt |
| `AliasesLoadedListener` | aliases loaded | reading `CharacterAlias` rows |
| `VoiceNameProvider` | `voiceFor(gender)` (strategy) | assigning a voice to a new character |
| `BillingPricesListener` | `onPrices(Map sku→price)`, `onBillingError` | Play Billing price query |
| `BillingSyncListener` | `onEntitlementsSynced(Set skus)`, `onBillingError` | Play Billing entitlement sync |
| `BillingLaunchListener` | `onFlowLaunched()`, `onBillingError` | purchase‑sheet launch (the purchase *result* arrives as a Room ownership flip, not here) |

`CastUpdateListener`, `MergeAppliedListener`, `RosterListener`, `AliasesLoadedListener`, and the `VoiceNameProvider` strategy are the newer additions supporting **cast reconciliation** (canonical names, aliases, soft‑merges) across NER chunks — see [Repository Layer](repository-layer.md). `DocumentExtractionListener` supports **multi‑format ingestion**. The `Billing*` trio supports the sound‑pack store: Play Billing does not guarantee which thread delivers its callbacks (main **or** a billing worker), so ViewModels publish their results with `postValue`.

### Singletons

Both `OkHttpSingleton` and `TtsSingleton` use lazy, `synchronized getInstance(Context)` and hold static state. `TtsSingleton` wraps one `TextToSpeech`; `getTts()` throws `IllegalStateException` until `onInit` reports success, so all synthesis is gated on `TtsInitListener`. `OkHttpSingleton` holds one tuned `OkHttpClient`: dispatcher/connection‑pool sized to CPU count, **read timeout 180 s** (the `gpt-6.2-sol` reasoning model can think for a long time, especially scene‑aware NER), 15 s connect, 60 s write, and a 1 MB disk cache. In **debug builds** it installs a `BodyLoggingInterceptor` that logs request + response bodies in chunks. See [Network Layer](network-layer.md) and [Audio Pipeline](audio-pipeline.md).

### `LiveData` usage

- Room DAO reads return `LiveData<…>`; repositories pass them straight through and ViewModels expose them (e.g. `getAllCharacters`, `getTextBlockWithData`, `getScenesByProjectId`).
- Transient/progress state uses `MutableLiveData` updated with `postValue` from listener callbacks: `ttsInitStatus`, `processedUtterances`, `generationStage` in `CharacterLinesViewModel`; processing progress in `ProcessTextFileViewModel`.

## Conventions & patterns

- Repositories never block: submit to an owned executor (or `enqueue` on OkHttp) and return via a listener.
- Use `postValue` (not `setValue`) when updating `LiveData` from a background callback.
- Construct singletons/repositories with the **application** context to avoid leaking `Activity`/`Fragment`.
- Gate any `TtsSingleton.getTts()` use behind a successful `TtsInitListener`.
- When step B depends on step A's write, invoke B **inside A's listener callback** rather than as a second fire‑and‑forget submission (the write pool has 8 threads).

## Interactions / dependencies

- Underpins every repository — see [Repository Layer](repository-layer.md).
- Write executor is defined alongside the DB — see [Data Persistence](data-persistence.md).
- ViewModels are where listeners become `LiveData` — see [ViewModel Layer](viewmodel-layer.md).
- The foreground `ProcessingService` keeps the process alive while these executors run with the screen off — see [Build, Config & Tooling](build-and-tooling.md).
- **Wake-lock lifetime follows queued audio, not just analysis:** `SceneAudioOrchestrator` mirrors its `pending` scene set into a synchronized, Android-free `IdleNotifier` (`jobStarted` exactly where an id is added, `jobFinished` in the job's `finally` where it is removed; callbacks run outside the lock). At end of extraction with auto-generate audio ON, `ProcessTextFileViewModel.resolveProjectSoundscape` — the tail of the final tiling callback, AFTER the last (synchronous) `enqueueReadyScenes` — calls `runWhenIdle(stopProcessingService)` with an Application-only capture, so the service/wake lock (12 h cap) survives until the last scene bake ends and the ViewModel may be cleared meanwhile (`onCleared` skips the stop while the deferred one is pending). A run that HALTS on a chunk out of retries (`failChunk`) defers its stop the same way: the audio queued by the chunks that did finish goes on, and with on-device analysis all of it starts at the halt, when the analysis model is released. Both ends share one rule, the pure `util/ProcessingServiceStop.afterQueuedAudio`. Auto-generate OFF and the user-stop paths (Stop, the battery reserve) still stop immediately. Register `runWhenIdle` only after the last enqueue, or it fires at once on an empty queue. The deferred stop captures `util/RunGeneration` (bumped by every `startProcessingService`) and no-ops if a newer run started, so a stale waiter never kills a newer run's service.
- The second foreground service, `PlaybackService` (the audiobook player), is the one place Media3 owns the threading: ExoPlayer runs its own playback thread and wake lock (`WAKE_MODE_LOCAL`); the session callbacks and periodic resume-point saves run on the main thread (SharedPreferences `apply`) — see [Audio Pipeline](audio-pipeline.md).

## Gotchas & tech debt

- **No thread‑confined ordering for DB writes**: the write executor has 8 threads; sequences that depend on order (insert then read‑back) can race unless explicitly chained through callbacks.
- **Synchronous `LiveData.getValue()` in ViewModels**: `CharacterLinesViewModel` (e.g. `waitForTTS`, `recordAllCharacterLines`, `bakePageAudio`) reads `projectMetadata.getValue()` / `currentTextBlockWithData.getValue()` directly, assuming the Fragment already observed and Room already delivered. If not yet loaded these return `null` → NPE.
- **Synchronous file I/O on executor threads**: `ProcessTextFileViewModel.processChunk` now calls `BookSourceRepository.readSpan(...)` (blocking `RandomAccessFile`) at the top of each chunk, so it must only ever run off the main thread — every entry point routes through the back‑fill callback or `backoffExecutor` to guarantee the thread hop.
- **`ttsOperationExecutor` is declared but unused**.
- Listener callbacks run on background threads (executor/OkHttp/TTS); touching UI directly from them is unsafe — always go through `postValue`.
- Singletons retain a `static` `Context`; they rely on callers passing the application context to avoid leaks.
- Cancellation is cooperative: `gptApiRepository.stopQueuedRequests()`, `TextFileRepository.StopChunking()`, and the `ProcessingService` stop action cover the main flows, but there is no single global lifecycle kill‑switch.

## Related docs

- [Repository Layer](repository-layer.md)
- [Data Persistence (Room)](data-persistence.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [ViewModel Layer](viewmodel-layer.md)
</content>
