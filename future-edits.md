# Future Edits — deferred work & ideas

This file collects changes we have deliberately **decided are worth doing later** but are
**deferred for now**. Each entry records the idea, why it's a good fit, and why we chose the
current (simpler) approach for the time being, so the trade-off isn't re-litigated from
scratch. Nothing here is committed work — it's a parking lot for considered-but-postponed
improvements.

---

## Built-in (zero-setup) Gemini through **Firebase AI Logic**

**Status:** deferred (2026-11-26). Current approach: each user brings their own Gemini key, or uses "Connect OpenRouter".

### What it is
The app would call Gemini through Firebase AI Logic. No key ships in the APK, and App Check with Play Integrity blocks calls from anything that isn't the real app. There's also a per-user rate limit.

### Why it's a good fit
It's the only way to offer a model with no setup at all, without the extractable-key and shared-quota problems an embedded API key has.

### Why not now
- **Terms:** Google's Gemini API terms allow only PAID services when an app serves users in the EEA, Switzerland or the UK. A built-in free tier is therefore not allowed there, and the Firebase project would need Blaze billing.
- **Shared quota:** a project's free quota is shared by all users, about 6 requests per chunk.
- **Setup only the owner can do:** it needs a Firebase project, `google-services.json` and App Check registration, which only the app owner can create.

Revisit when the app is published and a paid Flash-Lite budget is acceptable (cents per book).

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

---

## On-device Supertonic TTS: deferred follow-ups

**Status:** deferred. Current approach: Supertonic 3 int8 (sherpa-onnx bundle), fixed
8 steps / seed 42, speed 1.0, no emotion handling, model downloaded from sherpa-onnx's
GitHub release. Research + device results:
[docs/research/2026-10-29-on-device-tts-models.md](docs/research/2026-10-29-on-device-tts-models.md).

- **Emotion / expression tags.** Settled: `<laugh>/<sigh>/<breath>` render as ~0.4–0.5 s
  pauses in BOTH Supertone's official fp32 pipeline and sherpa's int8 build (research report
  §5.1), so the free weights don't perform them. Remaining cheap option: map the NER emotion
  to a speaking-rate nudge. Real acting stays with the OpenAI tier.
- **fp32 bundle A/B.** ~400 MB instead of ~145 MB. Only worth it if int8 artefacts show up
  or tags turn out to work in fp32. Needs sherpa's `scripts/supertonic/` conversion
  (voice JSONs → `voice.bin`).
- **Self-hosted model mirror.** Supertone has dissolved and its repo is archived; the
  download URL points at sherpa-onnx's GitHub release. Re-host the archive (same SHA-256)
  before a public release.
- **Ship the OpenRAIL-M model licence** in-app (the bundle only contains the MIT code
  licence) plus the AI-content disclosure it requires. Mandatory before release.
- **Text normalization** (numbers, dates, abbreviations, Roman numerals) before synthesis;
  Supertonic reads raw graphemes. Per language, Bulgarian first.
- **More voices.** Only 5 per gender; large casts reuse presets. Community style inversion
  can mint extra Supertonic styles (licence/consent caveats in the research report).
- **Background-generation robustness.** Samsung moves sustained background CPU work to
  little cores (~25 s) and lmkd may kill large processes; consider charging-only
  generation for whole books.

---

## KittenTTS engine: deferred follow-ups

**Status:** deferred (2026-10-30, final review of the KittenTTS engine feature). Current
approach: Kitten voices a scene only when it is (re)generated by the normal per-scene job
chain, CPU only, English books only. Spec:
[docs/superpowers/specs/2026-10-29-kitten-tts-engine-design.md](docs/superpowers/specs/2026-10-29-kitten-tts-engine-design.md).

