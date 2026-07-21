# Plan: Scene-anchored domain model (spans over BookSource; scenes as the review + audio unit)

**Status:** PHASES 1–6 EXECUTED (2026-07-04/05, branch `music`; Phases 1–3 and 6 subagent-built,
4–5 inline; full unit suite + assembleDebug green). Phase 6 additions: per-scene `translateScene`
call (gpt-5.4, strict schema, all-or-nothing parser), `lineTranslation` writes + per-language
glossary carry-forward, `resolveSpokenText` + active-lang clip keys inside the orchestrator only,
lang-suffixed translated pages (`_<lang>`; the ORIGINAL page name stays unsuffixed — deviation
from the plan text to preserve the device-tested name), language-filtered playback with no
cross-language fallback, multi-language GC live-set (all langs' clips stay warm across toggles),
and display-only translated text on the review screen. Outstanding: on-device run of the
translated end-to-end bake (bg/fr on-device voice availability, real translate call). Notable deviations from the letter of the plan: Phase 1 was additive
(destructive drops deferred into Phase 5's v13 cut); `TextBlock.text`/`generated_audio_path` and
the `TextBlock` naming helpers survive because `MediaStorageRepository` (parallel-session-owned)
and the legacy-clip GC still reference them; the clip key hashes 16 bytes of SHA-256 (not full);
resume-point keys changed to scene ids. Supersedes the **"Audio unit"** decision of
[`2026-07-02-unified-extraction-and-layered-soundscape-final.md`](2026-07-02-unified-extraction-and-layered-soundscape-final.md)
("no scene-as-chunk; only audio is scene-aligned"): scenes now become the **review and audio
unit** the user sees, and `TextBlock` demotes to a transient extraction-chunk record. Everything
else in the 2026-07-02 plan (unified per-chunk call, carry-forward, cue→asset resolution,
single-track ambience bus, billing) stands.

## Context

`TextBlock` currently conflates three unrelated jobs: (1) the token-budget API-request unit for
the unified extraction call, (2) the review + audio unit (`CharacterLine` FK, review screens,
`textBlock_<id>_Line_<n>` clip naming, one baked page per block), and (3) a text container
(already just a cache since `BookSource`). The token budget is an OpenAI constraint, not a
narrative one — blocks cut mid-scene, scenes straddle blocks, and the unit the user reviews and
hears is an artifact of chunking math. The user has confirmed the pivot: scenes are the unit.

**Key insight:** don't re-parent `CharacterLine` from `TextBlock` to `Scene` — that repeats the
mistake, because scene boundaries are LLM-detected and will change (re-detection, future
merge/split). Instead, anchor lines to the book itself and make container membership a query.

## Principle

> **One source of truth (`BookSource` bytes); everything else is a `[start, end)` byte span over
> it; containers are overlap queries, never parent FKs. Store user intent; derive pipeline
> status.**

## Resolved decisions

| # | Decision |
|---|---|
| Line anchoring | `CharacterLine` gets `project_id` + `start_offset`/`end_offset` (UTF-8 byte span); the `text_block_id` FK and `start_index` are dropped. Ordering = `start_offset`. |
| Scene membership | A line belongs to the scene containing its **start byte** (never ambiguous for straddlers). Implemented as the same half-open overlap query `SceneDao` already uses. |
| Tiling invariant | Scenes must **tile** `[0, byte_length)` — contiguous, non-overlapping, no gaps. A deterministic repair pass runs after persist (clamp overlaps, extend to fill gaps, snap at chunk joins). Pure + JVM-tested. |
| Chunk demotion | `TextBlock` → `ExtractionChunk`: `project_id`, span, request state, retry metadata only. No text cache (use `readSpan`), no audio columns, no `background_track_*`. Users never see it. |
| State split | `ChunkState` = `NOT_REQUESTED → WAITING_RESPONSE → DONE / ERROR` (pure request lifecycle). Scene review readiness is **derived** ("all chunks overlapping my span are DONE"); the scene **stores** only the user decision (`REVIEWED`). `BlockState`'s `NOT_REVIEWED/REVIEWED` values move to the scene lifecycle. |
| Clip cache | **Content-addressed**: `clip_<hash(voiceMode \| resolvedVoice \| text \| emotion)>.mp3`. Existence == validity holds by construction; the coupled purge machinery (`purgeLineClips*`, `sameLines` cache-warm check, `.voice_mode` marker) is deleted and replaced by an **orphan GC sweep** (delete clips whose key no current line produces; run before bake / on project open). Speaker identity is deliberately NOT in the key — same voice + text + emotion ⇒ same sound ⇒ shared clip (dedup win). |
| Page unit + naming | One baked page per scene, name **derived** (not stored): `<projectId>_scene_<sceneId>.mp3`. Player playlist = scenes ordered by `start_offset`. |
| Ambience | Rendered per scene page: exactly this scene's `SceneLayer`s. `BedSegmentPlanner` stays (multi-bed scenes still need envelopes/loop-fill) but the cross-scene crossfade-within-a-page geometry disappears. Pages get **fade-in/out tails at edges**; true cross-scene crossfade is deferred → `future-edits.md`. |
| Migration | **None.** App is unpublished, sole developer/tester: bump to v12 with NO `MIGRATION_11_12`; `fallbackToDestructiveMigration()` (or uninstall/reinstall) wipes dev data. Existing chain + `MigrationTest` stay as history (still validate 2→11). Amend the `data/CLAUDE.md` contract: additive migrations become mandatory at first published release; until then destructive resets are acceptable. |
| Legacy removal | `MusicTrack` (and `background_track_id`) dropped outright in the same cut. `EditHistory` untouched (out of scope). |

## Schema after the cut (v12)

- `characterLine`: `id`, `project_id` (FK CASCADE), `start_offset`, `end_offset`,
  `character_name`, `line`, `emotion`. Index on `(project_id, start_offset)`.
- `extractionChunk` (renamed from `textBlock`): `id`, `project_id` (FK CASCADE),
  `start_offset`, `end_offset`, `state` (`ChunkState`), retry metadata.
- `scene`: as today + `reviewed` (or extended `state` values `DETECTED → REVIEWED`); no stored
  audio path (derived naming).
- Dropped: `musicTrack`, `textBlock.text`/`generated_audio_path`/`background_track_id`/
  `background_track_volume`.

## Build order (each phase compiles + unit tests green)

1. **Schema cut** — reshape entities (v12, no migration), `ChunkState`, scene lifecycle,
   tiling-repair pass + tests, DAO overlap queries for lines
   (`getLinesInRange(projectId, start, end)` ordered by `start_offset`, delete-in-range for
   idempotent re-persist — the proven `SceneDao` pattern).
2. **Extraction persist** — NER persist computes each segment's byte span within the chunk span
   (the byte math lives with the existing `util/` span helpers) and writes span-anchored lines;
   scene persist runs the repair pass. Straddling scenes stop being special — their lines simply
   arrive from two chunk passes.
3. **Review UI flip** — `TextPreparationFragment` lists scenes (description + atmosphere already
   exist to render); `CharacterLinesFragment` takes `sceneId` nav arg, loads lines by overlap;
   readiness derived from chunk states; `REVIEWED` stored on the scene.
4. **Audio flip** — content-addressed clip keys + orphan GC; per-scene bake
   (`CharacterLinesViewModel`: query lines in scene span → synthesize missing clips → render
   this scene's ambience with edge fades → `bakePage`); `MediaStorageRepository` matching moves
   from block-id glob to key lookup; player orders pages by scene `start_offset`.
5. **Cleanup + docs** — delete purge machinery, `.voice_mode` marker, `MusicTrack`, dead
   `TextBlock` naming helpers; full DOX pass (`data/CLAUDE.md` contracts: clip cache, migrations
   stance, BlockState → ChunkState/scene lifecycle) + `docs/architecture/` reconcile.

## What this unlocks later (why spans, not FKs)

Chapters/bookmarks/edit-ranges are just more span types over `BookSource` — zero rework. Scene
merge/split is a span edit; lines re-derive membership automatically (only `SceneLayer` rows
need handling). Partial re-processing of any byte range = delete-lines-in-range + re-insert.
Scene-skip and chapter navigation in the player fall out of scene ordering. A different TTS
provider is one more component in the clip key.

## Amendment (2026-07-04, same day): four feature additions

Approved additions riding on the scene-anchored model. A–C are small; D (translation) is the
larger design. All four hang off the same new orchestration piece: a **per-scene job chain**.

### The per-scene job chain (`SceneAudioOrchestrator`)

After each chunk persists, compute scenes that just became **ready** (span fully covered by
`DONE` chunks) and run each through: **translate (if enabled) → synthesize missing clips →
render ambience → bake page**, sequentially on the write executor. Repository-level +
listener-driven (not fragment-VM-owned) so both the processing pass (auto mode) and
`CharacterLinesViewModel` (manual re-bake after review edits) drive the same chain.

### A. Auto-generate audio (settings toggle, default ON)

When ON, a scene entering **ready** is enqueued on the job chain automatically — the book
becomes a finished audiobook as extraction progresses, before review. `REVIEWED` stops gating
audio; it stays a user bookkeeping flag. Review edits after auto-generation are cheap by
construction: the content-addressed clip cache re-synthesizes only changed lines, then the
scene page re-bakes. Preference alongside the existing soundscape/voice prefs
(SharedPreferences, `util/`).

### B. Remove the cast-change feed from "Preparing Text File"

Delete the feed UI (`feedSection`/`feedContainer`, `renderFeed`, observer) and the VM plumbing
(`castFeed`, `castFeedBuffer`, `getCastFeed`, `pushCastEvents`). Keep `CastChangeEvent` itself —
it is `CastReconciler`'s return type and still flows through `onCastApplied`. The "Cast so far"
chip panel stays.

### C. First-person narrator → POV-character voice (auto, PER SCENE — dual-POV supported)

- **POV is a per-scene fact**: `scene_breakdown` emits a nullable `pov_character` (canonical
  name) per scene — null means third-person narration for that scene. Persisted as a nullable
  `pov_character_name` column on `scene`. Dual-POV books (alternating-chapter romantasy) fall
  out for free: each scene redirects independently.
- `book_profile` still gains `narration_pov` (`first_person`/`third_person`/`mixed`) as **carried
  reasoning context only** (keeps the model's per-scene attributions consistent across chunks);
  persisted on `AudiobookData` like genre. It never drives voice directly.
- Voice is a **dynamic redirect, not a copy**, resolved per scene at synthesis time: within a
  scene, Narrator lines use the scene's POV character's voice (merged character → follow
  `merged_into_id`; unresolvable name → fall back to the Narrator's own voice). Changing a POV
  character's voice retargets their scenes' narration automatically, and clip invalidation is
  free (resolved voice is in the clip key — the same narration text in an Elena-POV scene and a
  Lucien-POV scene yields two distinct cached clips, correctly).
- UI: `CharacterSettingsFragment` shows Narrator as "follows the scene's POV character" with its
  picker disabled whenever any scene carries a `pov_character`; pure third-person books keep the
  normal picker.
- Narrator lines stay emotion-undirected (existing contract) even in first person — revisit only
  if monologue sounds flat.

### D. Automatic translation (settings toggle + target language: Bulgarian, French)

**Decision: a separate per-scene translation pass storing an overlay, NOT translation inside the
unified extraction call and NOT a translated BookSource.** Original `BookSource` bytes remain the
only span space; translation is presentation data layered over lines.

- **Storage:** new `lineTranslation` table — `line_id` (FK→`characterLine` CASCADE), `lang`,
  `text`, unique `(line_id, lang)`. CASCADE means idempotent line re-persist drops stale
  translations for free. Multiple languages coexist; the settings dropdown picks the active one.
- **Consistency:** a per-language **translation glossary** (character-name renderings, recurring
  terms) carried forward scene-to-scene, persisted on `ProjectProcessingState`
  (`translation_glossary_json`) — the proven genre-reasoning carry-forward pattern.
- **The call:** `GptApiRepository.translateScene` — one call per scene (scenes are the natural
  coherence unit): input = ordered `{id, speaker, text}` lines + book context + glossary + scene
  description; strict JSON-schema output = `{id, translated_text}[]` + `glossary_additions`.
  Response ids must exactly match input ids (all-or-nothing per scene; retry/ERROR on mismatch).
  Same `gpt-5.4` infra, `reasoning_effort: low`. Emotion directions are NOT translated — they're
  model instructions, kept in English verbatim.
- **Spoken-text resolution:** one choke point `resolveSpokenText(line)` = active-lang translation
  row if enabled, else `line.line`. Used by synthesis, the review display, and clip-key
  computation. Clip key becomes `hash(voiceMode | voice | lang | text | emotion)` — toggling
  translation or switching language invalidates exactly the right clips with zero purge code.
- **Baked pages carry the language:** `<projectId>_scene_<sceneId>_<lang>.mp3` (original = source
  lang). Both language versions coexist on disk; the player plays the active language's pages.
  Language flip = re-bake missing pages only (clips per language stay cached).
- **Language split:** "language drives everything" splits into **source language** (chunking
  dialogue chars, NER, scene analysis — unchanged) vs **speech language** (TTS). OPENAI voices
  are multilingual → works as-is; ON_DEVICE voice filtering must filter by the TARGET locale when
  translation is on (bg/fr on-device voice availability is device-dependent — surface a warning
  if none).
- **Derived status:** a scene is "translated" when every line in its span has a row for the
  active lang — derived, never stored (store-intent-derive-status).

**Rejected alternatives:** (1) *translate inside the unified call* — extraction is already the
1–3 min long pole; full translated text ≈ doubles output tokens, couples translation retries to
extraction, chunk ≠ scene hurts coherence, and switching language later would force full
re-extraction. (2) *translate the whole book upfront into a second BookSource* — two
incompatible span spaces, full cost before anything is visible, review loses the original, and
toggling re-runs everything.

### Build-order impact

Items B (feed removal) and the preference scaffolding land in **Phase 3** (review-UI flip); the
job chain + auto-generate in **Phase 4** (audio flip); POV narrator is split — schema/prompt in
**Phase 2**, voice redirect in **Phase 4**; translation is a new **Phase 6** (schema is part of
the Phase-1 cut: `lineTranslation`, glossary column, `narration_pov`/`pov_character`).

## Testing

- New pure-logic JVM tests: tiling repair, membership tie-break, clip-key derivation, orphan-GC
  selection, per-scene window building (planner input without carry-over flags).
- Existing suites: parsers/ingestion untouched; `MigrationTest` unchanged (chain ends at 11);
  scene-idempotency instrumented test extended to lines-in-range.
- Device run required for: per-scene bake end-to-end, player ordering, edge fades.
