# Unified per-chunk extraction (one call: book metadata + cast + scenes + NER)

> **SUPERSEDED (2026-07-02).** Consolidated — decisions resolved — into
> [`2026-07-02-unified-extraction-and-layered-soundscape-final.md`](2026-07-02-unified-extraction-and-layered-soundscape-final.md)
> and implemented on the `music` branch (commits `447a476`, `0ee71d5`). This document
> remains as historical design rationale only.

**Branch:** `music`
**Status:** Proposed (not yet implemented)
**Relates to:** `2026-06-30-layered-soundscape-scene-graph.md` (consumes the scenes this
produces), `future-edits.md` (background-mode deferral).
**Supersedes (when landed):** the **two separate calls per chunk** — cast-update
(`updateCast` / `CastUpdateResponseSchema`) + NER (`getCompletion`) from
`2026-06-29-sequential-incremental-ner.md` — **and** the **separate** dedicated scene call
(`detectScenes` / `SceneDetectionResponseSchema`, `ProcessTextFileViewModel.runSceneDetection`).

---

## 1. Why

Today a single chunk costs **three sequential LLM round-trips**: cast-update (Call A), NER
attribution (Call B), and a dedicated scene-detection call — each re-sending the chunk text,
each with its own schema, parser and listener. The cast the NER call sees and the cast the
scene call sees can drift, and scene participants need not agree with NER speakers.

This design collapses those into **one structured call per chunk** that returns the book
metadata (first chunk only), the evolving reconciled cast, the chunk's scene breakdown, and
the NER block — in one response, from one context. The wins (established in the red/blue
analysis and confirmed against the OpenAI docs):

- **Coherence** — NER attributes lines using the *exact* cast reconciled in the same context;
  scene participant lists and NER speakers are mutually consistent.
- **Chunk sent once** — the chunk text is tokenized a single time instead of 3×.
- **Fewer round-trips / less plumbing** — one schema family, one parser, one persist
  transaction per chunk; far less callback choreography.

**Feasibility (OpenAI docs, verified 2026-06-30):** capacity is not the constraint —
gpt-5-family models carry a ~1.05M context and **128k max output tokens**, and Structured
Outputs allows **5,000 properties / 1,000 enum values / 120k string chars** with **5 levels
of nesting**. The merged response (a few thousand tokens) sits far inside all of these. The
real risks are operational, not conceptual, and are addressed in §6:
1. a single long reasoning response tripping the network read timeout (the documented reason
   scene detection was originally split out), and
2. a too-tight token budget making the model spend its allowance on hidden reasoning tokens
   and return truncated/`incomplete` JSON.

---

## 2. The unified per-chunk call (core design)

For chunk `i` (0-based), with `roster` = the project's current active cast and `prev` =
`block[i-1].text` (empty for the first chunk), one call returns a single JSON object whose
**present sections depend on state**:

| Section | When present | Content |
|---|---|---|
| `book_metadata` | **only until established** (typically chunk 0) | `title`, `author`, `language`, `genre` |
| `cast` | always | the **complete evolving, reconciled** character list (see §2.2) |
| `scene_breakdown` | always | scenes overlapping this chunk: continued-from-previous, new, continuing-to-next |
| `ner_block` | always **except the first call** (see §2.3) | the chunk's attributed character lines |

**Inputs to the call:**
- the **current full cast list** (`roster`: canonical name + aliases + gender + age + type),
- the **previous chunk text** (`prev`) — context for cross-boundary pronoun/scene continuity,
- the **open scene carried from the previous chunk** (the scene that did not close on the
  prev chunk, so the model can find where it ends here),
- the **current chunk text**.

### 2.1 Book metadata — emitted once, then omitted from the schema
On the first chunk the model returns `book_metadata { title, author, language, genre }`.
**Once these are established, the field is dropped from the request schema entirely** for all
subsequent chunks (we already know them; no reason to pay for or risk re-deriving them). This
is a request-time schema toggle, not a runtime "ignore."

### 2.2 Cast — the complete evolving, reconciled list
Each call returns the **full updated cast** (the same contract as today's `updateCast` Call
A, extended with `type`): for each person —
- `canonical_name` — best display name seen so far,
- `aliases[]` — every current-roster name denoting this person, **copied verbatim** from the
  input roster (renames/merges explicit and checkable),