- **Re-voicing books that are already analysed/baked.** Switching the engine to Kitten
  doesn't touch existing pages: `force=false` skips any scene whose page exists, and pages
  baked with another engine aren't marked stale. A "generate whole book with this engine"
  action (a bake-only `ProcessingService` run that re-enqueues every scene with `force=true`,
  or a page-name/engine stamp that marks other engines' pages stale) is the natural fit.
  *Why not now:* it's a new user-facing flow with wake-lock/notification work, and Kitten is
  slow enough (~2.5× slower than real time) that a whole-book run needs the overnight /
  charging-only story first.
- **GPU offload.** Upstream's ternary-q4_0 export plus llama.cpp's OpenCL/Vulkan backends
  could take the speech LM off the CPU. *Why not now:* v1 is deliberately CPU only
  (`n_gpu_layers = 0`); the TQ2_1 ARM kernel patch is CPU-only, and Adreno/Mali backend
  quality varies by device, which needs per-device validation.
- **Non-English Kitten voices + a hint when Kitten is picked for a non-English book.**
  Language-specific voice catalogs once upstream ships them. Today a non-English book falls
  back to the Android engine for the whole job, and the cast collapses onto Android voices
  without telling the user; a Settings / Character Settings hint ("Kitten speaks English
  only — this book uses Android voices") would explain it. *Why not now:* there are no
  non-English Kitten voices yet, and the hint needs the book language in Settings, which is
  project-agnostic.
- **Notification Stop during the audio phase.** Stopping from the processing notification
  doesn't cancel scene jobs already queued in `SceneAudioOrchestrator`, and the audio-phase
  notification still shows the last chunk's text. Fix = an orchestrator cancel (clear
  `pending`, flag running jobs) plus audio-phase notification text. *Why not now:* cancelling
  mid-synthesis needs per-engine cancel paths (OpenAI calls, the Android TTS queue, the
  native engine threads) — larger than this feature.
- **Swapped-decoder detection.** `KittenModelRepository` verifies each file's SHA-256 only
  at download; afterwards `isFileDone` is size-only and `isComplete` existence-only, so a
  swapped/corrupted decoder of the same size (or a hand side-loaded one) loads and is cached
  under the pinned decoder's clip key. Verify the SHA on first load per process, or store the
  installed decoder's SHA next to it and derive the clip key from that. *Why not now:*
  hashing ~1 GB on every first load costs seconds; storing the hash needs an install-format
  change.

---

## On-device sound generation: deferred follow-ups

**Status:** deferred (2026-12-01, final review of on-device soundscape generation). Current
approach: a scene job generates the sounds its book lacks, one sound per book and cue key,
with fixed seeds; a sound that cannot be made has no layer in that job and is tried again by
the next one. Spec:
[docs/superpowers/specs/2026-11-27-on-device-soundscape-generation-design.md](docs/superpowers/specs/2026-11-27-on-device-soundscape-generation-design.md).

- **Remember a sound that cannot be made.** The seed of a sound is fixed
  (`SoundGenKeys.seed(projectId, effectKey)`), so a cue that
  fails once fails the same way for every later scene of the book that wants it. Each of those
  scene jobs pays for it again: for a bed, a 65 s generation under the big-model lease,
  a hotter phone, and every job queued behind it. Two ways out: a memo of failures keyed
  `project|effectKey|GENERATOR_ID` (a job that finds its cue there skips it; a new `GENERATOR_ID`
  makes every entry stale, the same rule that makes a stored sound stale), or a seed offset per
  attempt, so a later job gets a different take instead of the same failure.
  *Why it's a good fit:* the failure is deterministic by construction, so the retry can never
  succeed; the memo's key is the one the sounds already use, and the generator is the one place
  that both produces the failure and would read the memo.
  *Why not now:* a bed is no longer failed for its steady part (generator `p3`; that rule was
  the one failure seen on a real book, 4 of 14 beds on 2026-12-01, each generated and dropped
  again by every later job). What can still fail is a NaN/Inf or near-silent raw clip, a cue
  without a prompt, or a failed write: none of them occurred in that run.
  The memo needs somewhere durable to live and a rule for what the scene shows, and the seed
  offset gives up "one seed per book and key", which the PC mirror and the parity runs rely on.
  Decide between the two with numbers from whole books.
- **A way to cancel a scene job.** A scene job cannot be stopped: the processing Stop ends the
  extraction only, a job already queued or running goes on, and a Generate pressed for a scene
  whose job is still running is dropped as a duplicate. Since generation a job can also WAIT for
  hours (the analysis model, a hot phone, another scene's batch). A cancel would clear the queue,
  interrupt the running jobs and let the scene be queued again.
  *Why it's a good fit:* the generator already stops cleanly for an interrupted caller (a queued
  call never runs, a wait is abandoned holding nothing, a batch stops at its next unit of work,
  the lease is always given back), so the long new step is the cheap one to cancel; and it is
  what the notification's Stop should mean once audio is all that is left (see "Notification
  Stop during the audio phase" under the KittenTTS follow-ups).
  *Why not now:* the spec left Stop out of scope on purpose. Cancelling mid-synthesis needs a
  cancel path per voice engine (OpenAI calls in flight, the Android TTS queue, the two native
  engine threads) and a bake that can be abandoned, plus a button and its states on the scene
  list. Until then a job reads the scene's lines again after its sound step, so an edit made
  during a long wait still reaches the page.
- **Release hardening, before the first published release.** Two things that are fine for a
  build only its developer installs, and not for a published one:
  - *The side-loaded model.* `SoundGenModelRepository.getModelDir()` also accepts the model in
    external `files/sound_models/sa3-sm-sfx-v1/`, in release builds too, and "complete" means
    every file at its pinned SIZE; the SHA-256 is checked only for a download. So a file of the
    right size put there by hand is loaded as the model. Accept the side-load only in debug
    builds, or hash it once and remember the result. The same holds for the Kitten model (see
    "Swapped-decoder detection" above).
  - *Auto Backup.* The manifest has `allowBackup="true"` and both rule files
    (`backup_rules.xml`, `data_extraction_rules.xml`) are the empty samples, so everything is in
    scope: `sound_models/` (1.2 GB, and about as much again in `*.xnnwc` weight caches),
    `ambience_gen/` (every generated sound of every book) and the other model directories
    (`kitten_models/`, `tts_models/`, `llm_models/`). Exclude them from cloud backup and from
    device transfer: they are downloads and derived data, and far beyond what a backup may hold,
    so with them in scope the settings and the database are not backed up either.
  *Why it's a good fit:* both are small, local changes with no effect on how the feature works.
  *Why not now:* the side-load is how development runs and the instrumented coexistence test
  (`SoundGenCoexistenceTest`) get the model onto a phone, and hashing 1.2 GB on every check is
  too slow without a stored result, which is an install-format change. The backup rules want one pass
  over ALL the app's directories (the audiobook pages and voice clips in external storage, the
  API keys in the preferences), not a rule for one feature. Both belong to the release checklist,
  with the Room migrations that become mandatory at the same moment.
