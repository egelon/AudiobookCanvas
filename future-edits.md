# Future Edits — deferred work & ideas

This file collects changes we have deliberately **decided are worth doing later** but are
**deferred for now**. Each entry records the idea, why it's a good fit, and why we chose the
current (simpler) approach for the time being, so the trade-off isn't re-litigated from
scratch. Nothing here is committed work — it's a parking lot for considered-but-postponed
improvements.

---

## OpenAI **background mode** for long per-chunk LLM calls

**Status:** deferred. Current approach = synchronous Chat Completions call with a generous
read timeout. Background mode is the better production fit but is gated on a larger API
migration (see below).

### What it is
An async job model on OpenAI's **Responses API**: set `background: true` (requires
`store: true`), the POST returns immediately with a response `id` (`resp_…`), and you **poll**
`GET /v1/responses/{id}` (status `queued → in_progress → completed | failed | cancelled`)
instead of holding a connection open for the whole generation. Cancel via
`POST /v1/responses/{id}/cancel` (idempotent). Optional streaming with **resume** via a
`sequence_number` cursor (`GET …?stream=true&starting_after={cursor}`). Results are stored
**~10 minutes**; works with reasoning models + structured outputs.
Docs: https://developers.openai.com/api/docs/guides/background

### Why it's a good fit for this app
The processing pipeline makes potentially long (1–3 min) reasoning calls **per chunk on a
mobile device**. Background mode is materially more robust here:

- **Survives the phone backgrounding the app.** A synchronous long call dies when Android
  suspends the process, the screen sleeps, the user switches apps, or the radio hiccups.
  A background job keeps running server-side; we reconnect and poll. This is the core reason.
- **Eliminates idle-connection drops.** No socket sits silent for minutes (some carrier /
  corporate proxies kill idle sockets at ~60s); polling is a series of short requests.
- **Maps cleanly onto the existing Stop action** (live-processing notification, commit
  `517454c`): `POST /cancel` is a real server-side stop instead of abandoning a request and
  still paying for discarded tokens.
- **Composes with skip-finished-chunks + idempotent persist:** a job that finishes while the
  app is closed (and is resumed within ~10 min) fits the existing retry/resume model.

### Why we chose the current approach (synchronous + generous timeout) for now
- **Background mode is Responses-API-only.** The app is on **Chat Completions**
  (`GptApiRepository` / `GptChatRequest`, the completions endpoint, `response_format`
  schemas). Adopting it requires migrating to the Responses API — new endpoint, new
  request/response shape, structured outputs via `text.format` instead of `response_format`.
  That's a real workstream, not a flag flip.
- **The simpler fix is adequate while the app is foregrounded and the network is stable.**
  Bumping the OkHttp read/call timeout to ~**180s** (the default is only 10s — the likely
  cause of the original combined-call timeout) + a generous `max_completion_tokens` (capacity
  is cheap; 128k output ceiling) + low `reasoning_effort` + the existing chunk retry covers
  the common case. Good enough to **validate the design** before paying for the migration.
- **No throughput loss from deferring it.** Background mode buys *reliability*, not
  *parallelism*: the carry-forward state (open scene + evolving cast) makes chunk N depend on
  chunk N-1, so merged calls run sequentially either way. Deferring loses robustness on
  mobile, not speed.

### When to revisit / trigger to implement
- We observe sporadic mid-call connection drops in the field that don't correlate with total
  call time (idle-proxy / app-backgrounding symptom), **or**
- We take on the **Chat Completions → Responses API migration** anyway (it's OpenAI's
  strategic surface; Chat Completions is the legacy path). Background mode + the resumable
  stream + `cancel` should land as part of that migration, with the carry-forward-sequential
  caveat noted.

**Pairs with:** the layered-soundscape / extraction-pipeline plan in
`docs/superpowers/plans/2026-06-30-layered-soundscape-scene-graph.md` (the merged per-chunk
extraction call is what makes these calls long enough to care).

---

## Soundscape Phase-4 review carry-overs (deferred)

From the Phase 4 (soundscape resolution) review. All are **latent** with the current bundles —
every shipped asset is `ElevenLabs-Generated`, so the CC0 gate seeds **0** assets and the
resolution pass writes 0 `SceneLayer` rows (see memory `phase4-seeding-licensing-block`). They
bite only once real CC0 assets are sourced, so they were deferred rather than fixed blind.