- `gender` — `male | female | unknown` (may upgrade a prior `unknown`),
- `age` — `child | young | adult | old | unknown`,
- `type` — `protagonist | antagonist | major | minor | other` (new; see §3.1). Extensible
  with future per-character metadata.

Invariant (checked on our side, as today): **every input roster name appears in exactly one
output entry's `aliases`**; a dropped name leaves that character unchanged (never lose a
character). Persistence reuses `applyCastUpdate` verbatim (§5.3).

### 2.3 First-chunk special case (no cast yet)
The first chunk has no `prev`, no open scene, and no roster — so NER has nothing to attribute
against. It runs as **two calls**:
1. **Call 1:** request `book_metadata` + `cast` + `scene_breakdown` (NO `ner_block`). This
   establishes the initial cast and the book metadata.
2. **Call 2:** with that cast as input, request **only** `ner_block` for chunk 0.

Every chunk after the first uses the single unified call (with `book_metadata` already
dropped per §2.1). The Narrator is added by us, as today — never sent to or returned by the
model.

### 2.4 Scene breakdown + carry-forward (unchanged semantics)
`scene_breakdown` returns the same scene objects the current `detectScenes` path produces
(`start_line`/`end_line` inclusive, `valence`, `arousal`, `description`, `participants`,
`continues_open`, `open_at_end`), mapped to absolute byte offsets and merged across chunk
boundaries by the existing pure helpers (`LlmSceneAnalyzer.parseChunkScenes` +
`carryForward`, the `openScene` carry state). The richer soundscape `sources[]` graph is
added on top of this by the layered-soundscape plan — **out of scope here** (§7).

---

## 3. The response schema (strict, flat)

One new strict-JSON-Schema POJO **`ChunkExtractionResponseSchema`** in `data/network/`,
modeled on `CharacterLinesResponseSchema`. Built **per request** so absent sections are
omitted (first-call: no `ner_block`; post-metadata: no `book_metadata`). `strict: true`,
`additionalProperties: false`, all present properties required.

```jsonc
{
  "book_metadata": {                 // omitted once established
    "title": "string",
    "author": "string",
    "language": "string",            // ISO-ish, e.g. en_US / bg_BG
    "genre":  "string"               // enum — see §4.2
  },
  "cast": [
    { "canonical_name": "string",
      "aliases": ["string"],
      "gender": "male|female|unknown",
      "age":    "child|young|adult|old|unknown",
      "type":   "protagonist|antagonist|major|minor|other" }
  ],
  "scene_breakdown": [
    { "start_line": 0, "end_line": 0,
      "valence": 0.0, "arousal": 0.0,
      "primary": "string", "secondary": "string",
      "description": "string",
      "participants": ["string"],
      "continues_open": false, "open_at_end": false }
  ],
  "ner_block": [                      // omitted on the first call
    { "line": "string", "character": "string",
      "surface_form": "string", "canonical_name": "string",
      "is_new_entity": false, "confidence": 0.0 }
  ]
}
```

**Nesting budget (the one structural constraint):** the deepest path is
`root → scene_breakdown[] → scene → participants[]` ≈ 3–4 levels — under the **5-level**
Structured-Outputs limit. Keep it flat; do not nest the cast or NER any deeper.

---

## 4. Pipeline ordering

### 4.1 Jobs
0. **Import** → immutable per-project UTF-8 source file + byte-offset chunks (existing).
1. **Language + dialogue chars** — detected from the **first page only**, once, cheaply
   (existing `detectLanguage` path; do **not** wait for the unified call to learn the
   language, since chunking itself needs the dialogue start/end characters). The unified
   call still echoes `language` in `book_metadata` for the record, but chunking has already
   used the page-1 result.
2. **Per-chunk unified loop** (sequential, §6) — chunk 0 two-step, then the single call per
   chunk; `book_metadata` (incl. `genre`) returns on chunk 0 and is dropped thereafter.