- **Validate 8 GB-class phones on hardware.** The device gate lets generation run from 7.5 GB of
  RAM, and the big-model lease exists so that such a phone can do it: generation never runs
  beside the analysis model or Kitten. Every measurement so far (memory peaks, seconds per sound,
  the heat that led to the pacing rules, the thread counts) is from ONE phone with 11 GB.
  *Why it's a good fit:* 8 GB is the class the memory design was made for and the one it is least
  proven on; a low-memory kill in the middle of a batch, or a phone that stays severely hot,
  would show there first.
  *Why not now:* no such phone was at hand during the build. Before the feature is advertised
  for that class, run a whole book on one: watch the generator's peak beside a voice engine, the
  low-memory killer, the thermal status over a long run, and whether 2 threads beside another
  queued or running scene job is still the right number.

---

## Audio files on disk: one folder for every book, and ids that come back

**Status:** deferred (2026-12-01, pre-existing-bug pass). Current approach: a project's pages
and line clips live in `<external files>/<output_audiobook_path>/`, its page copies in
`Music/AudiobookCanvas/<output_audiobook_path>/`, and a page is found by its name
(`<projectId>_scene_<sceneId>[_<lang>].mp3`). The clip sweep, the project delete and "Clear
audio cache" are safe in a shared folder now (`LineClipSweeper`, `ProjectAudioCleanup`); the
items below are what the folder layout itself still costs.

