# Repository Layer

The `data/repository/` package holds the real work of the app. Repositories are the only thing ViewModels talk to for data; they wrap Room, OpenAI/ElevenLabs, document extraction, on‑device TTS, audio mixing, and file storage behind a uniform **non‑blocking, listener‑based** API. The package has grown well beyond the original six: it now also covers the **immutable source‑of‑truth store**, **scene persistence**, the **soundscape engine**, **multi‑format document ingestion**, and the **Play Billing entitlements** behind the sound‑pack store. This document explains the shared pattern, documents the load‑bearing repositories in depth, and catalogs the rest (several have their own deep dives).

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
| `AmbienceLibraryRepository` / `ElevenLabsSoundRepository` / `AmbienceManifestParser` | Soundscape asset catalog (bundled + generated) / ElevenLabs scene sounds | *this doc* / [Audio](audio-pipeline.md) / [Network](network-layer.md) |
| `SceneSoundSource` / `SoundGenRepository` / `BigModelGate` / `SoundGenModelRepository` | The scene job's sound step and on‑device sound generation (per‑book generated sounds, the big‑model lease, the model install) | *this doc* / [Audio](audio-pipeline.md) |
| `BundleRepository` | Sound‑bundle ownership reads/writes (Room) | *this doc* |
| `BillingRepository` | Play Billing: prices, purchase launch, entitlement sync | *this doc* |
| `DocumentImportRepository` (+ `BaseDocumentRepository`, `Txt/Epub/Pdf/Docx` extractors) | Multi‑format text extraction | *this doc* |
| `GptApiRepository` | OpenAI HTTP (NER, scene, cast, language, TTS) | [Network Layer](network-layer.md) |
| `TtsRepository` | Android on‑device `TextToSpeech` | [Audio Pipeline](audio-pipeline.md) |
| `PageBakeRepository` | Single‑pass page bake (decode → mix → AAC encode) | [Audio Pipeline](audio-pipeline.md) |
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

Constructed with `Application`; obtains the singleton DB and caches the relation DAOs (`projectWithMetadataDao`, `projectWithTextBlocksDao`, `textBlockWithDataDao`, `characterAliasDao`). All writes run inside `AudiobookProjectDatabase.databaseWriteExecutor`. Every project delete (`deleteProjectWithMetadataById`, `deleteProjectsWithMetadataByIds`, `deleteTextBlocksByProjectId`) is one helper, `deleteProjectsAndTheirAudio`: the rows, then the audio the rows do not own (baked pages in the app folder and in public Music, line clips no remaining project needs, generated sounds; the imported book's copy stays) — see [Audio Pipeline](audio-pipeline.md) and the data-layer contract. Rows first, files after, is what lets a scene job that is still running for the deleted project clean up after itself (`SceneAudioOrchestrator` runs the same `ProjectAudioCleanup.removeAudioOfDeletedProjects` as its last step when its project's row is gone). Before a delete, `loadProjectDeleteSummaries(ids, listener)` reads what the confirmation dialog says about each project (book title, project name, book file name, scene count) on the same executor; it is read-only and never fails the dialog. Beyond plain CRUD it now owns the **character‑identity logic** that keeps a consistent cast across independently‑processed chunks:

