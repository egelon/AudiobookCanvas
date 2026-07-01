# Repository Layer

The `data/repository/` package holds the real work of the app. Repositories are the only thing ViewModels talk to for data; they wrap Room, OpenAI/ElevenLabs, document extraction, on‑device TTS, audio mixing, and file storage behind a uniform **non‑blocking, listener‑based** API. The package has grown well beyond the original six: it now also covers the **immutable source‑of‑truth store**, **scene persistence**, the **soundscape engine**, and **multi‑format document ingestion**. This document explains the shared pattern, documents the load‑bearing repositories in depth, and catalogs the rest (several have their own deep dives).

## Responsibilities

- Encapsulate each data source behind a plain‑Java class constructed with `Application` (or a pure static helper).
- Run all work off the caller's thread (an owned `ExecutorService` or OkHttp's dispatcher).
- Deliver results via listener interfaces (`data/listeners/`), never by returning blocking values — except Room reads, which return `LiveData`.
- Keep non‑trivial decisions in `Context`‑free `util/` helpers so they stay unit‑testable on the JVM.

## Key types & files

| Repository | Wraps | Deep dive |
|------------|-------|-----------|
| `AudiobookRepository` | Room DAOs (DB façade) + cast reconciliation | *this doc* |
| `TextFileRepository` | File reading + dual‑strategy chunking | *this doc* |
| `BookSourceRepository` | Immutable per‑project source file + byte‑range reads | *this doc* |
| `SceneRepository` | Idempotent scene persistence + mood derivation | *this doc* |
| `AmbienceLibraryRepository` / `AmbienceGenerationRepository` / `AmbienceManifestParser` | Soundscape asset catalog (bundled + generated) | *this doc* / [Network](network-layer.md) / [Audio](audio-pipeline.md) |
| `DocumentImportRepository` (+ `BaseDocumentRepository`, `Txt/Epub/Pdf/Docx` extractors) | Multi‑format text extraction | *this doc* |
| `GptApiRepository` | OpenAI HTTP (NER, scene, cast, language, TTS) | [Network Layer](network-layer.md) |
| `TtsRepository` | Android on‑device `TextToSpeech` | [Audio Pipeline](audio-pipeline.md) |
| `AudioMixingRepository` | `android_audio_mixer` (stitch / soundscape mix) | [Audio Pipeline](audio-pipeline.md) |
| `MediaStorageRepository` | External storage + MediaStore | [Audio Pipeline](audio-pipeline.md) |
| `Converters` | Room `@TypeConverter`s | [Data Persistence](data-persistence.md) |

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

Every mutating call takes a listener and returns `void`; the repository submits a task to its executor and invokes the listener when finished. Read paths backed by Room return `LiveData` directly. Pure math (byte offsets, mood quantization, cast diffs, alias similarity, licensing) lives in `util/` helpers the repositories call. See [Concurrency & Async Model](concurrency-and-async.md).

### `AudiobookRepository` — the Room façade + cast reconciliation

Constructed with `Application`; obtains the singleton DB and caches the relation DAOs (`projectWithMetadataDao`, `projectWithTextBlocksDao`, `textBlockWithDataDao`, `characterAliasDao`). All writes run inside `AudiobookProjectDatabase.databaseWriteExecutor`. Beyond plain CRUD it now owns the **character‑identity logic** that keeps a consistent cast across independently‑processed chunks:

- **`insertTextBlocks(projectID, chunks, listener)`** — builds a `TextBlock` per chunk with a deterministic audio path and **stamps each block's `start_offset`/`end_offset`** from `ChunkOffsets.byteSpans(chunks)`.
- **`persistNerResult(projectId, blockId, GptCompletion, VoiceNameProvider, allowMint, listener)`** — the canonicalization core. `resolveCanonical` resolves each line's speaker via exact name → alias → fuzzy match; with `allowMint == false` an unresolved dialogue speaker snaps to `Unknown` (never `Narrator`). Persists are idempotent (prior lines for the block are deleted first). See [Network Layer](network-layer.md).
- **`updateCast` companions** — `buildRosterForProject`/`buildCastUpdateRoster` assemble the human‑readable roster string for the prompts; `applyCastUpdate(projectId, CastUpdate, VoiceNameProvider, listener)` runs `CastReconciler.plan(...)` to turn the LLM's cast into ordered `CastOp`s (`INSERT`/`MERGE`/`RENAME`/`SET_ATTRS`), applies them with **per‑op error isolation** (a UNIQUE collision on one op doesn't fail the chunk; tombstoned names can be revived), assigns voices to new characters via the `VoiceNameProvider`, and emits a `CastChangeEvent` feed for the UI.
- **`mergeSelectedCharacters` / `undoMerges`** — user‑driven, reversible character de‑duplication producing `MergeUndoRecord`s; `getAliasesForProject` loads the alias rows.
- **Reads** (`getTextBlocksWithDataByProjectId`, `getMetadataWithAllCharactersByProjectId`, …) return the DAO's `LiveData`.