- **Every project gets the folder name "New Audiobook".** `output_audiobook_path` is the
  default audiobook title unless the user changes it, whatever the book is called, so all
  books share one app folder and one public Music folder.
  (The title a picked book file fills in on the New Project screen is the book's title only;
  it does not reach this path.)
  *Why it matters:* the public folder is what the user sees in a music player: every book's
  pages mixed in one album-like folder, told apart only by project id.
  *Why not now:* a per-book folder (the book's title, or the project id) means moving the
  existing pages, clips and Music copies, and deciding what a title change does to them.
- **A renamed audiobook leaves its old folder behind.** Changing the audiobook name changes
  `output_audiobook_path`; nothing moves. The old pages, clips and Music copies stay under the
  old name, the project looks unbaked, and a later delete cleans only the folder the project
  has at that moment (deliberately: a file is matched by project id and folder, never by id
  alone).
- **Project and scene ids restart after a destructive migration** (the pre-release stance
  wipes the database, not the files). An old `N_scene_M.mp3` can then be taken for a new
  scene's existing page (not observed), and an old `baked_N_scene_M.mp3` in public Music is
  removed with the NEW project N. `PlaybackPositionStore` resume points are keyed by project
  id in the same way. The delete also runs, with no dialog, when an import is abandoned
  (`TextChunkingViewModel.cleanupProject`): that project never had a page, so any
  `N_scene_*` it removes there is an earlier generation's file.
  *Way out:* a per-install generation (or a project UUID) in the folder or the file name; or
  wipe the app's audio folders in the destructive-migration callback. It ends with the first
  release, when migrations become additive again.
- **A deleted project's running scene job is stopped at its next step, not cancelled.** It
  leaves nothing behind (it asks for its project before the sound step, the bake and the
  publish, and cleans up as its last step; data-layer contract). But the lines it had already
  handed to a voice engine are voiced to the end of the scene, with OpenAI voices at the
  user's cost (a scene's lines are all dispatched up front, paced only by the 4-request
  budget), and a sound batch already inside the engine runs to its end, on a phone that may
  be hot, for sounds that are thrown away.
  *Way out:* ask for the project in the line dispatch loop and stop dispatching (then wait
  for the lines in flight, so the cleanup still sees their clips), and in the generator's
  per-unit callback next to the heat check (it can already stop a batch there).
  *Why not now:* both sit in code no JVM test reaches (the engines), and what they save is
  bounded by the two scenes that can run at once.


---

## Analysis chain: the sound pass and the on-device window

**Status:** deferred (2026-12-01, pre-existing-bug pass, finding F9). Current approach: the
sound request is the lab's (`chains/best8.json`, sound v5) whenever it fits the model's context
window; only a request that does not fit is cut down, by the app (`ExtractionChain.soundCues`,
`ChainBudget`; data-layer contract, item (9)). The items below would change the lab's prompt
bytes or the debug engine, so they were not done with the fix.

- **Ask only the scenes the assembly keeps, always.** `assemble` drops the cues of a scene that
  starts inside a line an earlier scene reaches, and the sound pass still asks for them whenever
  the request fits: three scenes inside one 2,500-token line are a request of about 8,000 tokens
  that fits the window, takes about four minutes to read on the phone, and keeps one scene's
  cues.
  *Way out:* build the sound request from `keptScenes` in `lab/passes2.py sound_build` /
  `chain.py` and in `ExtractionChain` together.
  *Why not now:* it changes lab requests, so it needs the lab's steps: a new sound variant and
  chain config, 5 seeds x dev chunks on Gemma (`run_pass.py sound`, LM Studio), the judge
  packet and a `LEDGER.md` row, then `export_chain_golden.py` and the replay test.
- **Give a scene its own segments, not whole input lines.** A scene starts and ends on
  segments, and the sound pass shows it the lines those segments lie in, so two scenes in one
  line read the same text. Same lab steps as above; it would also let the app keep a scene that
  starts inside a line (today the app maps scenes by input line).
- **An exact token count before generating.** The check is an estimate (the app's cl100k count
  with a 10% margin), calibrated on English only. The engine knows the exact count after
  tokenizing, before it reads anything, but refuses only a prompt that leaves under 64 tokens
  (`llama_spike_jni.cpp`), so a prompt that fits with too little room for its reply still runs
  to `context_full` (logged as a warning by `LocalGemmaFactory`).
  *Way out:* a `tokenCount(roles, contents)` entry in `:llamaspike`, used by the client for the
  check; or a reply-room argument to the native guard.
  *Why not now:* native code that only a phone run can check.
- **The other five passes are not checked.** Each holds the chunk once, so they fit at the
  default chunk size (about 2,400 to 2,900 prompt tokens on the phone for a 1,650-token chunk),
  but a chunk size set near the window fails every chunk at its first request.
  *Way out:* cap the chunk size offered while the on-device model is selected, or check it when
  processing starts.

---

## Premium failures: deferred follow-ups

**Status:** deferred (2026-12-02, premium cloud voices Task 8).

- **The scene tiler writes whole `scene` rows back.** `SceneRepository.tileScenesSync` reads a
  book's scenes, repairs their offsets and `update`s the changed rows whole, `last_error`
  included. A scene job that stores or clears that column in the milliseconds between the read
  and the write is undone: a cleared error comes back (the row shows Failed over a baked page) or
  a new one is lost (the pause still holds, the row does not say why).
  *Way out:* an offsets-only `UPDATE scene SET start_offset, end_offset WHERE id` in the tiler,
  like the column writes of `projectProcessingState`.
  *Why not now:* the window is milliseconds and the next job of that scene puts it right; the
  tiler belongs to the analysis pass and has no test of its own yet to change it under.
