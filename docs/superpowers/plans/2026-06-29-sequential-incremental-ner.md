# Sequential, incremental NER (one pass over the book, chunk-by-chunk)

**Branch:** `chunking_update`
**Status:** Implemented (Phases 0–3 landed; compiles + unit tests green; on-device testing pending)
**Supersedes:** the two-pass sweep→reconcile→attribute flow from
`2026-06-25-phase2-reconciliation-and-two-pass.md` and the whole-cast
pre-attribution consolidation (`consolidateCast`, commit `d0cfa9b`).

---

## 1. Why

The previous design discovered the cast in a context-free parallel sweep, then
tried to reconcile duplicates **before** any line was attributed. That cannot
work as a concept: at reconciliation time we have only bare names with no
narrative context, so we cannot tell that "the sorceress" = "Jaina", that "Man"
= "Bob Marley", or even reliably that "Jaina" = "Jaina Proudmoore" without
guessing from spelling. Reconciliation needs to *read the book*.

The new design reads the book the way a human would: **sequentially, chunk by
chunk, in order**, carrying a living cast list forward. Each chunk both grows /
reconciles the cast **using the text and the previous chunk as context** and
attributes that chunk's lines — in a single forward pass. There is no separate
sweep, no separate reconciliation screen, and no roster-freeze handshake.

---

## 2. The per-chunk loop (core design)

Chunks are processed **strictly in order**, one fully finished before the next
begins, because chunk *i+1*'s cast update depends on the cast state produced by
chunk *i* and uses chunk *i* as "previous context".

For chunk `i` (0-based), with `roster` = the project's current active cast
(canonical name + gender + age + aliases), and `prev` = `block[i-1].text`
(empty for the first chunk):

**Call A — cast update (context-aware reconciliation):**
Input: `prev` (previous chunk text), `block[i].text` (current chunk),
`roster` (current cast). Ask the model to return the **complete updated cast**,
grouping every current roster name under the person it denotes and adding new
people, where for each person it gives:
- `canonical_name` — best display name (fullest/most formal form seen so far),
- `aliases` — every current-roster name that refers to this person, **copied
  verbatim** from the input roster (so renames/merges are explicit and checkable),
- `gender` — `male | female | unknown` (may upgrade a prior `unknown`),
- `age` — `child | young | adult | old | unknown`.

This single structure expresses, in one shot:
- **new characters** (entries whose `canonical_name` is not in the input roster
  and whose `aliases` match nothing existing),
- **renames / expansions** (`canonical_name` differs from the matched existing
  character — e.g. `Man → Bob Marley`, `the sorceress → Jaina`),