### `TextFileRepository` — reading & chunking

Owns a single‑thread `fileOperationExecutor`, a `dialogueStartChar`/`dialogueEndChar` pair, and a `volatile boolean isCancelled`. Chunk sizing is now a **token budget** (via `jtokkit`), read from `ChunkingPreferences.getChunkSizeTokens` (default 2500, clamped 500‑10000), not a raw character count.

- **`processText(text, startChar, endChar)`** — the live segmentation, with the **dual strategy keyed on whether `dialogueStartChar == dialogueEndChar`**: a DOTALL quote regex for languages with distinct quotes (English `“ … ”`), or em‑dash‑per‑paragraph for same‑marker languages (Bulgarian `—`). `cleanText` collapses runs of whitespace.
- **`getTextStartSample(uri, FileSampleListener)`** — reads a sample for language detection.
- **`GetSanitisedChunks(text, FileOperationListener)`** — the live entry point: runs `processText`, combines segments into token‑budget‑bounded chunks, then fires `OnFileChunked(chunks)` (or `OnChunkingStopped`). Note it now operates on **already‑extracted text** handed in by `DocumentImportRepository`, not just a raw `.txt` read.

### `BookSourceRepository` — the immutable source of truth

The load‑bearing coordinate decision: the full book is an **immutable UTF‑8 file** and every chunk/scene indexes it by **UTF‑8 byte offset** `[start, end)` (never character offset — Cyrillic is 2 bytes). One file per project at `<filesDir>/book_<projectId>.txt`, written exactly once.

- **Pure static core** (unit‑testable): `readSpan(File, startByte, endByte)` (UTF‑8 byte‑range read via `RandomAccessFile`), `concatSource(List<String>)` (byte‑exact, separator‑free join — the canonical source is the concatenation of the *cleaned chunk strings*, not the raw upload), `writeSourceFile(File, String)` (one‑time write, returns byte length), `checkBounds(...)`.
- **Async/DB instance surface** (on `databaseWriteExecutor`): `writeSource(projectId, fullText, InsertedItemListener)` (write file + insert `BookSource` row), `readSpan(projectId, start, end)` (resolve the row, then read), `sourceFileFor(projectId)`, and `backfillLegacyProject(projectId, listener)` — idempotent reconstruction of the source file + offsets from existing `TextBlock.text` for pre‑v6 projects.

```mermaid
sequenceDiagram
    participant TCV as TextChunkingViewModel
    participant TFR as TextFileRepository
    participant BSR as BookSourceRepository
    participant AR as AudiobookRepository
    TCV->>TFR: GetSanitisedChunks(text, listener)
    TFR-->>TCV: OnFileChunked(chunks)
    TCV->>BSR: writeSource(projId, concatSource(chunks))
    BSR-->>TCV: onInsert(bookSourceId)
    TCV->>AR: insertTextBlocks(projId, chunks)  %% stamps byteSpans(chunks)
    Note over BSR,AR: file bytes and block offsets share one partition
```

### `SceneRepository` — idempotent scene persistence

Persists analyzer‑produced `SceneDraft`s (byte spans + raw valence/arousal) as `Scene` rows. `persistScenes(projectId, bookSourceId, drafts, analysisSource, listener)` first **deletes scenes overlapping** the drafts' byte range (half‑open overlap, matching `readSpan`) so re‑analysis never duplicates, then derives `primary`/`secondary` atmosphere via `MoodVocabulary.atmospherePair(v, a)` and `intensity_level` via `MoodVocabulary.intensityLevel(a)`, builds a stable `scene_uid`, and resolves participant `SceneCharacterCrossRef`s by name.

### The soundscape engine repositories

- **`AmbienceLibraryRepository`** — seeds the bundled **CC0** ambience catalog from `assets/ambience/manifest.json` on first run (`seedBundledAssetsIfEmpty`/`ensureSeeded`), inserting only CC0/public‑domain entries as global rows (`AmbienceAsset.project_id = null`), and resolves a bundled asset to a playable cached `File` (`resolveBundledFile`). The CC0 gate is enforced by `AmbienceManifestParser`.
- **`AmbienceManifestParser`** (+ `AmbienceManifestEntry`) — pure, `Context`‑free JSON parser that partitions manifest entries into *shippable* (CC0/PD) vs *rejected*, and never silently returns empty (throws on malformed/missing manifest).
- **`AmbienceGenerationRepository`** — BYO‑key ElevenLabs ambience generation (see [Network Layer](network-layer.md)): pure `buildPrompt(...)`/`shouldGenerate(...)` (dedup by `(effect_key, intensity_level)`), and an async `generateForAtmosphere(...)` that caches results as `GENERATED` `AmbienceAsset` rows.
- **`SoundscapeInput`** — the immutable "placed input" record (`file`, `role`, `volume`, `[startUs,endUs]`, `looping`, `oneShotTimesUs`) that `AudioMixingRepository.mixSoundscape` consumes. See [Audio Pipeline](audio-pipeline.md).