- **Jobs resumed after extraction run without the processing service.** A key validated after
  the run ended resumes the failed and held-back books' scene jobs (`resumeAfterPauseCleared`) with no foreground
  service or wake lock, like a manual Generate; with the screen off they may stall.
  *Way out:* start the processing service (or a small audio-only one) while resumed jobs run.
  *Why not now:* the same holds for every manual Generate today; it belongs to a wider look at
  audio work outside a processing run.

---

## OpenAI speech models shut down 2027-01-06: the OpenAI voice engine

**Status:** deferred (2026-12-02, premium cloud voices Task 10). Current approach: the OpenAI voice
engine still calls the speech endpoint (`openai_speech_endpoint`) with its current models.

- **OpenAI's speech models shut down on 2027-01-06.** After that date the "OpenAI" entry of Voice
  engine stops voicing scenes. The replacement, `gpt-realtime-2.1-mini`, is Realtime-API only (a
  WebSocket/WebRTC session, not a request that returns a file), so it is not a drop-in change of
  model id.
  *Way out:* either a Realtime client that streams one line per session into a clip file, or
  point the OpenAI engine's users at Soniox / ElevenLabs (already shipped as premium engines).
  *Why not now:* migrating the OpenAI speech path was a non-goal of the premium-voices spec; the
  two premium engines cover cloud voices, and a Realtime client is a project of its own.

---

## Telling projects apart, and deleting the right one: deferred follow-ups

**Status:** deferred (2026-12-01). Current approach: the delete dialogs name the projects they
delete (card name, project name when it differs, book file, scene count; `util/DeleteDialogMessage`),
and picking a book file names the project AND the book after it (`util/NewProjectAutoFill`), so
a fresh import's shelf card reads its file's name.

- **Projects made before that keep "New Audiobook" on their cards.** The card shows the book
  title first (`BookCloth.displayTitle`), and nothing renames an existing project: only the
  delete dialog (book file, scene count) and the project screen tell such cards apart.
  *Way out:* show the book file's name on the card, or rename them once from their book file.
  *Why not now:* a one-off for the owner's own installs; renaming them by hand does the same.
- **Delete removes what is selected when it is confirmed, not what the dialog named.** The
  dialog opens only when the two are equal (`DeleteConfirmation.names`) and is modal, so they
  cannot drift today.
  *Way out:* carry the ids in the dialog's result and delete exactly those.
  *Why not now:* it changes the delete path, which this pass left alone.
- **The project screen's dialog shows the STORED names.** That screen saves its fields only on
  pause or Save, so after an unsaved rename the dialog still shows the old name (the right
  project is deleted).
  *Way out:* save before asking for the confirmation.
  *Why not now:* the save and the read would race on the 8-thread database pool.
- **A project name becomes a folder name on the first save.** `updateProjectWithMetadata`
  stores `<project name>.mp3` as `output_audiobook_path`, and a name taken from a file of a
  cloud provider may hold characters a folder name may not (`:`, `?`). A typed name had the same
  risk; the default "New Project" did not. See also "Audio files on disk" above.
  *Way out:* derive the folder from the project id, or clean the name.
  *Why not now:* it moves existing audio; it belongs to the folder-layout work.

---

## Paragraph starts for PDFs and for books already imported: deferred

**Status:** deferred (2026-12-27). Current approach: the importer keeps where a book's paragraphs start
(`util/ParagraphBreaks`, `textBlock.paragraph_starts`) and the multi-pass analysis shows them to the
model. Where they are not known, the model is asked as before.

- **Most PDFs do not show their paragraphs.** The text comes out as the page's lines with no blank line
  between two paragraphs, and a guess would tell the model something false.
  *Way out:* read the first-line indents or the line gaps from PDFBox's text positions in `PdfFileRepository`.
  *Why not now:* it needs PDFs of several publishers to measure; EPUB, DOCX and TXT are covered.
- **Books imported before v17 have none.** Importing the book again gives them.
  *Way out:* chunk the kept copy of the imported file again and fill the column where the strings match.
  *Why not now:* only the owner's own installs hold such books.
