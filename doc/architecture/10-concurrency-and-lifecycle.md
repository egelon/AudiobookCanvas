# 10 — Concurrency, Lifecycle & Callback Conventions

This codebase has **no coroutines, RxJava, or futures**. All asynchrony is hand-rolled with executors + single-method callback interfaces, and `LiveData` for UI updates. Understanding these conventions is essential before touching ViewModels or Fragments — most subtle bugs here are lifecycle/threading bugs.

## Thread pools (who runs what)

| Executor | Defined in | Used for |
|---|---|---|
| `databaseWriteExecutor` (`newFixedThreadPool(8)`) | `AudiobookProjectDatabase` | **All** Room writes. Reads return `LiveData`, which Room already runs off the main thread. |
| `fileOperationExecutor` (`newFixedThreadPool(1)`) | `TextFileRepository` | File reads, chunking, sanitising (serialized). |
| `ttsOperationExecutor` (`newFixedThreadPool(1)`) | `TtsRepository` | TTS-related work (declared; lightly used — TTS has its own callback thread). |
| OkHttp dispatcher threads | `OkHttpSingleton` | All HTTP calls; GPT client ≈ CPU-count concurrency, ElevenLabs capped at 2/host. |

## Callback interfaces (`data/listeners/`)
Async results flow back through these — there is one per operation kind:

| Interface | Method(s) | Reports |
|---|---|---|
| `InsertedItemListener` | `onInsert(int itemId)` | single DB insert done (returns new id) |
| `InsertedMultipleItemsListener` | `onInsert(List<Long> ids)` | batch insert done |
| `DeletedItemListener` | `onDelete()` | DB delete done |
| `ApiResponseListener` | `OnResponse(Call, Response)` / `OnError(Call, IOException)` | HTTP result (OpenAI/ElevenLabs) |
| `FileSampleListener` | `OnSampleLoaded(String)` | leading text sample loaded |
| `FileOperationListener` | `OnFileLoaded` / `OnFileChunked(chunks)` / `OnChunkingStopped` | file read & chunk lifecycle |
| `TtsInitListener` | `OnInitSuccess` / `OnInitFailure` | TTS engine init |
| `TtsUtteranceListener` | `OnUtteranceStart/Done/Error(String id)` | per-line synthesis |
| `MixingProcessListener` | `onProgress(double)` / `onEnd()` | synthesis/mixing progress |

**Threading caveat:** these callbacks fire on a background thread (executor, OkHttp dispatcher, or TTS thread). Anything touching views must be marshalled to the main thread (`Activity.runOnUiThread(...)`) — the Fragments do exactly this.

## ViewModel scoping & cleanup
(See [08](08-presentation-layer.md) for the table.) The rule: **cleanup goes where the owner's lifecycle ends.**
- **Nav-graph-scoped** ViewModels (`ProcessTextFileViewModel`, `CharacterSettingsViewModel`, `ProjectWithMetadataViewModel`) survive Fragment view recreation, so they release resources in `onCleared()` — e.g. `ProcessTextFileViewModel` cancels queued GPT requests; `CharacterSettingsViewModel` destroys TTS; `TextChunkingViewModel.cleanupProject()` discards an unfinished project.
- Doing this teardown in a Fragment's `onDestroyView()` would be **wrong** — rotation destroys the view but not the nav-graph ViewModel, and would kill in-flight work prematurely.

## The rotation problem & one-shot guards
ViewModel-scoped `LiveData` **re-delivers its last value** to a freshly recreated observer after rotation. For idempotent UI rendering that's fine; for *side-effecting* observers (start a long mix, navigate, launch synthesis) it would re-fire the action. The codebase guards these with explicit boolean flags held in the ViewModel:

| Guard | ViewModel | Prevents |
|---|---|---|
| `chunkingStarted` | `TextChunkingViewModel` | restarting the chunking pipeline |
| `navigatedToProcessing` | `TextChunkingViewModel` | double navigation onward |
| `combineVoicesStarted` | `CharacterLinesViewModel` | re-running the stitch against the same files |
| `backgroundMusicStarted` | `CharacterLinesViewModel` | re-running the background-music mix |
| `isProcessingStarted` / `isErrorRetryStarted` | `ProcessTextFileViewModel` | re-enqueuing NER; also drive button visibility |
| `ttsObserverRegistered` (per-view) | several Fragments | registering the TTS observer more than once |

When adding a new observer that *does something* (not just renders), assume it can fire again after rotation and guard it.

## Rotation-safe async callbacks in Fragments
A recurring pattern when a background callback (DB insert/delete, audio mixing, TTS) needs to navigate or touch views:
1. Capture the `NavController` / needed references **while the view is attached** (before kicking off the async work).
2. In the callback, marshal to the UI thread and **null-check** `getActivity()` / `binding` / call `isAdded()` before touching the view — the Fragment may have been detached by rotation or back-navigation.

Follow this pattern for any new long-running operation that ends in a UI action.

## Request cancellation
- GPT/ElevenLabs: `OkHttpSingleton.cancelAllRequests()` / `GptApiRepository.stopQueuedRequests()` — invoked from "stop" buttons and `onCleared`.
- Chunking: `TextFileRepository.StopChunking()` sets a `volatile isCancelled` flag for cooperative cancellation.
- TTS: `TtsRepository.destroyTTS()` (`stop()` + `shutdown()`).

## Practical guidance for changes
- New DB write → route through `AudiobookRepository` so it lands on `databaseWriteExecutor`; report completion via a `data/listeners` interface. Never block the main thread on Room.
- New network call → add a DTO in `data/network/`, use `OkHttpSingleton` for the client/request, and surface results through `ApiResponseListener`.
- New side-effecting observer → add a one-shot guard. New nav-graph-scoped resource → release it in `onCleared()`.