- **merges** (two existing roster names land in the same entry's `aliases`),
- **gender upgrades** (prior `unknown` now resolved from context),
- **age estimates**.

Invariant (checkable on our side): **every input roster name appears in exactly
one output entry's `aliases`.** If the model drops a name, we keep that
character unchanged (defensive — never lose a character).

For the **first chunk** there is no special case: `roster` is empty and `prev`
is empty, so Call A just returns the initial cast discovered in chunk 0. We then
add the **Narrator** ourselves (as today, Narrator is never sent to or returned
by the model).

**Call B — NER attribution (unchanged contract):**
With the freshly-updated roster, run the existing NER completion
(`getCompletion`) on `block[i].text`, passing `prev` as preceding context and
the updated roster as the allowed cast. Returns `characterLines[]` in the
**current format** (line / character / surface_form / canonical_name /
is_new_entity / confidence). Persist the lines, set the block to `NOT_REVIEWED`.

> **Why two calls, not one:** the user's spec separates "update the cast" from
> "attribute the lines", and each call then has a small, single-purpose schema.
> The cost is 2 sequential requests per chunk. See **Open decision 1** for the
> combined-call alternative (halves latency/cost, larger schema).

After Call B persists, advance to chunk `i+1`. When the last chunk is done, the
project is fully processed — no freeze step.

---

## 3. Data model changes

### 3.1 `StoryCharacter.age` (new column)
Add `@ColumnInfo(name = "age") String age;` to
`data/local/entities/StoryCharacter.java` with getter/setter. Allowed values:
`child | young | adult | old | unknown` (string, not a Room enum — matches how
`gender` is stored as a plain String). Default `"unknown"`.

### 3.2 Room migration v4 → v5
`data/local/AudiobookProjectDatabase.java`: bump `version = 5`, add
```sql
ALTER TABLE storyCharacter ADD COLUMN age TEXT NOT NULL DEFAULT 'unknown'
```
as `MIGRATION_4_5`, append to `.addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)`.
Keep `fallbackToDestructiveMigration()`.

> Age is **stored only** for now (shown on the Characters / Character Settings
> chips later if desired). It does not yet drive voice selection — noted as a
> future follow-up.

### 3.3 No new tables
Renames/merges reuse the existing `CharacterAlias` table and the existing
`applyMergeTransaction` repointing machinery (see §5).

---

## 4. Settings changes

Add to `res/xml/root_preferences.xml` (new category or under an existing one),
strings to `strings.xml`, and a new `util/ChunkingPreferences.java` reader
(copying the `MergePreferences` pattern):

| Key | Type | Default | Meaning |
|---|---|---|---|
| `chunk_size_tokens` | SeekBar or EditText(number) | **2500** | token budget per chunk (replaces the hardcoded `TOKEN_BUDGET = 5000`) |
| `max_retries_per_chunk` | SeekBarPreference (0–10) | **5** | retry attempts per chunk before the sequence halts |

`TextFileRepository` reads `chunk_size_tokens` at chunk-build time instead of the
constant. The sequential driver reads `max_retries_per_chunk`.

---

## 5. Repository layer

### 5.1 New: `GptApiRepository.updateCast(prev, current, rosterJson, tag, listener)`
- Model `gpt-5.4`, `reasoning_effort` `"low"`, `max_completion_tokens` ~8000.
- New strict schema **`CastUpdateResponseSchema`** (`data/network/`):
  ```json
  {
    "characters": [
      {
        "canonical_name": "string",
        "aliases": ["string", ...],
        "gender": "male|female|unknown",
        "age": "child|young|adult|old|unknown"
      }
    ]
  }
  ```
  `additionalProperties:false`, all fields required, `aliases` may be empty.
- System prompt: the grouping rules from `consolidateCast` (merge short/full,
  nicknames, title vs no-title; **never** merge distinct people sharing a
  surname; keep separate when unsure; every input name appears once) **plus**:
  use the previous chunk + current chunk as context to (a) introduce new
  speakers, (b) infer a real name for an unnamed/descriptor character and use it
  as `canonical_name`, (c) upgrade a prior `unknown` gender, (d) estimate age.

### 5.2 New: `AudiobookRepository.applyCastUpdate(projectId, castUpdate, voiceProvider, listener)`
Runs on `databaseWriteExecutor`. For each returned entry:
1. Find existing active characters matching `canonical_name` or any `alias`
   (case-insensitive, excluding tombstoned). 
2. If none → **insert** new `StoryCharacter(canonical_name, gender, age,
   randomVoice)`.
3. If one or more → choose **survivor** (lowest id). For every other matched
   character, run the existing `applyMergeTransaction` (repoint `CharacterLine`,
   re-home `CharacterAlias`, tombstone loser). If `survivor.name !=
   canonical_name`, rename survivor and record the old name as an alias. Update
   `gender`/`age` (only overwrite `unknown`→known, never downgrade a known
   gender to `unknown`).
4. Any input roster name not present in any entry → leave untouched.

This reuses `ProjectWithTextBlocksDao.applyMergeTransaction` and
`getActiveCharactersForProjectSync` verbatim.

**Change events for the feed:** `applyCastUpdate` returns (via its listener) a
`List<CastChangeEvent>` describing what it did this chunk, so the UI can render
the reconciliation feed (§7.1.3). Event kinds: `ADDED(name)`,
`RENAMED(from, to)`, `MERGED(loser, survivor)`, `GENDER_SET(name, gender)`.
A no-op chunk returns an empty list. These are derived from the same per-entry
work above (not a second pass).

### 5.3 NER persistence — reuse `persistNerResult` as-is
Call B still flows through the existing `persistNerResult`. But because Call A
already settled the roster, **Call B must not mint new canonical characters** —
`resolveCanonical` step 3 (the silent-mint path) should resolve against the
post-Call-A roster and, on a miss, attribute to the closest existing entry or
fall back to Narrator rather than minting. (This finally closes the
"Pass-2 minting" gap.) Exact policy in **Open decision 4**.

### 5.4 Retired (no longer called by the flow)
`sweepMentions` + `RosterSweepResponseSchema`, `consolidateCast`,
`adjudicateMergeCluster`, `proposeReconciliation`, `applyMerges`/`undoMerges`
(auto path), `freezeRoster`/`isRosterFrozen`/`discardCast`, and the
roster-freeze column usage. Delete or quarantine — see **Open decision 2**. The
**manual** Characters screen and its `mergeSelectedCharacters` stay (user safety
net).

---

## 6. Orchestration — `ProcessTextFileViewModel` becomes a sequential driver

Replace the parallel Pass-1/Pass-2 machinery (sweep barrier `pass1SweepsInitiated/
Completed`, `pass1Complete`, `awaitingReconciliation`, `startPass2IfFrozen`,
`buildingCastStatus`) with a single ordered driver:

```
startProcessing():
  blocks = blocks ordered by id
  i = index of first block whose state != NOT_REVIEWED/REVIEWED   // resume-safe
  processFrom(i)

processFrom(i):                       // sequential, one chunk at a time
  if i >= blocks.size: post done; return
  block = blocks[i]; prev = i>0 ? blocks[i-1].text : ""
  state(block) = WAITING_RESPONSE
  withRetry(maxRetries, attempt=0):
    updateCast(prev, block.text, rosterJson) ->
      applyCastUpdate(...) ->
        getCompletion(block.text, updatedRoster, prev) ->   // Call B
          persistNerResult(...) ->
            state(block) = NOT_REVIEWED
            post progress(i+1, M)
            processFrom(i+1)
  on terminal failure (attempt > maxRetries):
    state(block) = ERROR; post haltedAt(i)   // see Open decision 3
```

**Retry/backoff:** wrap each chunk's two-call chain. On any failure (IOException,
parse error, `finish_reason == "length"`, applyCastUpdate exception) schedule a
retry via a `ScheduledExecutorService` with exponential backoff base **5 s**
(5s, 10s, 20s, …) up to `max_retries_per_chunk`. After the cap, mark `ERROR` and
halt; a Retry button resumes `processFrom(i)`.