- **`insertTextBlocks(projectID, chunks, listener)`** — builds a `TextBlock` per chunk with a deterministic audio path and **stamps each block's `start_offset`/`end_offset`** from `ChunkOffsets.byteSpans(chunks)`.
- **`persistNerResult(projectId, blockId, blockStartOffset, blockText, GptCompletion, VoiceNameProvider, allowMint, listener)`** — the canonicalization core. `resolveCanonical` resolves each line's speaker via exact name → alias → fuzzy match; with `allowMint == false` an unresolved dialogue speaker snaps to `Unknown` (never `Narrator`). Since v12 every persisted `CharacterLine` is **span‑anchored**: `util/LineSpanMapper.mapSpans(blockStartOffset, blockText, lines)` locates each verbatim‑echoed NER line inside the block's source text (forward‑cursor match, best‑effort on model drift) and stamps `project_id` + `start_offset`/`end_offset` UTF‑8 byte spans. Persists are idempotent (prior lines for the block are deleted first). No write purges a cached clip: a changed line simply stops matching its content-addressed clip. See [Network Layer](network-layer.md).
- **Per-line clip cache** — the façade purges nothing on writes (the clips are content-addressed; the scene jobs' sweep removes the orphans). `clearLineClipCache(projectId, listener)` is the one user-driven clear, behind the project page's confirmed "Clear audio cache" button: it removes the clips THAT project produces and no other project needs (`ProjectAudioCleanup.sweepClipsNoOtherProjectNeeds`, the rule a project delete uses; Robolectric-tested in `ClearAudioCacheTest`), never the shared folder's whole content. See [Audio Pipeline](audio-pipeline.md) for the cache itself.
- **`updateCast` companions** — `buildRosterForProject`/`buildCastUpdateRoster` assemble the human‑readable roster string for the prompts; `applyCastUpdate(projectId, CastUpdate, VoiceNameProvider, listener)` runs `CastReconciler.plan(...)` to turn the LLM's cast into ordered `CastOp`s (`INSERT`/`MERGE`/`RENAME`/`SET_ATTRS`), applies them with **per‑op error isolation** (a UNIQUE collision on one op doesn't fail the chunk; tombstoned names can be revived), assigns voices to new characters via the `VoiceNameProvider`, and emits a `CastChangeEvent` feed for the UI.
- **`mergeSelectedCharacters` / `undoMerges`** — user‑driven, reversible character de‑duplication producing `MergeUndoRecord`s; `getAliasesForProject` loads the alias rows.
- **Reads** (`getTextBlocksWithDataByProjectId`, `getMetadataWithAllCharactersByProjectId`, …) return the DAO's `LiveData`.

### `TextFileRepository` — reading & chunking

Owns a single‑thread `fileOperationExecutor`, a `dialogueStartChar`/`dialogueEndChar` pair, and a `volatile boolean isCancelled`. Chunk sizing is now a **token budget** (via `jtokkit`), read from `ChunkingPreferences.getChunkSizeTokens` (default 2500, clamped 500‑10000), not a raw character count.

- **`processText(text, startChar, endChar)`** — the live segmentation, with the **dual strategy keyed on whether `dialogueStartChar == dialogueEndChar`**: a DOTALL quote regex for languages with distinct quotes (English `“ … ”`), or em‑dash‑per‑paragraph for same‑marker languages (Bulgarian `—`). `cleanText` collapses runs of whitespace. The marks are the LANGUAGE's (`GptLanguageIdentification`), not read from the text: in the quote branch a text with **no pair of the language's marks** is read with straight quotes `"` instead (`straightQuoteSpeeches`: a mark that starts a word opens a speech, the next mark that ends a word closes it, so a stray mark cannot flip the rest of the book); a text with at least one pair of the language's marks is never read that way.
- **`getTextStartSample(uri, FileSampleListener)`** — reads a sample for language detection.
- **`GetSanitisedChunks(text, FileOperationListener)`** — the live entry point: segments the text, combines the segments (as `"\n"`‑joined lines) into token‑budget‑bounded chunks (`buildChunks`), then fires `OnFileChunked(chunks)` (or `OnChunkingStopped`). Note it now operates on **already‑extracted text** handed in by `DocumentImportRepository`, not just a raw `.txt` read.
- **Paragraph starts.** The chunk strings join a narration run's paragraphs, so `buildChunks` reports beside each chunk where its paragraphs start (`util/ParagraphBreaks`, stored in `textBlock.paragraph_starts`); the strings themselves never change for it. Null when the file's layout does not show its paragraphs (a hard‑wrapped text without blank lines, i.e. most PDFs).
- **The budget rule.** A segment that fits the budget is never cut, so a text whose segments all fit chunks byte for byte as it always did (the canonical source and every byte offset come from the chunk strings); the one exception is the quote‑language text with none of its language's marks, whose straight quotes are now read as dialogue (above). A **narration** segment larger than the whole budget is cut by `util/SegmentCutter` from its uncleaned text (line breaks intact): every paragraph break → inside a paragraph still too large, every line break after a sentence end → sentence ends → whitespace (the last two into as few pieces as fit), never inside a word; each piece is then cleaned and becomes a line. Without it a book with none of the language's dialogue marks was ONE segment and ONE chunk at any chunk size. A **speech** segment (a known dialogue span) and a single word are never cut, so a line larger than the budget by itself is the one way a chunk can still exceed it.