### 4.2 Genre
`genre` is an **enum** (`fantasy | sci_fi | horror | romance | western | contemporary |
historical | mystery_thriller | neutral`) returned inside `book_metadata` on chunk 0, gated
by the **"Automatically detect book genre"** setting (default ON; off ⇒ user-picked genre,
and `genre` is dropped from the schema like other established metadata). It scopes the
soundscape bundle vocabulary in the other plan.

> **Open decision A (genre/language as separate pre-passes).** Research
> (2026-06-30) shows genre classifies reliably from **title + author + ~1–2k opening words**
> in one cheap cached call, and saturates early. An alternative to emitting `book_metadata`
> inside the first heavy unified call is a dedicated lightweight genre call over the opening
> (cached on `(title, author)`), mirroring how language is already a separate page-1 step.
> Documented as the design's first refinement; default here keeps it in the chunk-0 call as
> originally specified.

---

## 5. Data model & repository

### 5.1 `StoryCharacter.type` (new column)
Add `@ColumnInfo(name = "type") String type;` (getter/setter) to
`data/local/entities/StoryCharacter.java`. Allowed: `protagonist | antagonist | major |
minor | other` (plain String, like `gender`/`age`). Default `"other"`.

**Migration:** one additive `ALTER TABLE storyCharacter ADD COLUMN type TEXT NOT NULL
DEFAULT 'other'`, bumping the DB version by one. **Coordinate the version number with the
soundscape plan's migration** (`AmbienceAsset.bundle_id` + `SoundBundle`) if both land — the
version must stay monotonic; whichever lands first takes the next integer and the other
follows.

### 5.2 New: `GptApiRepository.extractChunk(prev, current, rosterJson, openSceneJson, want, tag, listener)`
- Model `gpt-5.4`; `reasoning_effort` **`low`** (mechanical extraction); `max_completion_tokens`
  generous (§6).
- `want` selects the sections (and thus the schema variant): `{metadata?, cast, scenes,
  ner?}` — first call `{metadata, cast, scenes}`, chunk-0 NER call `{ner}`, steady-state
  `{cast, scenes, ner}`.
- Builds `ChunkExtractionResponseSchema` for that variant; sends via `OkHttpSingleton`;
  returns the raw assistant content through `ApiResponseListener`.

### 5.3 Persistence — reuse existing idempotent paths, add parse-partial
Parse the one response and fan out to the **existing** persisters (no new persistence logic):
- `book_metadata` → store on `AudiobookData` / project (language already set; stamp
  genre/title/author).
- `cast` → `AudiobookRepository.applyCastUpdate` (verbatim — new-insert / rename-survivor /
  merge / gender-upgrade / drop-name-unchanged; now also sets `type`).
- `scene_breakdown` → `LlmSceneAnalyzer.parseChunkScenes` + `carryForward` →
  `SceneRepository.persistScenes` (verbatim; idempotent delete-overlap-then-insert).
- `ner_block` → `persistNerResult` (verbatim; **may not mint** — attribute only to the
  post-cast roster, else Narrator, closing the Pass-2 mint gap).

**Parse-partial (fault isolation):** parse each top-level section independently. A malformed
`scene_breakdown` must not discard a good `cast`/`ner_block`; persist what validated and
re-request only the missing section on retry. This restores the best-effort resilience the
separate calls had.

---

## 6. Runtime & network constraints (required for this to work)

These are the operational guardrails the OpenAI-docs review settled — without them the
merged call fails in the two documented ways (read-timeout, truncated JSON):

1. **Generous output budget.** Set `max_completion_tokens` high (≈25k+; capacity is cheap
   against the 128k ceiling). `max_completion_tokens` covers **reasoning + visible + format
   tokens**; too low ⇒ `incomplete` (`reason: max_output_tokens`) ⇒ truncated JSON that
   looks like a failure.
2. **Low reasoning effort.** `reasoning_effort: "low"` keeps wall-clock down for what is
   mechanical extraction.
3. **Adequate network timeout.** Raise the OkHttp read/call timeout to **~180s** in
   `OkHttpSingleton` (the default is **10s** — the likely cause of the original combined-call
   timeout). Verify and change this explicitly.
4. **Streaming — deferred.** Not needed for batch structured JSON (a half-object isn't
   usable; reasoning models are idle during the think phase even when streaming). See
   `future-edits.md`.
