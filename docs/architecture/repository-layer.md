# Repository Layer

The `data/repository/` package holds the real work of the app. Repositories are the only thing ViewModels talk to for data; they wrap Room, OpenAI, on‑device TTS, audio mixing, and file storage behind a uniform **non‑blocking, listener‑based** API. This document explains the shared pattern and documents `AudiobookRepository` (the Room façade) and `TextFileRepository` (text chunking) in depth, then catalogs the other four (which have their own deep dives).

## Responsibilities

- Encapsulate each data source behind a plain‑Java class constructed with `Application`.
- Run all work off the caller's thread (an owned `ExecutorService` or OkHttp's dispatcher).
- Deliver results via listener interfaces (`data/listeners/`), never by returning blocking values — except Room reads, which return `LiveData`.

## Key types & files

| Repository | Wraps | Deep dive |
|------------|-------|-----------|
| `AudiobookRepository` | Room DAOs (DB façade) | *this doc* |
| `TextFileRepository` | File reading + chunking | *this doc* |
| `GptApiRepository` | OpenAI HTTP (NER, language, TTS) | [Network Layer](network-layer.md) |
| `TtsRepository` | Android on‑device `TextToSpeech` | [Audio Pipeline](audio-pipeline.md) |
| `AudioMixingRepository` | `android_audio_mixer` (stitch/mix) | [Audio Pipeline](audio-pipeline.md) |
| `MediaStorageRepository` | External storage + MediaStore | [Audio Pipeline](audio-pipeline.md) |
| `Converters` | Room `@TypeConverter`s | [Data Persistence](data-persistence.md) |

(`Converters.java` lives in this package but is Room infrastructure — documented under Data Persistence.)

## How it works / data flow

### The repository pattern

```mermaid
flowchart LR
    VM["ViewModel"] -->|"call(args, listener)"| REPO["Repository"]
    REPO -->|submit task| EXE["ExecutorService / OkHttp dispatcher"]
    EXE -->|work done| CB["listener.onX(result)"]
    CB --> VM
    REPO -.->|Room reads| LD["LiveData&lt;T&gt;"]
    LD --> VM
```

Every mutating call takes a listener and returns `void`; the repository submits a task to its executor and invokes the listener when finished. Read paths backed by Room return `LiveData` directly (Room runs the query off the main thread and the ViewModel just observes). See [Concurrency & Async Model](concurrency-and-async.md).

### `AudiobookRepository` — the Room façade

Constructed with `Application`; obtains the singleton DB and caches the **three exposed DAOs** (`projectWithMetadataDao`, `projectWithTextBlocksDao`, `textBlockWithDataDao`). All writes run inside `AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> { … })` and then call the supplied listener.

Representative operations:

- **`insertProjectWithMetadata(project, appInfo, audiobookData, InsertedItemListener)`** — inserts the project, resolves its generated id via `getProjectIdByRowId(rowId)`, stamps that id onto `appInfo`/`audiobookData`, inserts them, then `onInsert(projectId)` (`AudiobookRepository.java:47-59`).
- **`insertTextBlocks(projectID, textChunks, InsertedItemListener)`** — for each chunk builds a `TextBlock` whose per‑block audio path is deterministically `"<projectID>_textBlock_<i>.wav"` (`:116`), then bulk‑inserts.
- **`storeCharacterLinesAndCharacters(lines, characters, InsertedMultipleItemsListener)`** — inserts characters (conflict `IGNORE`) then character lines, returning the inserted line row‑ids.
- **`setTextBlockStateById`, `storeProjectLanguageByProjectId`, `updateCharacter`, `updateCharacterVoice`, `updateProjectWithMetadata`** — targeted updates on the write executor.
- **Reads** (`getAllProjectsWithMetadata`, `getTextBlocksWithDataByProjectId`, `getMetadataWithAllCharactersByProjectId`, `getTextBlockWithDataByTextBlockId`, …) simply return the DAO's `LiveData`.

### `TextFileRepository` — reading & chunking

Owns a **single‑thread** `fileOperationExecutor` (`Executors.newFixedThreadPool(1)`), a `maxChunkSize` (default **2500**), a `dialogueStartChar`/`dialogueEndChar` pair, and a `volatile boolean isCancelled`.