**LiveData surfaced to the UI:**
- `progress` → `(processedCount, totalChunks)` for the bar + "N / M" label,
- `eta` → estimated time remaining (rolling avg per-chunk time × remaining),
- `castFeed` → accumulating `List<CastChangeEvent>` (newest-first, capped ~20)
  for the reconciliation feed,
- `currentlyProcessing` → index/bool (drives the spinner state),
- `halted` → index of the failed chunk (shows Retry),
- the existing `getAllCharactersByProjectId` feeds the live roster chips, and
  `currentProjectWithTextBlocks` feeds the processed-chunk list.

Remove: `signalPass1Complete`, `startPass2IfFrozen`, the reconciliation nav
trigger.

---

## 7. UI

### 7.1 Processing screen (rework `TextPreparationFragment`) — cast + feed layout

Top-to-bottom, a single scrolling screen:

1. **Progress header:** determinate `LinearProgressIndicator` (`max = M`,
   `progress = processedCount`) + "N / M chunks processed" + an **ETA**
   ("~6 min left") from a rolling average of per-chunk wall-clock time
   (`SystemClock.elapsedRealtime` deltas, averaged over completed chunks ×
   remaining chunks).
2. **"Cast so far · K" panel (collapsible):** chips for each **active**
   character (name + gender glyph + age), bound to the existing
   `getAllCharactersByProjectId` LiveData (now carrying gender + age). Chips
   appear / rename / disappear (on merge) live as the roster mutates.
   **Read-only** during the run (per resolved decision — editing happens
   afterward in the Characters screen).
3. **Reconciliation feed:** a short, newest-first list of per-chunk cast-change
   events — `+ Tyrande`, `"the sorceress" → Jaina`, `merged "Man" → Arthas`,
   `Sylvanas: gender ♀`. Fed by the `castFeed` LiveData (see §5.2 / §6). Cap to
   the last ~20 events.
4. **Processed-chunk list:** RecyclerView of processed chunks
   (`NOT_REVIEWED`/`REVIEWED`), growing as the sequence advances, newest first.
   Each card shows a **speaker-attributed preview** — the first 2–3
   `CharacterLine`s rendered as `Speaker: line…`, tinted by the speaker's
   gender (reuse the `chip_voice_male/female/general` palette). Tap still opens
   `CharacterLinesFragment` for full line-by-line editing. Unprocessed/in-flight
   chunks are hidden so the list "fills in".
