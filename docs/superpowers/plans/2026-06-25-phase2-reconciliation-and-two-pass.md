# Plan: Phase 2 — reconciliation/merge pass, two-pass frozen roster, fuzzy alias cascade

**Date:** 2026-06-25
**Status:** Proposed
**Area:** `AudiobookRepository` (registry/persist), `ProcessTextFileViewModel` (NER loop), `GptApiRepository` + `data/network/` (Batch/Embeddings), `data/local/` (Room v3), a new reconciliation screen in `views/`
**Related:** [`2026-06-25-chunking-and-entity-consistency.md`](2026-06-25-chunking-and-entity-consistency.md) (§6 is the seed of this plan) · [`repository-layer.md`](../../architecture/repository-layer.md) · [`viewmodel-layer.md`](../../architecture/viewmodel-layer.md) · [`network-layer.md`](../../architecture/network-layer.md) · [`data-persistence.md`](../../architecture/data-persistence.md)

> ## Where Phase 1 left us (implemented on `chunking_update`)
> - Token-budgeted chunking + segment-loss fix in `TextFileRepository`.
> - Canonical registry: `CharacterAlias(project_id, alias, canonical_character_id)` + `CharacterAliasDao` (DB **v2**, `fallbackToDestructiveMigration`).
> - `AudiobookRepository.persistNerResult()` → `resolveCanonical()` resolves each NER `surface_form` to a canonical `StoryCharacter` by **exact / case-insensitive (`COLLATE NOCASE`)** alias-or-name match, else creates a new canonical + alias. **No fuzzy / surname merging.** Voice is assigned here, at NER time, via `voiceProvider.nextVoiceName()`.
> - `buildRosterForProject()` serialises the roster into every NER prompt.
> - NER schema + `GptCharacterLine` carry `surface_form` / `canonical_name` / `is_new_entity` / `confidence`. `finish_reason=length` → `BlockState.ERROR`.
> - Blocks processed single-pass, in order, by `ProcessTextFileViewModel`. Voice assignment is a later/separate step (`CharacterSettingsFragment`).

---

## 1. Goal & what Phase 1 left open

Phase 1 makes the same character **stay** one identity once it has been seen under a name. It does **not** solve four residual failure modes, all of which are order-/disclosure-dependent:

1. **Progressive disclosure (cataphora).** A character introduced as a descriptor — "the man", "the old woman at the inn" — and named "Bob" three blocks later creates **two** canonical `StoryCharacter` rows. A streaming registry cannot bind a forward reference before the reveal; Phase 1 inherits this limit by construction.
2. **Order-dependence.** Because `resolveCanonical()` runs block-by-block in reading order, the canonical name chosen for a cluster is "whichever surface form was seen first," not "the best/proper name." "Marley" can become canonical before "Bob Marley" is ever seen.
3. **Growing-prefix cache invalidation.** `buildRosterForProject()` returns a roster that **grows** as new characters appear, so the cached prompt prefix changes on most blocks and prompt-cache hit-rate stays low. The roster is never *frozen*.
4. **Exact-only matching.** `resolveCanonical()` is `COLLATE NOCASE` exact match only. "Mr. Smith" / "Smith" / "Smtih" (OCR) / inflected Cyrillic forms ("Иван" / "Ивана" / "Иване") are **not** merged. There is no fuzzy/semantic cascade.

**Phase 2 goal:** resolve 1–4 *before voice assignment* (the last safe window — see §3d), without rewriting the ExecutorService + listeners + LiveData async model and without auto-merging on shared surname.

**Non-goals:** server-side coreference tooling (English-only, incompatible with BYO-key); rewriting to coroutines; re-synthesising or re-stitching audio after reconciliation (reconciliation must complete *before* any WAV exists).

---

## 2. Decomposition into independently-shippable units

Four units. **U1 and U4 ship value on the existing single-pass pipeline with no new async infra.** U2 and U3 are larger, infra-heavy, and depend on Batch/WorkManager.

### U1 — Reconciliation / merge pass (post-NER, pre-voice)