### Atomic / non-destructive bundle re-seed on version bump
`AmbienceLibraryRepository.seedOneBundle` re-seeds a bumped bundle by
`deleteBundled(bundleId)` + re-insert. Because `sceneLayer.asset_id` is `ON DELETE CASCADE` and
re-inserted assets get **new** autogen ids, a version bump silently wipes every already-resolved
`SceneLayer` for that bundle, and a concurrent bake-seed on another `databaseWriteExecutor`
thread can delete a catalog row **between** the resolution pass's catalog snapshot and its layer
insert → `FOREIGN KEY constraint failed` (swallowed → half-resolved soundscape). *Now:* seeding
is serialized process-wide (`SEED_LOCK`), and the version guard means `deleteBundled` only fires
on an actual bump, so single-run correctness holds and there are no layers to wipe at 0 assets.
*Later (when assets exist):* make re-seed **upsert by a stable natural key** (e.g.
`(bundle_id, semantic_key, file)`) instead of delete+insert so ids are stable, or wrap re-seed +
re-resolution in one `@Transaction`; have resolution tolerate a vanished asset (skip that layer).

### Re-run resolution on genre-confidence / bundle purchase (not just end-of-extraction)
`SoundscapeResolutionRepository` advertises "re-runnable when genre firms up / ownership
changes," but the only trigger today is `ProcessTextFileViewModel`'s end-of-extraction call. That
is correct (final genre, all scenes bound), just not incremental. *Later:* call
`resolveProjectSoundscapeAsync` from `BundleRepository.setBundleOwned` (Play Billing purchase) and
optionally when `genre_confidence` crosses a threshold mid-book, so a newly-owned pack or a
firmed-up genre re-binds without a re-extraction.

### Bake lifecycle hardening (Phase-5 review carry-overs)
Accepted-for-now gaps in the record→bake flow, pre-existing patterns the single-pass
bake (`PageBakeRepository`, which replaced the two-pass stitch+mix) inherited:
- **Stale-completion guards:** `recordAllCharacterLines` re-arms `bakeStarted` without
  cancelling in-flight async work, so re-triggering a run while a previous bake is still
  processing lets the OLD completion race the NEW run. *Later:* a per-run token
  (increment on start, completions carrying a stale token are ignored) — cheap and kills
  the whole class.
- **No cancel on VM destruction:** an in-flight bake keeps running on the write executor
  when the ViewModel dies; a re-entered fragment re-renders into the same
  `cacheDir/soundscape/block_<id>` dir while the orphaned bake may still read/delete
  those files. *Later:* a volatile cancel flag checked between encoder chunks, set in
  `onCleared()`.

(Resolved by the single-pass bake, kept for history: the old "failed-mix residue" — the
bake now always reaches `onError` and deletes the render dir on failure — and the old
"fixed −6 dB narration under ambience" — the bake mixes narration at full scale.)

### `AmbienceAsset.effect_key` vs `semantic_key` modeling
Bundled rows currently store the semantic key in **both** `effect_key` (to satisfy `@NonNull`)
and `semantic_key`, which must therefore stay equal forever. Phase 5 retired the last
`effect_key`-keyed consumer (the legacy mood-based `selectLayers` bake path — the bake now
consumes resolved `SceneLayer` rows), so this is **unblocked**: make `effect_key` nullable and
`semantic_key` the primary selection key for bundled rows. Still deferred because it needs an
additive Room migration (schema churn) for a purely internal modeling win; fold it into the next
schema-touching change (note `AmbienceAssetDao.findByEffectAndLevel` still queries `effect_key`
for the per-project GENERATED-asset path).

### Cross-scene bed crossfades across page boundaries (scene-anchored model)
The scene-anchored pivot (`docs/superpowers/plans/2026-07-04-scene-anchored-domain-model.md`)
makes one baked page per scene, so the in-page cross-scene bed crossfades `BedSegmentPlanner`
performs today (same-bed merge + crossfade geometry across scene cuts inside a block page) no
longer have anywhere to happen — scene transitions land on page boundaries. *Now:* pages get
simple fade-in/out tails at their edges; adjacent same-bed scenes fade out and back in instead
of carrying over. *Later*, two options the span model supports: (a) render each page's ambience
with a short lead-in tail continuing the previous scene's bed and crossfade inside the first
seconds of the page, or (b) player-side crossfade between Media3 items (needs custom mixing —
Media3 has no built-in item crossfade). Revisit if the fade-out/fade-in seam is audible enough
to matter in real listening.