```mermaid
flowchart LR
    T[extracted text] --> S[segments: speech / narration]
    S --> Q{narration larger<br/>than the budget?}
    Q -- no --> L[one line]
    Q -- yes --> C[SegmentCutter:<br/>paragraph → sentence-ending line break<br/>→ sentence end → whitespace]
    C --> L2[several lines]
    L --> P[collect lines until the next<br/>would pass the budget]
    L2 --> P
    P --> K[chunks]
```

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

Persists analyzer‑produced `SceneDraft`s (byte spans + raw valence/arousal) as `Scene` rows. `persistScenes(projectId, bookSourceId, drafts, analysisSource, listener)` first **deletes scenes overlapping** the drafts' byte range (half‑open overlap, matching `readSpan`) so re‑analysis never duplicates, then derives `primary`/`secondary` atmosphere via `MoodVocabulary.atmospherePair(v, a)` and `intensity_level` via `MoodVocabulary.intensityLevel(a)`, builds a stable `scene_uid`, carries the scene's `pov_character_name` (null = third‑person; drives the Narrator voice redirect), and resolves participant `SceneCharacterCrossRef`s by name.

**Tiling (v12):** `tileScenesSync(projectId, frontierEnd)` — a sanctioned synchronous must‑run‑on‑`databaseWriteExecutor` helper — loads the project's scenes, runs the pure `util/SceneTiler.repair` (overlaps: later scene wins its start; gaps: the earlier scene's mood lingers forward), and reconciles the DB (update changed spans, delete swallowed scenes). Precondition: `frontierEnd >=` the max persisted scene end. Called per chunk from `ProcessTextFileViewModel` **inside `persistScenes`' listener** (same executor task as the inserts — a separately submitted task could race the 8‑thread pool; the listener cannot), with the frontier = the furthest just‑persisted draft end; chunk advancement runs as that listener's continuation, so the next chunk is strictly ordered after this chunk's scene writes. `tileProjectToSourceLength(projectId, then)` runs the **final** end‑of‑extraction pass to the full `BookSource.byte_length` — guaranteeing scenes tile `[0, byte_length)` — and chains `then` (soundscape resolution) strictly after it.

### The soundscape engine repositories