5. **On halt:** a Retry button bound to `processFrom(haltedIndex)` plus the
   failed chunk surfaced in the list as `ERROR`.
6. **Remove** the full-screen "Building cast…" overlay (`buildingCastOverlay`).

The card's speaker-attributed preview requires the chunk adapter to read each
block's `CharacterLine`s (via the existing `TextBlockWithData` relation), not
just `text`.

### 7.2 Remove the reconciliation screen from the flow
Delete the `actionStartReconciliation` nav action usage; `ReconciliationFragment`
/ `ReconciliationViewModel` / `ReconciliationAdapter` are retired from the
pipeline (keep files only if Open decision 2 says quarantine). The
`pass1Complete`→reconciliation hop is gone.

---

## 8. Removed / retired components (summary)

| Component | Fate |
|---|---|
| `sweepMentions`, `RosterSweepResponseSchema` | retire |
| `consolidateCast`, `adjudicateMergeCluster` | retire |
| `proposeReconciliation`, auto `applyMerges`/`undoMerges` | retire |
| `freezeRoster` / `isRosterFrozen` / `discardCast` / roster-freeze flow | retire |
| `ReconciliationFragment/ViewModel/Adapter`, `actionStartReconciliation` | retire from flow |
| Pass-1 barrier + `buildingCastStatus` overlay | remove |
| Auto-merge settings (`auto_merge_*`) | now vestigial — see Open decision 2 |
| Manual **Characters** screen + manual merge | **keep** (safety net) |
| `applyMergeTransaction`, `CharacterAlias`, `getActiveCharactersForProjectSync` | **keep / reuse** |

---

## 9. Resolved decisions

1. **Two calls per chunk** (cast-update, then NER). Each call keeps a small,
   single-purpose schema; we accept the ~2×M sequential-request cost (the
   progress bar exists precisely because this pass is long).
2. **Delete the obsolete reconciliation path.** Remove
   `ReconciliationFragment/ViewModel/Adapter`, `proposeReconciliation`, auto
   `applyMerges`/`undoMerges`, `freezeRoster`/`isRosterFrozen`/`discardCast` +
   the roster-freeze column usage, `sweepMentions`/`RosterSweepResponseSchema`,
   `consolidateCast`, `adjudicateMergeCluster`, and the `auto_merge_*` settings.
   **Keep** the manual Characters screen + `mergeSelectedCharacters` and the
   shared `applyMergeTransaction`/`CharacterAlias` machinery.
3. **Halt and resume on terminal failure.** After `max_retries_per_chunk`, mark
   the chunk `ERROR`, stop the sequence, surface a Retry that resumes from it —
   never skip, because downstream chunks depend on this chunk's cast/context.
4. **Call B may not mint.** Call A settles the cast; the NER call attributes only
   to existing roster entries (closest existing match, else Narrator). This
   closes the long-standing Pass-2 silent-mint gap (`resolveCanonical` step 3).

---

## 10. Build & test

- Compile gate (warm ~14s): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit + Room processor: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- New unit tests:
  - `applyCastUpdate`: new-insert, rename-survivor, multi-member merge,
    gender upgrade only (no downgrade), dropped-name → unchanged, every-name-
    appears-once invariant.
  - `ChunkingPreferences` default/parse/clamp.
  - Backoff schedule (5/10/20s, capped at max).
- Manual on-device: a fresh project end-to-end — watch the bar/N-of-M advance,
  confirm "Jaina/Jaina Proudmoore" and a descriptor→name case fold correctly,
  kill mid-run and confirm resume, force a failure and confirm retry→halt→Retry.

---

## 11. Phased implementation (subagent work-groups, disjoint files)

**Phase 0 — schema/data (foundation, must land first):**
`StoryCharacter.age` + migration v4→v5; `CastUpdateResponseSchema`;
`ChunkingPreferences` + settings XML/strings.

**Phase 1 — repository (depends on Phase 0 contracts):**
`GptApiRepository.updateCast`; `AudiobookRepository.applyCastUpdate`; NER
persistence minting policy; retire dead methods.

**Phase 2 — orchestration:** rewrite `ProcessTextFileViewModel` as the
sequential driver with retry/backoff + progress LiveData.

**Phase 3 — UI:** rework `TextPreparationFragment` (progress header + growing
list + Retry); remove building-cast overlay; drop reconciliation hop.

Each phase compiles green and is verified before commit; Phases 1–3 each touch a
disjoint file set against the fixed Phase-0 contracts.