### Play Billing hardening (Phase-6 deferrals)
The Phase-6 store ships the plan-accepted minimum: client-side entitlements, no backend.
Deliberately deferred:
- **Server-side purchase verification / Play Developer API:** the plan explicitly chose
  "no backend," so entitlements come from `BillingClient.queryPurchasesAsync` on-device.
  Good enough for sound packs; revisit only if a backend appears for other reasons (then
  verify tokens server-side and set `obfuscatedAccountId` on the flow params).
- **Purchase-flow result surfacing:** a user-canceled or failed purchase is only logged;
  the store UI shows state via Room ownership flips (a cancel simply leaves the bundle
  unowned). If support tickets ever ask "I paid but nothing happened," surface
  `PurchasesUpdated` error codes as a user-visible message instead.
- **Price/locale refresh:** `ProductDetails` are cached per-process; a locale/currency
  change mid-session shows the old formatted price until the store screen re-queries.
- **Play Console prerequisite (user-side):** IAP bundles only light up once real one-time
  products exist in Play Console and their product ids are stamped into the bundle's
  `bundle.json` `sku` field (and the release is signed/uploaded to a testing track —
  billing does not work on debug sideloads without a license-tester account).

---

## True list-detail navigation on unfolded foldables (scene list | scene review)

**Status:** deferred. Current approach = width-qualified layouts: grids, capped columns, and
in-screen supporting panes (`layout-w840dp/` for TextPreparation and CharacterLines), with
navigation unchanged.

### What it is
On expanded width, show the scene list (`TextPreparationFragment`) and the selected scene's
review (`CharacterLinesFragment`) side by side, with the divider on the Fold hinge. Shape:
`androidx.slidingpanelayout:slidingpanelayout:1.2.0` (FoldingFeature-aware) +
`AbstractListDetailFragment`; the detail pane gets a nested nav graph and
`actionProcessedTextBlockSelected` routes through the detail pane's NavController on expanded
width, behaving as today on compact.

### Why deferred
It restructures the nav graph and both fragments' menu / back / action-bar behaviour, and the
build declares two navigation versions (2.9.8 and 2.3.5) that should be reconciled first. The
qualifier layouts already remove the stretched-phone look without touching navigation.


---

## Bookcloth shelf: pipeline-accurate status pill + block-extent strip on book cards

**Status:** deferred (2026-10-29, raised by the redesign's finish review). The current shelf
pill reflects only what `ProjectWithMetadata` carries: *Ready to play* (`isCompleted`),
*Not started* (`lastProcessedBlockId == 0`), *In progress* (otherwise).

### What it is
- Derive each book card's pill (and an in-place re-tint of the card) from its text blocks'
  `BlockState`s: *Waiting on AI* (`status_processing`), *Needs review* (`status_review`),
  *1 block failed* (`status_error`), *Ready to play* (`status_done`).
- Under the meta line, draw a segmented strip of the book's blocks **to scale by length**,
  each segment coloured by its state (the direction contract's "extent drawn to scale" raise;
  see `.impeccable/mocks/decision/assigned.html` for the sketch).

### Why it's a good fit
PRODUCT.md principle 2: pipeline state should read at a glance. Right now the shelf can't
show which book is waiting on the AI or needs review.

### Why deferred
It needs a per-project aggregate (block count/lengths/states grouped by `project_id`), which
means a new Room query/relation and a ViewModel change in the data layer
(`app/.../data/CLAUDE.md` contract). The redesign pass was scoped to presentation. The pill
and strip styles already exist (`Widget.Audiobook.Pill`, `status_*` / `_container` /
`_on_container`), so the remaining work is data plumbing plus binding in `ProjectAdapter`.

## Bookcloth: cast colours in the player + shelf→book container transform

**Status:** deferred (2026-10-29).
- **Player speakers:** the user's steer is that cast colours follow characters "through review
  and playback". Baked scene pages have no speaker timeline, so `PlaybackService` can't know
  who is speaking at a given position. Showing the scene's cast as cast-colour avatars under
  the player cover would need the queue to expose the current scene id plus a characters-in-scene
  lookup.
- **Motion:** the M3 container transform from a shelf book card into the Project Setup cloth
  header (cross-fade when animations are off) is the natural signature transition. It's
  deferred because Navigation-component shared-element transitions across the fragment's
  async LiveData load need postponed-enter handling.