The headline unit. Runs *after* all blocks are attributed, *before* voice assignment, and collapses the duplicate/provisional canonicals Phase 1 leaves behind ("the man" → "Bob", "Marley" → "Bob Marley").

**Pipeline shape (3 stages — blocking → adjudication → apply):**
1. **Candidate generation (blocking).** Gather every canonical `StoryCharacter` for the project (and optionally each distinct `CharacterLine.characterName`). Produce candidate merge clusters with cheap local string similarity first (see U4 cascade), then — for the residual hard cases ("the old man" ↔ "Smith") — optional embedding similarity (see §3c). Union-find / connected-components over the thresholded graph forms clusters. **Never** put two entries in the same cluster solely because they share a surname token.
2. **LLM adjudication (merge-vs-split).** Hand each non-trivial cluster to the existing NER model via `GptApiRepository` with a strict JSON-schema response: `{merge: bool, canonical_name: string, members: [id...], split_groups: [[id...]...], confidence}`. The LLM is the final arbiter; embeddings/strings only nominate candidates. Allow it to **split** a proposed cluster (father/son, siblings) — return multiple groups.
3. **Apply merges (transactional, single-threaded write executor).** For each approved merge picking survivor canonical `S` and losers `L[]`:
   - Re-point lines: `UPDATE characterLine SET character_name = :survivorName WHERE character_name = :loserName AND text_block_id IN (project's blocks)` — extend `TextBlockWithDataDao` with a project-scoped variant of the existing `updateCharacter()`.
   - Re-home aliases: `UPDATE characterAlias SET canonical_character_id = :survivorId WHERE canonical_character_id = :loserId` (and insert the loser's *name* as a new alias of the survivor).
   - Delete loser `StoryCharacter` rows (FK `CASCADE` cleans residual aliases). The survivor's `voice` is kept; the losers' voices are discarded (voice has not yet been "used" — no audio exists).

**File-level changes:**
- New `data/repository` method cluster on `AudiobookRepository`: `reconcileProject(int projectId, ReconciliationListener)` orchestrating stages 1–3 on `databaseWriteExecutor` + OkHttp; reuses `getCharactersForProject`-style sync queries already used by `buildRosterForProject()`.
- New `GptApiRepository.adjudicateMergeCluster(...)` + a new strict schema POJO in `data/network/` (e.g. `MergeAdjudicationResponseSchema`).
- New DAO methods on `TextBlockWithDataDao` / `CharacterAliasDao`: project-scoped `updateCharacterName`, `repointAliases`, `deleteCharacterById`. Wrap stage 3 in a single Room `@Transaction` method so a partial merge can never half-apply.
- New `views/ReconciliationFragment` + `ReconciliationViewModel` + factory (mirrors `CharacterSettings*`): shows proposed merges, lets the user accept/reject each, then commits. Inserted into `nav_graph.xml` between `TextPreparationFragment` and `CharacterLinesFragment`.

**Data-model/migration impact:** none *required* for the merge mechanics (re-point + delete uses existing columns). **Optional** audit column `StoryCharacter.merged_into_id` if undo is desired (see §3d) → DB v3 + explicit `MIGRATION_2_3`.

**APIs:** chat/completions (adjudication) only, unless embeddings are enabled (U1 can ship string-blocking-only first). **Risk: MEDIUM** — destructive DB writes; mitigated by transaction + human-in-the-loop confirmation + restricting to the pre-audio window.

### U2 — Two-pass frozen roster (Pass 1 sweep → freeze → Pass 2 attribute)

Removes order-dependence (open-item 2) and growing-prefix cache invalidation (open-item 3).

- **Pass 1 (roster sweep):** one cheap extraction request per block/chapter asking *only* for the character mention list (no per-line attribution). Reduce all responses into a **frozen** canonical roster (run U1's reconciliation over the Pass-1 output to dedupe), then persist a `roster_frozen` flag on the project.
- **Pass 2 (attribute):** re-run the existing per-block NER, but `buildRosterForProject()` now returns the **frozen, non-growing** roster → stable cached prefix, and `resolveCanonical()` is forbidden from minting new canonicals (new surface forms attach as aliases or fall to a review bucket).

**File-level changes:**
- `ProcessTextFileViewModel`: split `fetchCharactersForUnprocessedTextBlocks()` into `runRosterSweep()` (Pass 1) and the existing attribute loop (Pass 2), gated on `roster_frozen`. Add the all-blocks-done observer the discovery flags as missing (observe `getProjectWithTextBlocks()`; Pass 1 complete when no block is `NOT_REQUESTED`/`WAITING_RESPONSE`).
- `AudiobookRepository`: `freezeRoster(projectId)`; make `resolveCanonical()` honour a "frozen" mode (no insert path).
- `AudiobookProject` entity: add `roster_frozen` (boolean) + `roster_version` → DB v3, `MIGRATION_2_3` (`ALTER TABLE audiobookProject ADD COLUMN roster_frozen INTEGER NOT NULL DEFAULT 0`).
- New Pass-1 lightweight schema in `data/network/` (mention-list only).

**Risk: MEDIUM–HIGH** — doubles request count if run synchronously (Pass 1 is the natural Batch workload, see U3); changes the core processing state machine.

### U3 — Batch API throughput for the whole-book passes

Per the feasibility discovery: technically on-device with the user's BYO key (4 plain REST calls over OkHttp: `POST /v1/files` → `POST /v1/batches` → poll `GET /v1/batches/{id}` → `GET /v1/files/{output_file_id}/content`), flat **50% discount**, but **24h async** SLA forces a "come back later" UX and demands WorkManager + a persisted batch record across process death. Prompt-cache stacking inside Batch is **unverified — do not budget for it.**

**File-level changes:**
- New `data/repository/BatchApiRepository` (build `.jsonl`, upload, create, poll, download, map `custom_id` → `textBlockId`). Build the JSONL on-device (a single book is well under the 50k-request / 200MB caps).
- New Room table `BatchJob(id, projectId, openaiBatchId, inputFileId, outputFileId, status, pass, createdAt)` → DB v3.
- New `androidx.work:work-runtime` dependency + a `BatchPollWorker` (expedited/periodic) that resumes polling across restarts and writes results back through `AudiobookRepository`.
- `GptApiRepository`: reuse `OkHttpSingleton` + the same `Authorization: Bearer <key>` from SharedPreferences.

**Risk: HIGH** — new async surface (WorkManager), client-clock trust, partial-batch failures (`error_file_id`), and a fundamentally different UX. **Strong candidate to defer to the planned premium backend** (see §3b).

### U4 — Fuzzy alias cascade (string → embedding → LLM)

Generalises Phase 1's exact-only `resolveCanonical()` and U1's blocking stage into a reusable cascade.

- **Stage A — local string blocking (free, offline):** normalise (lowercase, strip honorifics `Mr./Mrs./Dr./Lord/г-н`, strip punctuation), token-set/surname grouping, **Jaro-Winkler ≥ ~0.9** and Levenshtein via **Apache Commons Text** (pure-JVM Gradle dep, no NDK). Good for OCR/typo and inflected Latin/Cyrillic forms.
- **Stage B — embedding similarity (opt-in, cheap):** only for residual semantic cases where strings differ but refer to the same entity ("the old man" ↔ "Smith"). `text-embedding-3-small`, `dimensions: 256`, cosine == dot product (vectors are L2-normalised) → ~30 lines of pure Java, union-find. Threshold **~0.45–0.55, must be calibrated** on real data.
- **Stage C — LLM adjudication:** U1 stage 2.

**File-level changes:**
- New `util/AliasMatcher` (pure Java; Commons Text). Phase 1's `resolveCanonical()` gains an optional Stage-A pass *before* minting a new canonical (still never auto-merging on surname alone — Stage A only nominates; a configurable confidence floor or U1 adjudication confirms).
- Optional `CharacterMentionEmbedding(canonical_character_id, vector BLOB, dims)` table for Stage B caching → DB v3.
- `GptApiRepository.embedMentions(List<String>)` → `POST /v1/embeddings`; new `EmbeddingsRequest`/`EmbeddingsResponse` POJOs in `data/network/`.

**Risk: LOW** (Stage A alone) → **MEDIUM** (Stage B adds API + threshold tuning + a BLOB table).

### Consolidated migration (do once)

All schema-touching units land on a **single DB v3** with one explicit `MIGRATION_2_3` (additive `ALTER TABLE`s + `CREATE TABLE`s — no destructive fallback for these, so existing projects survive). Keep `fallbackToDestructiveMigration()` only as the catch-all for *unforeseen* downgrades; register `.addMigrations(MIGRATION_2_3)` in `getInstance()`.

---

## 3. Architectural forks — decisions the product owner must make

### (a) Two-pass restructure vs. keep single-pass-streaming + reconciliation post-pass?

**Question:** To fix progressive disclosure and order-dependence, do we restructure the core pipeline into two passes (U2), or keep the Phase-1 single-pass streaming loop and bolt on a reconciliation/merge post-pass (U1)?

- **Option A — Reconciliation post-pass only (U1).** Keep the streaming loop untouched; collapse duplicates after all blocks are attributed. *Pros:* minimal change to a working pipeline; the merge step is where ~all the "the man → Bob" value actually lands; ships fast; reversible (human-in-the-loop). *Cons:* doesn't fix growing-prefix cache cost; canonical-name choice is still "first seen" until the merge rewrites it; pays full NER cost on a roster that drifts.
- **Option B — Two-pass frozen roster (U2).** Sweep → freeze → attribute. *Pros:* cleanest fix for order-dependence *and* cache invalidation; the frozen roster is the ideal stable cached prefix. *Cons:* doubles request volume (mitigated only by Batch/U3), rewrites the core state machine, higher risk, and **still needs a reconciliation step** to dedupe the Pass-1 sweep output — so it does not remove U1, it adds to it.
- **Option C — Both, sequenced.** U1 now, U2 later, with U1's adjudicator reused to freeze the Pass-1 roster.

**Recommendation: Option A first, evolve to C.** U1 delivers the large majority of the user-visible win (one character = one voice) at MEDIUM risk on the existing pipeline, and the reconciliation engine it builds is a hard prerequisite for U2 anyway. Two-pass is the "strongest design" but its incremental value over "single-pass + good reconciliation" is mostly cost/cache efficiency, not accuracy — defer it until Batch (U3) makes the second pass cheap.

### (b) Batch API now, defer to the planned backend, or skip?

**Question:** Do we build on-device Batch (U3) now, wait for the premium backend, or not at all?

- **Option A — On-device Batch now.** *Pros:* 50% cheaper whole-book passes; works with the existing BYO key; nothing here is technically backend-only. *Cons:* 24h async forces WorkManager + persisted batch records + "come back tomorrow" UX; client-clock trust; partial-failure handling; prompt-cache stacking is **unverified**. Real engineering for a flow that fights the current interactive ViewModel model.
- **Option B — Defer to the planned premium backend.** *Pros:* the backend already owns long-running jobs, retries, and trust; Batch belongs there; keeps the on-device tier simple and synchronous. *Cons:* gated on backend existing (not built yet).
- **Option C — Skip Batch.** Run passes synchronously per block. *Pros:* simplest. *Cons:* forfeits the 50% discount on the most token-heavy workload; whole-book Pass 1 gets expensive at the synchronous rate.

**Recommendation: Defer (Option B), with on-device Batch as an explicit later opt-in only if the backend slips.** The discovery is clear that Batch is *viable* but *awkward* on-device and a *poor UX fit for an interactive flow*. Do not block U1/U4 on it. When U2 lands and Pass 1 needs throughput, revisit: if the backend exists, Batch goes there; if not, ship U3 as an opt-in "cheap/slow whole-book pass" behind WorkManager. **Do not budget the unverified batch+cache savings.**

### (c) Reconciliation candidate-generation: embeddings clustering vs. LLM-only (string-blocked)?

**Question:** Given BYO-key/on-device, how do we generate merge candidates — semantic embeddings, or local string blocking feeding straight to LLM adjudication?

- **Option A — Embeddings-based clustering (U4 Stage B).** *Pros:* catches semantic, non-lexical merges ("the old man" ↔ "Smith") that strings never will; dirt cheap ($0.02/1M; a book's mention list is a fraction of a cent); pure-Java cosine + union-find, no NDK. *Cons:* a tunable threshold (~0.45–0.55) that **must be calibrated** and risks false merges; an extra API + a BLOB cache table; another network dependency on the free tier.
- **Option B — LLM-only, string-blocked (U4 Stage A → C).** *Pros:* offline, free candidate generation (Commons Text); the LLM is the arbiter anyway; fewer moving parts; works on the on-device free tier with no embedding spend. *Cons:* purely lexical blocking misses descriptor↔name merges, so progressive disclosure stays partly unsolved unless the descriptor and the name happen to co-occur for the LLM.
- **Option C — Layered cascade (Stage A → Stage B residual-only → Stage C).** String blocking first (free, catches the obvious majority), embeddings *only* on the residual hard cases, LLM adjudicates survivors. This is exactly the discovery's recommended layering.

**Recommendation: Option C, but ship Stage A+C first and gate Stage B behind a flag.** Lead with free local string blocking + LLM adjudication (covers the bulk and works offline), then add embeddings for the residual descriptor↔name cases once you have real mention data to calibrate the threshold against. This minimises both token spend and false-merge risk, and keeps the free on-device tier functional without an embedding call.

### (d) Merge mechanics + trigger/UX: when does reconciliation run, and how are merges applied/undone safely?

**Question:** Is reconciliation automatic (after all blocks `REVIEWED`) or an explicit user action, and how do we make merges safe/reversible?

- **Option A — Fully automatic after all blocks reach `REVIEWED`.** *Pros:* zero user friction. *Cons:* silent destructive `StoryCharacter` deletes; a wrong father/son merge is invisible until the audio is wrong; hard to undo.
- **Option B — Explicit user-gated reconciliation screen before voice assignment.** A new `ReconciliationFragment` runs candidate generation + adjudication, presents proposed merges, and the user accepts/rejects each before commit. *Pros:* human-in-the-loop on exactly the operation most likely to introduce new errors (same-surname collisions); fits the existing review-then-proceed flow (`NOT_REVIEWED → REVIEWED`). *Cons:* one extra screen.
- **Option C — Auto-propose, manual-confirm hybrid.** Auto-run candidate generation in the background when blocks finish; surface a non-blocking "N suggested merges" affordance the user opens on demand.

**Recommendation: Option B (explicit screen), built as C-ready.** Run reconciliation at the **end of `TextPreparationFragment`, before `CharacterLinesFragment` launches `recordAllCharacterLines()`** — the discovery's verified safe window (no WAV files exist yet, so no merge can orphan audio). **Safety mechanics:** apply all merges for a cluster inside one Room `@Transaction` on `databaseWriteExecutor` (re-point `CharacterLine` → re-home `CharacterAlias` → delete loser `StoryCharacter`); never allow reconciliation once any block has produced audio. **Undo:** ship a soft-merge first — add `StoryCharacter.merged_into_id` (nullable FK) and *tombstone* losers rather than hard-deleting, so a merge is reversible until the user leaves the screen; hard-delete tombstones only on commit/exit. This costs one nullable column on DB v3 and buys full reversibility in the danger window.

---

## 4. Recommended sequencing

Build in this order — lowest-risk, highest-value first:

1. **U4 Stage A (string-blocking matcher) — FIRST.** Pure Java, no API, no schema change, no async infra. It is the shared candidate-generation primitive every later unit needs, and on its own it already extends Phase-1 exact matching to catch honorific/typo/inflection variants. Ship behind `AliasMatcher` with a confidence floor so it only *nominates*.
2. **U1 (reconciliation/merge pass + `ReconciliationFragment`)** using U4 Stage A for blocking and the LLM for adjudication. This is the unit that delivers the visible "one character, one voice" outcome. Lands the consolidated **DB v3 + `MIGRATION_2_3`** (incl. `merged_into_id`) and the transactional merge DAO methods.
3. **U4 Stage B (embeddings)** as an opt-in residual-only enhancement to U1's blocking, once real mention data exists to calibrate the cosine threshold.
4. **U2 (two-pass frozen roster)** — restructure once reconciliation is proven; reuse U1's adjudicator to freeze the Pass-1 roster.
5. **U3 (Batch API)** — last, and **preferably in the premium backend**; only build on-device (WorkManager-gated) if the backend is not ready when U2 needs cheap throughput.

---

## 5. Acceptance criteria & eval (per unit)

**U4 Stage A** — `AliasMatcher` clusters {`Smith`, `Mr. Smith`, `Smtih`} and {`Иван`, `Ивана`, `Иване`} as candidates, and does **not** cluster {`John Smith`, `Mary Smith`} on surname alone. Unit-tested (Commons Text, pure JVM — runs in `test/` without a device).

**U1** — A book where one character is introduced as a descriptor ("the man") and later named ("Bob") ends with **one** `StoryCharacter`, the descriptor recorded as an alias, and **all** its `CharacterLine.characterName` rows re-pointed; loser rows deleted via transaction with no dangling `CharacterAlias`/`CharacterLine`. A father/son pair the adjudicator splits remains **two** characters. Reconciliation is impossible to trigger after any WAV exists. **Eval:** measure cross-character merge precision/recall against **PDNC** or **LitBank** ground-truth character clusters (English); record before/after duplicate-canonical count. Add the fixture even if coverage stays English-only; Bulgarian remains an open eval gap (see §6).

**U4 Stage B** — embedding cosine over the residual (string-unmatched) mentions raises recall of descriptor↔name merges on the PDNC/LitBank set without dropping precision below the Stage-A baseline; threshold value is recorded and justified from the eval, not guessed.

**U2** — after Pass 1, `roster_frozen = 1` and Pass 2 mints **zero** new canonicals; the roster string sent to NER is byte-identical across all Pass-2 blocks (cache-prefix stable), verified against API usage showing cached-input hits.

**U3** — a whole-book Pass survives app kill/restart and Doze via `BatchPollWorker`, maps every `custom_id` back to its `textBlockId`, routes `error_file_id` sub-requests to `BlockState.ERROR`, and bills at the 50% rate. No assertion is made about batch+cache stacking.

---

## 6. Risks & open questions

- **Same-surname / family collisions** remain the most likely place to introduce *new* errors while fixing old ones. Mitigations: never auto-merge on surname; LLM adjudication with explicit split capability; human confirmation in `ReconciliationFragment`; soft-merge/undo via `merged_into_id`.
- **Destructive merges vs. voice assignment timing.** Reconciliation *must* complete before `recordAllCharacterLines()`; if a user can reach `CharacterSettingsFragment` and assign voices before reconciliation, merges discard those choices. Enforce ordering in `nav_graph.xml` and guard on "no audio exists."
- **Embedding threshold is uncalibrated** (~0.45–0.55 is a starting guess from discovery, not a measured value). Stage B must not ship until tuned on real data — hence its position after U1.
- **Multilingual eval gap.** PDNC/LitBank are English; the Bulgarian/Cyrillic path (Jaro-Winkler on inflected forms, embeddings) has **no measured baseline**. Open question: build a small Bulgarian fixture.
- **Batch async UX/trust.** 24h SLA, client-clock trust, partial failures — the reasons to prefer the backend. Prompt-cache stacking inside Batch is **unverified**; do not budget the savings.
- **Two-pass cost without Batch.** U2 synchronous doubles request volume; sequencing U2 after a throughput story (U3/backend) is deliberate.
- **`fallbackToDestructiveMigration` interaction.** Ensure `MIGRATION_2_3` is registered *and* the additive ALTERs are correct, so real projects are not silently wiped by the destructive fallback on the v2→v3 bump.
