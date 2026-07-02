# data — the data layer

Local DOX contract. Parent: [app/CLAUDE.md](../../../../../../../CLAUDE.md). Authoritative deep-dives: [docs/architecture/](../../../../../../../../docs/architecture/index.md) (repository, data-persistence, network, audio-pipeline, concurrency).

## Purpose

All I/O and heavy logic: multi-format ingestion, chunking, OpenAI calls, scene/soundscape analysis, Room persistence, audio synthesis/mixing. ViewModels orchestrate; this layer does the work.

## Ownership

`repository/`, `local/` (Room), `network/` (OpenAI Gson POJOs incl. strict JSON-Schema response formats), `analysis/` (scene/soundscape pipeline), `listeners/`, `singletons/`. Phase-5 scene-aligned baking: `SoundscapeInputBuilder` (`durationsFromClips` for real measured clip durations; `buildWindows` → per-scene `SceneWindow`s with bed carry-over flags, unscheduled BED layers and scheduled one-shots) → `BedSegmentPlanner` (pure: merges same-bed windows across scene cuts, emits exact-length segments with piecewise-linear gain envelopes — fades/crossfades/volume ramps) → `AmbienceRenderRepository.renderAmbienceTrack` (composes the page's WHOLE ambience bus — segments loop-filled with baked envelopes + scheduled one-shots — into ONE exact-page-length 16-bit WAV, int-accumulated with saturation clipping; deterministic, no DB). One track by design: the `android_audio_mixer` divides every sample by its input count (and its `setStartTimeUs` is an in-source trim — output placement is `setStartOffsetUs`), so the mix is always narration + 1 ambience input at constant loudness.

## Local Contracts

- **Async, never blocking:** DB writes run on `AudiobookProjectDatabase.databaseWriteExecutor`; network goes through `OkHttpSingleton`'s dispatcher; results return via listeners (`ApiResponseListener`, …) → `LiveData.postValue`. **Sanctioned sub-pattern:** repositories may expose SYNCHRONOUS helpers explicitly documented as must-run-on-a-background/DB-executor thread (`ensureSeeded`/`ensureBundlesSeeded`, `getByProjectIdSync`, `resolveProjectSoundscapeSync`, `renderAmbienceTrack`, `getDurationUs`) — callers already on the executor invoke them directly; never from the main thread.
- **`gpt-5.4` is a reasoning model:** requests use `reasoning_effort` + `max_completion_tokens`, never `temperature`/`top_p`/`frequency_penalty`/`presence_penalty`/`max_tokens` (rejected) — see `GptChatRequest`.
- **Room:** `version = 10` with written migrations `MIGRATION_2_3`…`MIGRATION_9_10`, guarded by `MigrationTest` (androidTest). `fallbackToDestructiveMigration()` is still the last resort — a schema change WITHOUT a new migration + test wipes user data.
- **`BlockState` lifecycle:** `NOT_REQUESTED → WAITING_RESPONSE → NOT_REVIEWED → REVIEWED`, plus `ERROR`.
- **Ambience licensing gate (tier-aware):** `AmbienceManifestParser.isShippableForTier` — CC0/public-domain ships in any tier; `ElevenLabs-Generated` ships ONLY pre-baked in `FREE_BUILTIN` bundles (ElevenLabs support confirmed free non-IAP-gated distribution; §9c forbids SELLING the output, so IAP bundles must stay CC0/commissioned); all other licenses never ship raw. Never relabel a license to pass the gate — see [tools/soundscape](../../../../../../../../tools/soundscape/CLAUDE.md). Seeding self-heals: rows the gate no longer allows for their bundle's tier force a purging re-seed (`AmbienceLibraryRepository.isSeedCurrent`, JVM-tested).
- **Play Billing (no backend, by design):** `BillingRepository` is the only billing surface — one process-wide `BillingClient` (buy-forever INAPP products), client-side entitlements via `queryPurchasesAsync`. Ownership lands ONLY as `SoundBundle.owned` flips on `databaseWriteExecutor`; UI observes Room LiveData (`BundleRepository.getAllBundlesLive`), never billing callbacks. Incremental `PurchasesUpdated` events may only GRANT; only a full entitlement query may revoke; a failed query never touches ownership; `FREE_BUILTIN` rows are never billing-touched (pure `ownershipChanges`, JVM-tested). Never log purchase tokens. `minSdk 29` + no desugaring: no `List.of`/`Map.of` etc. (API 30+) in this layer.
- **Mixer safety (`AudioMixingRepository`):** constructing `AudioMixer(outputPath)` TRUNCATES the output file, and starting it with zero inputs throws unchecked — so never feed an input at the output's own path (`excludeOutputFile`, JVM-tested) and never start on an empty list. The stitch path reports via `MixingProcessListener` (`onProgress`/`onEnd`/`onError` — exactly one of `onEnd`/`onError` per job); mixer failures must reach `onError`, never be swallowed (hang) or thrown on the executor (process death).
- Prefer `GetSanitisedChunks`/`processText`; `chunkFileData`/`sanitiseChunk` are dead experiments.

## Work Guidance

- NER attribution: use the model's `canonical_name`, never the bare surface form; unresolved dialogue speaker → `Unknown`, never `Narrator`; keep line writes idempotent.

## Verification

- Unit: `./gradlew :app:testDebugUnitTest` (parsers, ingestion/DRM, manifests under `src/test/.../data/`). Instrumented: `:app:connectedDebugAndroidTest` (`MigrationTest`, PDF DRM/extraction, scene idempotency).

## Child DOX Index

_No child contract docs below this node yet._
