# Concurrency & Async Model

The app has **no RxJava and no Kotlin coroutines**. All asynchrony is built from three primitives: `java.util.concurrent.ExecutorService`s owned by repositories (plus OkHttp's dispatcher), plain **listener interfaces** that carry results back, and `LiveData`/`MutableLiveData` that ViewModels update with `postValue`. This document is the reference for that model and the rules a contributor must follow.

## Responsibilities

- Keep blocking work (DB, file I/O, network, TTS, mixing) off the main thread.
- Marshal results from background threads back to the UI safely.
- Define the callback contracts (`data/listeners/`) and shared engines (`data/singletons/`).

## Key types & files

| Type | Role | Path |
|------|------|------|
| `databaseWriteExecutor` | `newFixedThreadPool(8)` for all DB writes | `data/local/AudiobookProjectDatabase.java` |
| `fileOperationExecutor` | `newFixedThreadPool(1)` for file read/chunk | `data/repository/TextFileRepository.java` |
| `ttsOperationExecutor` | `newFixedThreadPool(1)` (declared, unused) | `data/repository/TtsRepository.java` |
| `OkHttpSingleton` | Shared client + `Dispatcher` | `data/singletons/OkHttpSingleton.java` |
| `TtsSingleton` | Shared `TextToSpeech` engine | `data/singletons/TtsSingleton.java` |
| Listener interfaces | Result callbacks (9 total) | `data/listeners/*.java` |

## How it works / data flow

### The standard round trip

```mermaid
flowchart LR
    UI["Fragment (main thread)"] -->|"vm.method(args, listener)"| VM["ViewModel"]
    VM -->|"repo.op(args, listener)"| REPO["Repository"]
    REPO -->|execute| EXE["ExecutorService / OkHttp Dispatcher"]
    EXE -->|"work off main thread"| WORK["DB / file / network / TTS"]
    WORK -->|"listener.onX(result)"| VM2["ViewModel callback"]
    VM2 -->|"postValue(...)"| LD["MutableLiveData"]
    LD -->|observe| UI
```

A ViewModel method takes a listener, calls a repository, and the repository submits the work to its executor. When the work finishes (on a background thread), the listener fires inside the ViewModel, which calls `postValue` on a `MutableLiveData`. `postValue` is safe from any thread (it reposts to the main thread), so the observing Fragment receives the update on the UI thread. Room‑backed reads skip the executor: they return `LiveData<T>` that Room updates off the main thread automatically.

### Executors

- **`AudiobookProjectDatabase.databaseWriteExecutor`** — `static final`, `newFixedThreadPool(8)`. Every write in `AudiobookRepository` runs here as `databaseWriteExecutor.execute(() -> { … ; listener… })`. Because it is an 8‑thread pool, **writes are not serialized** — don't assume ordering between independent writes.
- **`TextFileRepository.fileOperationExecutor`** — single thread; serializes file reads, sampling, and chunking.
- **OkHttp `Dispatcher`** (in `OkHttpSingleton`) — `maxRequestsPerHost = availableProcessors()`; all OpenAI calls are `enqueue`d (async) and their callbacks land on OkHttp threads. `cancelAllRequests()` aborts in‑flight calls (used by "stop").

### Listener catalog (`data/listeners/`)

| Listener | Methods | Bridges |
|----------|---------|---------|
| `InsertedItemListener` | `onInsert(int itemId)` | single‑row DB insert |
| `InsertedMultipleItemsListener` | `onInsert(List<Long> itemIds)` | bulk insert (character lines) |
| `DeletedItemListener` | `onDelete()` | DB delete |
| `ApiResponseListener` | `OnResponse(Call, Response)`, `OnError(Call, IOException)` | OkHttp callbacks |
| `FileOperationListener` | `OnFileLoaded`, `OnFileChunked`, `OnChunkingStopped` | chunking |
| `FileSampleListener` | `OnSampleLoaded(String)` | language sample read |
| `TtsInitListener` | `OnInitSuccess`, `OnInitFailure` | TTS engine init |
| `TtsUtteranceListener` | `OnUtteranceStart/Done/Error` | on‑device synthesis progress |
| `MixingProcessListener` | `onProgress(double)`, `onEnd()` | audio stitching/mixing |

### Singletons

Both `OkHttpSingleton` and `TtsSingleton` use lazy, `synchronized getInstance(Context)` and hold static state. `TtsSingleton` wraps one `TextToSpeech`; `getTts()` throws `IllegalStateException` until `onInit` reports success, so all synthesis is gated on `TtsInitListener`. `OkHttpSingleton` holds one tuned `OkHttpClient` (shared dispatcher, connection pool, 1 MB cache). See [Network Layer](network-layer.md) and [Audio Pipeline](audio-pipeline.md).

### `LiveData` usage

- Room DAO reads return `LiveData<…>`; `AudiobookRepository` passes them straight through and ViewModels expose them (e.g. `getAllCharacters`, `getTextBlockWithData`).
- Transient/progress state uses `MutableLiveData` updated with `postValue` from listener callbacks: `ttsInitStatus`, `wavFilesStitched`, `processedUtterances` in `CharacterLinesViewModel`.

## Conventions & patterns

- Repositories never block: submit to an owned executor (or `enqueue` on OkHttp) and return via a listener.
- Use `postValue` (not `setValue`) when updating `LiveData` from a background callback.
- Construct singletons/repositories with the **application** context to avoid leaking `Activity`/`Fragment`.
- Gate any `TtsSingleton.getTts()` use behind a successful `TtsInitListener`.

## Interactions / dependencies

- Underpins every repository — see [Repository Layer](repository-layer.md).
- Write executor is defined alongside the DB — see [Data Persistence](data-persistence.md).
- ViewModels are where listeners become `LiveData` — see [ViewModel Layer](viewmodel-layer.md).

## Gotchas & tech debt

- **No thread‑confined ordering for DB writes**: the write executor has 8 threads; sequences that depend on order (insert then read‑back) can race.
- **Synchronous `LiveData.getValue()` in ViewModels**: `CharacterLinesViewModel` (e.g. `waitForTTS`, `recordAllCharacterLines`, `combineVoices`) reads `projectMetadata.getValue()` / `currentTextBlockWithData.getValue()` directly, assuming the Fragment already observed and Room already delivered. If not yet loaded these return `null` → NPE. There is no synchronization between the LiveData load and these calls.
- **`ttsOperationExecutor` is declared but unused** — on‑device synthesis runs on the TTS engine's own callback threads.
- Listener callbacks run on background threads (executor/OkHttp/TTS); touching UI directly from them is unsafe — always go through `postValue`.
- Singletons retain a `static` `Context`; they rely on callers passing the application context to avoid leaks.
- No global cancellation/lifecycle tie‑in beyond `gptApiRepository.stopQueuedRequests()` and `TextFileRepository.StopChunking()`.

## Related docs

- [Repository Layer](repository-layer.md)
- [Data Persistence (Room)](data-persistence.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [ViewModel Layer](viewmodel-layer.md)