5. **Background mode — deferred.** The robust mobile answer (survives app-backgrounding,
   powers Stop/resume) but gated on a Chat Completions → Responses API migration. See
   `future-edits.md`; revisit if field telemetry shows idle-connection drops.

---

## 7. What we're NOT doing (scope guard)

- **Not** building the soundscape `sources[]` layering, bundles, or mixer changes — that's
  `2026-06-30-layered-soundscape-scene-graph.md`. This plan only produces the `Scene` rows it
  consumes.
- **Not** switching to scene-aligned blocks. This keeps the **existing fixed-size chunk**
  model with open-scene carry-forward (the unified call is orthogonal to the chunk unit).
- **Not** migrating to the Responses API, background mode, or streaming (all → `future-edits.md`).
- **Not** changing voice synthesis, stitching, or audio.

---

## 8. Open decisions

- **A — genre/language as separate cheap pre-passes** vs. inside the chunk-0 unified call
  (§4.2). Leaning: keep in chunk-0 as specified; split only if the first call gets too heavy.
- **B — full evolving cast list vs. cast deltas.** The design returns the **complete** list
  each chunk (faithful to spec). Returning deltas (add/alias/merge ops) is cheaper and avoids
  cross-chunk regressions (the model silently dropping/renaming an established character), at
  the cost of the "one structure expresses everything" clarity. The drop-name-unchanged
  invariant mitigates the full-list risk. Decide before building §5.3.
- **C — send full previous chunk vs. only the open-scene text / chunk tail.** Faithful spec
  sends full `prev`; trimming to the open-scene span (or last N lines) cuts input tokens
  materially on long books. Measure.
- **D — character `type` taxonomy.** `protagonist|antagonist|major|minor|other` is a
  starting set; confirm before the migration (it's a stored string, so additive later).

---

## 9. Build & test

- Compile gate (~14s warm):
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit + Room processor:
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- New/updated unit tests:
  - `ChunkExtractionResponseSchema`: schema validity for each variant (first-call no `ner`,
    post-metadata no `book_metadata`, steady-state full); enum + `additionalProperties:false`
    + nesting ≤ 5.
  - Parse-partial: a response with a valid `cast`/`ner_block` but malformed `scene_breakdown`
    persists cast + lines and flags scenes for re-request.
  - `applyCastUpdate` with `type`: new-insert sets type; existing reuses; gender/age/type
    upgrade rules (no downgrade).
  - Scene carry-forward unchanged (existing `CarryForwardTest`, `SceneParseTest` still green).
- Manual on-device: fresh project end-to-end — chunk-0 two-step produces metadata + cast +
  scenes then NER; steady-state single call; confirm genre lands once and is absent on later
  requests; confirm a scene straddling two chunks closes correctly; kill mid-run and confirm
  resume; force a long chunk and confirm the 180s timeout + token budget hold (no truncated
  JSON).

---

## 10. Phased implementation (disjoint file sets, each compiles green)

**Phase 0 — schema/data (foundation, lands first):**
`StoryCharacter.type` + additive migration (coordinate DB version with the soundscape plan);
`ChunkExtractionResponseSchema` (all three request variants); the `extractChunk` request
builder skeleton.

**Phase 1 — runtime constraints (independent, lands early):**
`OkHttpSingleton` timeout → ~180s; `extractChunk` wired with `reasoning_effort: low` +
generous `max_completion_tokens`.

**Phase 2 — persistence fan-out + parse-partial:**
the single-response parser dispatching to `applyCastUpdate` (now with `type`),
`parseChunkScenes`+`carryForward`+`persistScenes`, and `persistNerResult`; per-section
isolation + re-request-missing.

**Phase 3 — orchestration:**
rewrite `ProcessTextFileViewModel`'s per-chunk loop to the **single** `extractChunk` call
(chunk-0 two-step; `book_metadata` dropped after established; open-scene + roster threaded
forward), replacing the three-call sequence; retire `updateCast`/`detectScenes` call sites
and `SceneDetectionResponseSchema`/`CastUpdateResponseSchema` once unused.

Each phase is verified before commit; Phases 1–3 touch disjoint files against the fixed
Phase-0 contracts.
