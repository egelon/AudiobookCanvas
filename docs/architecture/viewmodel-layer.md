# ViewModel Layer

Each non‑trivial screen has an `AndroidViewModel` that owns the repositories it needs, orchestrates the asynchronous work, and exposes results as `LiveData`. ViewModels that require constructor arguments (a `projectId`, `textblockId`, or file URI) are built by a matching `ViewModelProvider.Factory`. This is where OpenAI responses are parsed and where the multi‑step audio pipeline is sequenced.

## Responsibilities

- Hold and coordinate repositories; expose screen state as `LiveData`/`MutableLiveData`.
- Parse OpenAI responses (Gson) into entities and persist them.
- Sequence multi‑step flows (language → chunk → insert; NER per block; record → stitch → music).
- Bridge repository listener callbacks into observable state via `postValue`.

## Key types & files

| ViewModel | Backing Fragment | Scope | Factory | Constructor args |
|-----------|------------------|-------|---------|------------------|
| `ProjectWithMetadataViewModel` | `ProjectListFragment`, `ProjectSetupFragment` (nav‑graph) **and** `NewProjectFragment` (fragment) | mixed | none | `Application` only |
| `TextChunkingViewModel` | `TextChunkingFragment` | fragment | `TextChunkingViewModelFactory` | `projId`, `textFileUri` |
| `ProcessTextFileViewModel` | `TextPreparationFragment` | nav‑graph | `ProcessTextFileViewModelFactory` | `projId` |
| `CharacterLinesViewModel` | `CharacterLinesFragment` | fragment | `CharacterLinesViewModelFactory` | `textblockId`, `projectId` |
| `CharacterSettingsViewModel` | `CharacterSettingsFragment` | nav‑graph | `CharacterSettingsViewModelFactory` | `projectId` |

Factories live in `viewmodelfactories/`. `CharacterLinesViewState` (`ui_state/`) is a simple state holder (character names, text lines, lines) — see *Gotchas*.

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
    end
    PWM[ProjectWithMetadataViewModel]
    TCV[TextChunkingViewModel]
    PTV[ProcessTextFileViewModel]
    CLV[CharacterLinesViewModel]
    CSV[CharacterSettingsViewModel]

    PL --> PWM
    NP --> PWM
    PS --> PWM
    TC --> TCV
    TP --> PTV
    CL --> CLV
    CS --> CSV

    PWM --> AudiobookRepository
    TCV --> TextFileRepository & GptApiRepository & AudiobookRepository
    PTV --> GptApiRepository & TextFileRepository & TtsRepository & AudiobookRepository
    CLV --> GptApiRepository & TtsRepository & AudioMixingRepository & MediaStorageRepository & AudiobookRepository
    CSV --> TtsRepository & GptApiRepository & MediaStorageRepository & AudiobookRepository