- **`readFile(uri, charset)`** — reads the file **byte‑by‑byte** into a `ByteArrayOutputStream` and decodes with the given charset (UTF‑8). This deliberately preserves line endings and unusual characters (vs. the line‑based `readFileContent`, which strips newlines).
- **`getTextStartSample(uri, FileSampleListener)`** — reads the first `maxChunkSize` characters as a sample (used to ask OpenAI for the language before chunking).
- **`processText(text, startChar, endChar)`** — the live segmentation, with a **dual strategy keyed on whether `dialogueStartChar == dialogueEndChar`**:
  - **Different** (e.g. English `“ … ”`): a DOTALL regex `quote(start) + "(.*?)" + quote(end)` walks matches, emitting narration before each speech match and the speech match itself.
  - **Same** (e.g. Bulgarian em‑dash `—`): split into paragraphs on `\r?\n\s*`; a paragraph starting with the marker is sent through `processSpeechAndNarration` (which toggles speech/narration on each marker), otherwise it is narration.
  - `cleanText` collapses runs of whitespace to a single space.
- **`GetSanitisedChunks(uri, FileOperationListener)`** — the live entry point: reads the file, fires `OnFileLoaded`, runs `processText`, then **combines consecutive segments into `maxChunkSize`‑bounded chunks**, and finally fires `OnFileChunked(chunks)` (or `OnChunkingStopped` if cancelled).

```mermaid
sequenceDiagram
    participant VM as TextChunkingViewModel
    participant TFR as TextFileRepository
    participant L as FileOperationListener
    VM->>TFR: GetSanitisedChunks(uri, listener)
    TFR->>TFR: readFile(uri, UTF-8)
    TFR->>L: OnFileLoaded(contents)
    TFR->>TFR: processText -> segments
    TFR->>TFR: combine segments into chunks
    alt cancelled
        TFR->>L: OnChunkingStopped()
    else
        TFR->>L: OnFileChunked(chunks)
    end
```

## Conventions & patterns

- Construct repositories with `Application`; never hold an `Activity`/`Fragment` context.
- Mutations: submit to the owned executor and report via a listener; reads: return Room `LiveData`.
- Keep file/voice/endpoint specifics inside the repository; ViewModels pass primitives and listeners.
- Per‑block / per‑line file names are derived deterministically (see [Audio Pipeline](audio-pipeline.md)).

## Interactions / dependencies

- `AudiobookRepository` → [Data Persistence](data-persistence.md) (the 3 relation DAOs + write executor).
- `TextFileRepository` feeds chunks to `AudiobookRepository.insertTextBlocks`; its language sample feeds `GptApiRepository.getTextLanguage`.
- `GptApiRepository` → [Network Layer](network-layer.md); `TtsRepository`/`AudioMixingRepository`/`MediaStorageRepository` → [Audio Pipeline](audio-pipeline.md).
- All listeners live in `data/listeners/` — see [Concurrency & Async Model](concurrency-and-async.md).

## Gotchas & tech debt

- **`deleteTextBlocksByProjectId(id, …)` is a copy‑paste bug** — its body calls `projectWithMetadataDao.deleteProjectWithMetadataById(id)`, i.e. it deletes the *entire project*, not just its text blocks (`AudiobookRepository.java:69-75`). The correct DAO method `deleteAllTextBlocksForProject` exists but is not called here.
- **`GetSanitisedChunks` drops the boundary segment**: in the combine loop, when `currentChunkSize` reaches `maxChunkSize` the `else` branch flushes the buffer and resets the counter **without appending the current segment `s`**, so that segment is lost (`TextFileRepository.java:466-486`). Chunk sizing is also approximate (counts characters, not the GPT token budget).
- **Dead/experimental chunking code**: `chunkFileData`, `moveToNextChunk`, `sanitiseChunk`, and `sanitiseFileContents` are retained but only referenced from a commented‑out block in `GetSanitisedChunks`. Prefer `processText` + `GetSanitisedChunks`.
- `GptApiRepository`'s constructor has an empty `if(!API_key.isEmpty()){}` block — leftover scaffolding.
- `StopChunking()` flips a `volatile` flag checked once at the end of the run; an in‑flight read is not interrupted.

## Related docs

- [Data Persistence (Room)](data-persistence.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Concurrency & Async Model](concurrency-and-async.md)
- [ViewModel Layer](viewmodel-layer.md)