- **`AmbienceLibraryRepository`** — seeds the bundled ambience catalog from the per‑bundle manifests `assets/ambience/<bundle_id>/bundle.json` (`ensureSeeded`/`ensureBundlesSeeded`, serialized on a process‑wide `SEED_LOCK`): per bundle it upserts a `SoundBundle` row (prior ownership preserved; `FREE_BUILTIN` owned by default) and inserts the gate‑allowed entries as global rows (`AmbienceAsset.project_id = null`), idempotent by bundle version with a self‑healing purge when a present row's license no longer passes the gate (`isSeedCurrent`, JVM‑tested). **Each bundle seeds inside `database.runInTransaction`** — the read‑then‑REPLACE upsert must be atomic against concurrent ownership writers (billing's `setOwned` runs on the same 8‑thread pool), or a just‑granted purchase read stale would be silently reverted. The tier‑aware licensing gate is `AmbienceManifestParser.isShippableForTier` (CC0/PD in any tier; ElevenLabs‑generated only pre‑baked in `FREE_BUILTIN`). `resolveBundledFile` resolves an asset to a playable cached `File`.
- **`AmbienceManifestParser`** (+ `AmbienceManifestEntry`) — pure, `Context`‑free JSON parser that partitions manifest entries into *shippable* (CC0/PD) vs *rejected*, and never silently returns empty (throws on malformed/missing manifest).
- **`ElevenLabsSoundRepository`** — the `elevenlabs` sound source (BYO‑key, see [Audio Pipeline](audio-pipeline.md) and [Network Layer](network-layer.md)): a synchronous `ensureSync(projectId, wants, genre)` for the scene job that buys the book's missing sounds one call at a time and stores them as its own `GENERATED` `AmbienceAsset` rows (`el:` keys, licence `ElevenLabs-BYO`), never bought again while their file exists; failures throw `PremiumFailureException` (no fallback to the packs). It replaced the unused `AmbienceGenerationRepository`.
- **`SceneSoundSource`** — the scene job's sound step (package‑private, used only by `SceneAudioOrchestrator`). `prepare(projectId, scene, useGeneration, progress)` makes the scene's sounds ready and writes its layers; it never throws and never costs the page. `writeLayersForSource` replaces the scene's `sceneLayer` rows in one transaction for the source in use: packs through `SoundscapeSelector.packLookup` (exactly what `SoundscapeResolutionRepository` writes), generation from the sounds the generator handed back. Layers are derived, so every job rewrites its own scene's.
- **`SoundGenRepository`** — on‑device sound generation (Stable Audio 3 small‑sfx through [`:soundgen`](../../soundgen/README.md)). `ensureGeneratedSync(projectId, wants, genre, listener)` is a sanctioned synchronous helper for a scene‑job thread: it turns the sounds a scene wants into the BOOK's own `GENERATED` `ambienceAsset` rows and WAV files under `filesDir/ambience_gen/<projectId>/`, generating only what is missing, as one engine batch on ONE static engine thread (a call with nothing missing is answered on the caller's thread, read-only, and never queues there), and returns an `Outcome` (assets by want, generated / reused / failed counts). It touches only its own rows (`license` `SA3-Generated`, effect key `gen:…`), replaces an out‑of‑date sound only after its replacement is stored, and never throws for a sound that cannot be made. `deleteProjectFiles` is called by every project delete (the rows go by CASCADE, the files only there).
- **`BigModelGate`** — the process‑wide big‑model lease (static, JVM‑tested). The generator brackets each batch with `acquireGenerator` / `releaseGenerator`; the two other big loaders bracket their load with `beforeOtherModelLoad` / `afterOtherModelLoad` (`CloudLlmRepository.clientFor` for the on‑device analysis model, `KittenTtsRepository.ensureEngine`). Generation waits for the analysis model to leave memory and asks a loaded Kitten to release; a load that arrives during a batch waits for the batch. The deadlock rules are in the data‑layer contract.
- **`SoundGenModelRepository`** — installs the four model files (URL, size and SHA‑256 pinned per file; resumable through the shared `ResumableDownload`; own plain OkHttp client) with the same public surface and process‑wide state as `KittenModelRepository`. `getModelDir()` is null until every file is present at its pinned size, so callers gate on `isInstalled()`.
- **`LocalModelRepository`** — copies an on‑device analysis model (`.gguf`) the user picked on the phone into external `files/llm_models/`, with process‑wide copy state, and makes it the model in use; an add‑on for one pass of the chain (`util/ModelAddOn`) is copied the same way and leaves the model in use as it is. Which file is used is `util/LocalModelFiles`' rule. Only builds with the engine (debug) offer it.
- **`SoundGenActivity`** — a process‑wide LiveData of what the generator is doing (idle / waiting with its reason: a hot phone, or one of the gate's / loading / generating with the engine stage / failed), posted by the scene job and read by the Preparing screen's generator card and the processing notification, like `ModelActivity` for the analysis model.
- **`SoundscapeInput`** — the immutable "placed input" record (`file`, `role`, `volume`, `[startUs,endUs]`, `looping`, `oneShotTimesUs`) that `AmbienceRenderRepository.renderAmbienceTrack` consumes. See [Audio Pipeline](audio-pipeline.md).

### `BillingRepository` + `BundleRepository` — sound‑pack entitlements (Play Billing)

Sound bundles are one‑time **INAPP** products ("buy forever", no subscriptions). **No backend by design** (accepted plan decision): there is no server‑side receipt validation — entitlements are established client‑side by querying Google Play, and `SoundBundle.owned` in Room **is** the entitlement. Ownership state reaches the UI only as Room LiveData (`BundleRepository.getAllBundlesLive()` → `SoundBundleDao.getAllLive()`), never through billing callbacks: `BillingLaunchListener.onFlowLaunched` only means the Play purchase sheet opened, while the purchase *result* arrives via the static `PURCHASES_UPDATED` listener and lands as a Room ownership flip.

- **Process‑wide client.** Google allows at most one `BillingClient` per process, so the client, connection flags, and pending‑action queue are `static`, guarded by `CLIENT_LOCK` (the `SEED_LOCK` precedent), and lazily built with the application context captured by the first constructed instance.
- **Connect‑then‑run.** Every query funnels through `ensureConnected`: run immediately if connected, otherwise queue a `PendingAction` (action + error callback) and start one connection — never blocked or busy‑waited. `onBillingSetupFinished(OK)` drains the queue **re‑posted to the main thread** via the **lazy `mainHandler()`** — lazy on purpose: an eager static `new Handler(Looper.getMainLooper())` would crash plain‑JVM unit tests that load the class for `ownershipChanges` (android.jar's `Looper` is a stub off‑device). Failed setup **and** a mid‑connect `onBillingServiceDisconnected` both fail every queued action through its error callback — terminal, so the UI never waits forever on a stranded call.
- **`refreshEntitlements(listener, authoritative)`** — the full `queryPurchasesAsync(INAPP)` sync: grant + acknowledge always, **revoke only when `authoritative`**. Automatic syncs (app start, store‑screen open) pass `false` — grant‑only — because Play's local purchase cache can momentarily lag a just‑completed purchase, and an authoritative reconcile against that stale snapshot would flip a bundle the user just paid for back to unowned. Only the user's explicit "Restore purchases" passes `true` (additionally revokes refunded skus). A failed query never touches ownership.
- **`queryPrices(skus, listener)`** — sku → formatted localized price, caching each `ProductDetails` for a later `launchPurchase`; null/blank/duplicate skus are skipped and skus without one‑time offer details are simply absent from the map.
- **`launchPurchase(activity, sku, listener)`** — **main‑thread‑only and never queued**: queueing would capture the `Activity` in a process‑lifetime static list (leak) and could pop the purchase sheet long after the user left the screen. If disconnected it fails fast with `SERVICE_DISCONNECTED` **and warms a reconnect** (`startConnectionIfNeeded`) so an immediate retry succeeds; without a prior `queryPrices` covering the sku it fails with `DEVELOPER_ERROR`. The `Activity` is used only for the synchronous launch call — never stored.
- **`PURCHASES_UPDATED` (static)** — incremental results may only **grant**, never revoke; `PENDING` purchases are ignored (they return through this listener when they complete); `ITEM_ALREADY_OWNED` triggers a grant‑only heal re‑sync so the Buy button doesn't dead‑end when the local table lags Play. Acknowledgement is fire‑and‑forget bookkeeping (Play auto‑refunds unacknowledged purchases after 3 days), not an entitlement gate.
- **`ownershipChanges(bundles, purchasedSkus, revokeMissing)`** — the pure, package‑visible, JVM‑tested diff: only rows with `tier == "IAP"` **and** a non‑empty `sku` participate — **`FREE_BUILTIN` rows are never billing‑touched in either direction** (their ownership belongs to seeding); without `revokeMissing` only grants are emitted.
- **Ownership writes** run on `databaseWriteExecutor` via `SoundBundleDao.setOwned(bundleId, owned)` — a **targeted single‑column UPDATE**: a whole‑row `update(row)` on the 8‑thread pool would clobber columns a concurrent writer (seeding, another sync) changed since the `getAll()` snapshot.
- **`BundleRepository`** — the thin ownership repository: `getAllBundlesLive()` (the store catalog + live ownership), `getOwnedBundlesSync()`/`getOwnedCatalogSync()` (background‑thread‑only reads for the soundscape resolver), and `setBundleOwned(bundleId, owned)` (the generic ownership hook — now the same targeted UPDATE; billing's own syncs live in `BillingRepository`).
- The listener trio **`BillingPricesListener`/`BillingSyncListener`/`BillingLaunchListener`** (`data/listeners/`) may fire on the main thread **or** a billing worker thread — publish with `postValue`. Purchase tokens are never logged (product/bundle ids only).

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

`ChunkOffsets` (byte‑span math), `SegmentCutter` (cuts a text larger than a budget at its best boundaries; the pieces join back to the text exactly), `SpanResolver` (previous‑block span for NER context), `MoodVocabulary` (10 valence‑arousal atmosphere families + intensity bucketing), `CastReconciler`/`CastOp`/`CastChangeEvent` (cast diff planning + UI feed), `AliasMatcher` (Jaro‑Winkler candidate clustering with a surname‑only guard — nominates, never auto‑merges), `RetryBackoff` (exponential delays), and the preference readers `ChunkingPreferences`, `SoundscapePreferences`, `VoicePreferences` (on‑device vs OpenAI voice mode + gender‑pooled voice round‑robin).

## Conventions & patterns

- Construct repositories with `Application`; never hold an `Activity`/`Fragment` context.
- Mutations: submit to the owned executor and report via a listener; reads: return Room `LiveData` (or a `…Sync` query when already off‑main).
- Keep non‑trivial decisions in a `Context`‑free `util/` helper; the repository just orchestrates IO + DB around it.
- Idempotency by construction: delete‑by‑range (scenes) / delete‑before‑insert (NER lines) / self‑guarding seeds (ambience, back‑fill) so retries and resumes are safe.
- Per‑block / per‑line file names are derived deterministically (see [Audio Pipeline](audio-pipeline.md)).

## Interactions / dependencies

- `AudiobookRepository`/`BookSourceRepository`/`SceneRepository` → [Data Persistence](data-persistence.md).
- `DocumentImportRepository` → `TextFileRepository` → `BookSourceRepository` + `AudiobookRepository` form the ingestion chain (driven by `TextChunkingViewModel`).
- `GptApiRepository`/`ElevenLabsSoundRepository` → [Network Layer](network-layer.md); `TtsRepository`/`PageBakeRepository`/`AmbienceRenderRepository`/`AmbienceLibraryRepository`/`MediaStorageRepository` → [Audio Pipeline](audio-pipeline.md).
- `SceneAudioOrchestrator` → `SceneSoundSource` → `SoundGenRepository` → `:soundgen`'s `Sa3Engine`, with `BigModelGate` between the generator, `CloudLlmRepository` (on‑device analysis model) and `KittenTtsRepository` → [Audio Pipeline § Sound source](audio-pipeline.md).
- `BillingRepository`/`BundleRepository` → Google Play Billing + the `soundBundle` table ([Data Persistence](data-persistence.md)); the store screen lives in [Presentation Layer](presentation-layer.md), its ViewModel in [ViewModel Layer](viewmodel-layer.md).
- All listeners live in `data/listeners/` — see [Concurrency & Async Model](concurrency-and-async.md).

## Gotchas & tech debt

- **`TextBlock.text` is a cache, not the source of truth** — read block/scene text via `BookSourceRepository.readSpan(...)` off the main thread; call `backfillLegacyProject` first for pre‑v6 projects (it throws `IOException` if no `BookSource` row exists).
- **`databaseWriteExecutor` is an 8‑thread pool** — chain dependent writes inside the previous listener callback (the import flow deliberately nests `insertTextBlocks` inside the `writeSource` callback so offsets and file bytes share one partition).
- **Dead/experimental chunking code**: `chunkFileData`, `sanitiseChunk`, `sanitiseFileContents` are retained but superseded by `processText` + token‑budgeted `GetSanitisedChunks`.
- **A chunk can still exceed the chunk size** when one dialogue span (or one word) is larger than it alone: speech is never cut. And the chunker knows only the language's marks plus the straight‑quote fallback: a book typed with another convention (single quotes, guillemets in an English book) chunks within the budget, but its dialogue stays inside narration lines there.
- **Bundled‑asset licenses are asserted, not independently verified.** (The ElevenLabs sound endpoint, model and request fields are those of the 2026‑12‑02 premium spec, `docs/superpowers/specs/2026-12-02-premium-cloud-voices-design.md`, which lists its sources.)
- **No dynamic ducking of ambience under speech** — the single‑pass bake mixes the pre‑rendered ambience bus at its planned gains regardless of narration content; see [Audio Pipeline](audio-pipeline.md).
- **Billing invariants (violating any of these loses or corrupts purchases):** automatic entitlement syncs are **grant‑only** — only the user's explicit "Restore purchases" may revoke; ownership writes must stay the targeted `setOwned` UPDATE (a whole‑row `update(row)` clobbers concurrent writers); `launchPurchase` is main‑thread‑only and must never be queued; the main‑thread `Handler` must stay lazy so plain‑JVM tests can load `BillingRepository`; bundle seeding must stay inside `runInTransaction`.
- `GptApiRepository`'s constructor still has leftover empty‑key scaffolding; `StopChunking()` flips a flag checked at run boundaries (an in‑flight read isn't interrupted).

## Related docs

- [Data Persistence (Room)](data-persistence.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Concurrency & Async Model](concurrency-and-async.md)
- [ViewModel Layer](viewmodel-layer.md)
</content>