```

### Why factories exist

`ViewModelProvider` can only instantiate a ViewModel with an empty (or `Application`‑only) constructor. The four ViewModels that take extra arguments therefore each need a `ViewModelProvider.Factory` whose `create()` returns `new XxxViewModel(application, …args)`. `ProjectWithMetadataViewModel` takes only `Application`, so it is created without a custom factory.

### `ProjectWithMetadataViewModel` — project CRUD

Builds an in‑memory `ProjectWithMetadata` (`createEmptyNewProject` seeds defaults, `BuildConfig.VERSION_NAME`, device info, `Locale.getDefault()` language tag), exposes `getAllProjectsWithMetadata()`, inserts (`insertNewProject`), updates (`updateProjectWithMetadata`, appends `.mp3` to the audiobook name), deletes, and gates the UI via `hasApiKey()` (reads `openai_API_key` from `SharedPreferences`).

### `TextChunkingViewModel` — language detect → chunk → insert

`getTextFileLanguage()` reads a text sample (`TextFileRepository.getTextStartSample`), sends it to `GptApiRepository.getTextLanguage`, parses the response into `GptLanguageIdentification` (`OnLanguageResponse`), sets the dialogue start/end chars, stores the language (`storeProjectLanguageByProjectId`), then calls `GetSanitisedChunks` and inserts the resulting blocks. `onCleared()` calls `cleanupProject`, which **deletes the project** if no text blocks were inserted.

### `ProcessTextFileViewModel` — NER orchestrator

Iterates the project's `TextBlock`s and, for each `NOT_REQUESTED` (or `ERROR` on retry) block, sets `WAITING_RESPONSE` and calls `GptApiRepository.getCompletion`. `OnCompletionResponse` parses `GptChatResponse`; on success `storeCharactersForTextBlock` parses `choices[0].message.content` into `GptCompletion`, capitalizes names, always prepends a `Narrator` `StoryCharacter`, assigns each character a **random on‑device voice** (`TtsRepository.getRandomVoiceName`), and persists via `storeCharacterLinesAndCharacters` → block becomes `NOT_REVIEWED`. Errors/parse failures set `ERROR`; `stopCharacterRequests` reverts `WAITING_RESPONSE` blocks and cancels OkHttp calls.

### `CharacterLinesViewModel` — the audio pipeline heart

Coordinates `GptApiRepository` (TTS), `AudioMixingRepository`, `MediaStorageRepository`, and `TtsRepository`. `recordAllCharacterLines` → per‑line network synthesis with `processedUtterances` progress; `combineVoices` → stitch; `addBackgroundMusic` → mix + publish; `setCurrentTextblockDone` marks the block `REVIEWED`. State is exposed via `ttsInitStatus`, `processedUtterances`, `wavFilesStitched`. Full detail in [Audio Pipeline](audio-pipeline.md).

### `CharacterSettingsViewModel` — voice assignment

Exposes `MetadataWithCharacters` (characters + language), plays voice samples (on‑device `playVoiceSample` or online `requestOnlineVoiceSampleText`), and persists per‑character voice changes (`updateCharacterVoice`).

## Conventions & patterns

- Extend `AndroidViewModel` (needs `Application` for repositories/resources).
- Construct repositories in the ViewModel constructor; never expose them to the View.
- Turn listener callbacks into `LiveData` with `postValue`; expose read‑only `LiveData` getters.
- Put a `ViewModelProvider.Factory` next to any ViewModel that needs constructor args.

## Interactions / dependencies

- Down to [Repository Layer](repository-layer.md); response shapes from [Network Layer](network-layer.md); entities from [Data Persistence](data-persistence.md).
- Up to [Presentation Layer](presentation-layer.md), which observes the `LiveData`.
- Threading via [Concurrency & Async Model](concurrency-and-async.md).

## Gotchas & tech debt

- **Inconsistent scoping of `ProjectWithMetadataViewModel`**: `ProjectListFragment` and `ProjectSetupFragment` resolve it at **nav‑graph** scope, but `NewProjectFragment` uses `new ViewModelProvider(this)` (**fragment** scope) — a *different* instance, so the in‑progress new project isn't the shared one.
- **Response parsing lives in ViewModels** (`OnCompletionResponse`, `storeCharactersForTextBlock`, `OnLanguageResponse`), coupling them to the OpenAI JSON contract.
- **Synchronous `LiveData.getValue()`** is used in `CharacterLinesViewModel` (`waitForTTS`, `recordAllCharacterLines`, `combineVoices`) assuming data is already loaded → possible `NullPointerException`.
- **Unchecked casts** in every factory's `create()` (`return (T) new …`).
- `CharacterLinesViewState` (`ui_state/`) is defined but **not used** by `CharacterLinesFragment` (which keeps a local `List<String>` of names instead).
- `ProcessTextFileViewModel` carries unused fields (`textChunks` write path, `voices`, `textBlocks`, `tts`).
- `TextChunkingViewModel.onCleared()` deletes the project when chunks weren't inserted — navigating away mid‑chunk discards the project.

## Related docs

- [Presentation Layer (Views & Navigation)](presentation-layer.md)
- [Repository Layer](repository-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Concurrency & Async Model](concurrency-and-async.md)