### Multi‑format document ingestion

`DocumentImportRepository.extractText(uri, DocumentExtractionListener)` dispatches by MIME type / filename to a format extractor; each extends `BaseDocumentRepository` (which runs the parse on a single‑thread `extractionExecutor` and maps failures to `onError` / DRM to `onDrmProtected`):

| Format | Extractor | Mechanism | DRM handling |
|--------|-----------|-----------|--------------|
| TXT | `TxtFileRepository` | UTF‑8 decode | — |
| EPUB | `EpubFileRepository` | unzip → OPF spine order → jsoup XHTML→text | rejects if `META-INF/encryption.xml` present |
| PDF | `PdfFileRepository` | PDFBox‑Android `PDFTextStripper` | `InvalidPasswordException` → `DrmProtectedException` |
| DOCX | `DocxFileRepository` | unzip `word/document.xml` → SAX text collection | corrupt/protected files fail safely |

`ExtractionException` (non‑DRM failures) and `DrmProtectedException` are the two checked exceptions; the UI surfaces them so the user can supply an unprotected file.

### `util/` helpers (pure, unit‑testable)

`ChunkOffsets` (byte‑span math), `SpanResolver` (previous‑block span for NER context), `MoodVocabulary` (10 valence‑arousal atmosphere families + intensity bucketing), `CastReconciler`/`CastOp`/`CastChangeEvent` (cast diff planning + UI feed), `AliasMatcher` (Jaro‑Winkler candidate clustering with a surname‑only guard — nominates, never auto‑merges), `RetryBackoff` (exponential delays), and the preference readers `ChunkingPreferences`, `SoundscapePreferences`, `VoicePreferences` (on‑device vs OpenAI voice mode + gender‑pooled voice round‑robin).

## Conventions & patterns

- Construct repositories with `Application`; never hold an `Activity`/`Fragment` context.
- Mutations: submit to the owned executor and report via a listener; reads: return Room `LiveData` (or a `…Sync` query when already off‑main).
- Keep non‑trivial decisions in a `Context`‑free `util/` helper; the repository just orchestrates IO + DB around it.
- Idempotency by construction: delete‑by‑range (scenes) / delete‑before‑insert (NER lines) / self‑guarding seeds (ambience, back‑fill) so retries and resumes are safe.
- Per‑block / per‑line file names are derived deterministically (see [Audio Pipeline](audio-pipeline.md)).

## Interactions / dependencies

- `AudiobookRepository`/`BookSourceRepository`/`SceneRepository` → [Data Persistence](data-persistence.md).
- `DocumentImportRepository` → `TextFileRepository` → `BookSourceRepository` + `AudiobookRepository` form the ingestion chain (driven by `TextChunkingViewModel`).
- `GptApiRepository`/`AmbienceGenerationRepository` → [Network Layer](network-layer.md); `TtsRepository`/`AudioMixingRepository`/`AmbienceLibraryRepository`/`MediaStorageRepository` → [Audio Pipeline](audio-pipeline.md).
- All listeners live in `data/listeners/` — see [Concurrency & Async Model](concurrency-and-async.md).

## Gotchas & tech debt

- **`TextBlock.text` is a cache, not the source of truth** — read block/scene text via `BookSourceRepository.readSpan(...)` off the main thread; call `backfillLegacyProject` first for pre‑v6 projects (it throws `IOException` if no `BookSource` row exists).
- **`databaseWriteExecutor` is an 8‑thread pool** — chain dependent writes inside the previous listener callback (the import flow deliberately nests `insertTextBlocks` inside the `writeSource` callback so offsets and file bytes share one partition).
- **Dead/experimental chunking code**: `chunkFileData`, `sanitiseChunk`, `sanitiseFileContents` are retained but superseded by `processText` + token‑budgeted `GetSanitisedChunks`.
- **`AmbienceGenerationRepository` endpoints/pricing are a mid‑2026 snapshot** carrying a "re‑verify before shipping" note; bundled‑asset licenses are asserted, not independently verified.
- **Soundscape mixing is "v1"** — mixer‑wide looping only, no per‑input crossfade/ducking/end‑time; see [Audio Pipeline](audio-pipeline.md).
- `GptApiRepository`'s constructor still has leftover empty‑key scaffolding; `StopChunking()` flips a flag checked at run boundaries (an in‑flight read isn't interrupted).

## Related docs

- [Data Persistence (Room)](data-persistence.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Concurrency & Async Model](concurrency-and-async.md)
- [ViewModel Layer](viewmodel-layer.md)
</content>
