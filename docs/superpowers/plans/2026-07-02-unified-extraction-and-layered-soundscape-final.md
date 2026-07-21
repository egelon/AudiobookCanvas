# Plan: Unified extraction + scene-aware layered soundscape (consolidated, decisions resolved)

**Status:** APPROVED & EXECUTED — this is the consolidated plan the `music` branch was built
against. It supersedes the two 2026-06-30 proposals (which retain historical design
rationale): [`2026-06-30-unified-per-chunk-extraction.md`](2026-06-30-unified-per-chunk-extraction.md)
and [`2026-06-30-layered-soundscape-scene-graph.md`](2026-06-30-layered-soundscape-scene-graph.md).

**Implementation record (phase → commits):**

| Phase | Commits | Notes |
|---|---|---|
| 0–2 schema / unified call / carry-state / parser | `447a476` | |
| 3 orchestration goes live | `0ee71d5` | |
| 4 cue→asset resolution + genre bundles | `b63ebf0` | |
| 5 scene-aligned baking | `eb2ec78`, `8cdb109` | single-track ambience bus (`renderAmbienceTrack`) replaced per-window pre-render; planner geometry fixes |
| licensing amendment | `ac3ce11` → `b51ee95` | see below |
| 6 billing/store + doc reconcile | in progress (this doc is part of it) | |

**Supersession (2026-07-04):** the **"Audio unit"** decision below ("no scene-as-chunk; only
audio is scene-aligned") is superseded by
[`2026-07-04-scene-anchored-domain-model.md`](2026-07-04-scene-anchored-domain-model.md) —
scenes become the review + audio unit, lines anchor to `BookSource` byte spans, `TextBlock`
demotes to a transient extraction chunk. Everything else in this plan stands.

**Amendment (2026-07-02, supersedes the "Asset sourcing" row below):** ElevenLabs support
confirmed generated SFX may ship **pre-baked into the app when NOT gated by an IAP** — §9(c)
only forbids selling the output as standalone files. The gate is therefore **tier-aware**
(`AmbienceManifestParser.isShippableForTier`): CC0/PD ships in any tier;
`ElevenLabs-Generated` ships only in `FREE_BUILTIN` bundles; **sold (IAP) packs must still be
CC0/commissioned**. The free tier is audible with the generated bundles in all builds.

---

## Context

The app turns books into multi-voice audiobooks and is meant to lay a **videogame-style layered ambient soundscape** under the narration. Two problems drove this design pass:

1. **Background audio is effectively silent / the soundscape model is wrong.** The old selector collapsed each scene to one (valence, arousal) mood point and picked exactly one bed + ≤2 one-shots — structurally incapable of overlaying the several concurrent sound sources a scene actually contains (rain bed + fireplace bed + banquet bed + thunder one-shots).
2. **The extraction pipeline made 3 separate LLM calls per chunk** (cast-update, NER, scene-detection), the cast/scene/NER could drift, and scene-straddle carry-forward state lived only in memory (lost on an app kill).

This plan unifies extraction into **one structured call per chunk**, makes **genre + cast + scene-roles emerge progressively** via a persisted carried-reasoning chain, models a scene's sounds as **genre-neutral semantic cues resolved to genre-specific bundle assets in deferred deterministic code**, and bakes audio **scene-aligned** for seamless transitions.

## Resolved decisions

| # | Decision |
|---|---|
| Language | Detected from the **first page only**, once (chunking needs the dialogue chars first). |
| Genre | **Emerges progressively**: kept in the prompt every chunk with a persisted **reasoning scratchpad** fed back each chunk; refine until confident. Default on; "Automatically detect book genre" override. |
| Prev-chunk context | Send **generous context** — up to the full previous chunk (chunks are small; more context helps). |
| Character `type` | **Two axes**: `role` (narrative function) + `prominence` (narrative weight). Both refined across chunks via the never-downgrade upgrade path. |
| Carry-forward state | **Persisted to the DB** (`ProjectProcessingState`: open scene + genre reasoning/label/confidence + last chunk), so straddle + reasoning survive an app kill. |
| Soundscape picks | LLM emits **genre-neutral semantic sound cues** inline; a **deterministic code pass binds cues → genre-specific owned-bundle assets** once genre is confident (re-runs free). No LLM re-pass. |
| Audio unit | **Scene-aligned baking**: block page audio regrouped by owning scene byte-span; beds merge across scene cuts (carry-over) with crossfades; the whole ambience bus is composed into ONE exact-page-length track so the 2-input mixer keeps constant loudness. |
| Network | One call, ~180s OkHttp timeout + generous `max_completion_tokens` + `reasoning_effort: low` + parse-partial. Streaming/background mode → `future-edits.md`. |
| Monetization | Play Billing **buy-forever**, **bundled-but-locked** packs, no backend. |
| Asset sourcing | ~~Sold packs = CC0/commissioned; ElevenLabs only BYO-key baked-into-output~~ **AMENDED — see header:** ElevenLabs output ships pre-baked in FREE_BUILTIN; sold (IAP) packs = CC0/commissioned. |

## Pipeline (as built)

1. **Import** → immutable per-project UTF-8 `BookSource` file + byte-offset chunks (`TextBlock`s).
2. **Language + dialogue chars** from page 1, once (`detectLanguage`).
3. **Per-chunk unified call** (`GptApiRepository.extractChunk`, `ChunkExtractionResponseSchema`): refine `book_profile` (genre reasoning) + `cast` (two-axis) + `scene_breakdown` (with semantic `sound_cues`) + `ner_block`. Chunk-0 two-step (no NER until a cast exists). Parse-partial: each top-level section validated independently; unknown `sound_cues[].key`s dropped against `SemanticVocabulary`.
4. **Soundscape resolution** (deferred, deterministic): `SoundscapeSelector.resolveLayers` binds every scene's cues → owned-bundle `AmbienceAsset`s → `SceneLayer` rows (project-genre bundle → core → nearest-V-A; intensity variant; prominence → bed-bus budget; unowned-genre cue → fallback + upsell signal). `@Transaction replaceLayersForScene` keeps the swap atomic.
5. **Scene-aligned bake**: real per-clip durations captured at stitch time → `SoundscapeInputBuilder.buildWindows` (byte spans → µs windows, carry-over flags) → `BedSegmentPlanner` (merge same-bed windows across cuts; exact-length segments with piecewise-linear gain envelopes — fades/crossfades/ramps) → `AmbienceRenderRepository.renderAmbienceTrack` (whole bus composed into ONE exact-page-length WAV: loop-fill, envelopes, scheduled one-shots, saturation clipping) → mixed with narration as exactly 2 inputs.

## Sound bundle structure (see `docs/soundscape-implementation/AMBIENCE_MANIFEST.md` for the live manifest format)

- **`core`** — genre-neutral physical sounds; always owned, free.
- **Genre bundles** (`fantasy`, `scifi`, …) — realize shared semantic keys with genre-specific files and add genre-unique keys. Resolution precedence: project-genre → core → nearest-V-A among owned.
- **`SoundBundle`** row per bundle (`tier` FREE_BUILTIN|IAP, `sku`, `owned`, `installed`); `AmbienceAsset.bundle_id` is a logical FK. FREE_BUILTIN seeds owned=1; IAP rows flip on a verified Play Billing purchase.
- **Semantic-key vocabulary**: 150 genre-neutral keys (curated UCS/AudioSet subset), lives as `SemanticVocabulary` and is sent in the prompt.

## What we're NOT doing

- No Responses-API / background-mode / streaming migration now (→ `future-edits.md`).
- No scene-as-chunk for NER (extraction stays fixed-chunk; only audio is scene-aligned).
- No change to voice synthesis routing beyond consuming `prominence` for pool priority.
- No hosted ElevenLabs tier; no backend for billing (client-side entitlements, accepted).

## Phases

- **Phase 0–2** — schema/data foundation; runtime + carry-state; extraction persistence fan-out + parse-partial. ✅ `447a476`
- **Phase 3** — orchestration: `ProcessTextFileViewModel` single-call loop, resume from persisted carry-state, legacy call sites retired. ✅ `0ee71d5`
- **Phase 4** — soundscape resolution: `resolveLayers`, `SoundBundle`/`BundleRepository`, per-bundle manifests + semantic keys, deferred resolution on genre confidence. ✅ `b63ebf0`
- **Phase 5** — scene-aligned baking: real durations, scene windows, bed-segment planner, single-track ambience render, carry-over/crossfade. ✅ `eb2ec78` + `8cdb109`
- **Phase 6** — Play Billing buy-forever store for bundled-but-locked packs; CC0/commissioned sourcing (now needed only for sold packs); reconcile plan docs (this document). 🔄

## Verification

- Compile: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit + Room: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- Manual end-to-end: fresh project → one unified call/chunk (chunk-0 two-step); genre refines and stops being requested once confident; kill mid-book and resume (open scene + reasoning survive); straddling scene closes correctly; soundscape audibly layered and seamless across cuts; unowned-genre scene falls back + surfaces upsell; long chunk holds under the 180s timeout.
