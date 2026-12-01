# On-device soundscape generation (Stable Audio 3) — design

Date: 2026-11-27 · Status: draft for review (builder check done, owner answers folded in) · Piece 1 of 3

This is piece 1 of three agreed pieces, built in this order:

1. **This doc.** On-device generation of a book's beds and one-shots, with today's random one-shot
   scattering.
2. **Cue anchoring with gpt-5.4.** The production analysis records each one-shot's trigger phrase, and
   placement uses it, so "the dragon roared" is followed by a roar.
3. **Pushing the local models to anchor.** Lab experiments on an anchoring pass for Gemma, Nemotron and
   Gemini, scored against piece 2's output, then ported into the app's chain.

Pieces 2 and 3 get their own design docs. Nothing here may block them. In particular, the one-shot
placement step must stay replaceable (see "One-shot placement").

## Intent and why

Today a book's soundscape comes from pre-made audio packs: CC0 bundles plus purchasable genre bundles. A
scene gets only the sounds the user owns, and anything else falls back to the "nearest mood" asset.

The `sa3spike` app showed that Stable Audio 3 small-sfx runs on the phone's CPU:
- correct output, checked bit-exact against Stability's own reference;
- about 8× realtime;
- sounds the owner judged "amazing" for Dune scene 327.

This feature lets the user choose **on-device generation** instead of the packs. The book's sound cues
are then generated on the phone, flavoured by the book's genre. Every cue the analysis asks for gets a
real, fitting sound, with no pack purchase. The audio is generated for this user's own render, which is
the licensing route the soundscape rules already allow (`tools/soundscape/CLAUDE.md`).

## Goals

- **A Settings choice:** *Pre-made audio packs* (today's behaviour, the default) vs *On-device
  generation*.
- **In generation mode, every scene audio job generates first.** This applies to manual Generate and to
  automatic generation. Before any voice synthesis, the job generates the scene's missing bed and
  one-shot sounds with the Stable Audio model, then bakes as today:
  - the bed fades in at the scene start and out at the scene end;
  - one-shots are scattered at their cue density;
  - narration sits on top.
- **A cue is generated once per book and reused.** The same cue in many scenes must not regenerate
  (owner's decision).
- **Visible progress.** The scene screen and the processing notification say what sound generation is
  doing, and why a scene is waiting (see "Visual feedback").
- **The model is managed like Kitten:** downloaded from Settings and offered only on capable phones,
  8 GB included. It is loaded and unloaded on demand, never beside another big model.

## Non-goals (this piece)

- Anchoring one-shots to text. That is pieces 2 and 3; here one-shots keep today's random scattering.
- Generating per-scene unique prompts from scene descriptions. Prompts come from the cue, not the scene
  text (owner chose reuse).
- Cross-scene bed crossfades (already deferred in `future-edits.md`), ducking, and music generation.
- Selling or shipping generated audio as files. Generated sounds stay private to the device and the
  book.
- Wiring the unused ElevenLabs `AmbienceGenerationRepository`. Leave it as it is.

## Anti-goals (would make this a failure even if it works)

- The model and the on-device analysis model (~5 GB) plus a voice engine pushing the phone into OOM
  kills mid-book.
- A broken bed loop: an audible click or level jump every 30–40 s under a long scene. Raw generated
  clips jump 3–9 dB at the wrap point (measured), and the renderer hard-wraps.
- Switching the setting leaving a scene silent, or making a new or forced bake use the wrong source.
  Already-baked pages keep their sound by design (see the scene job section).
- Pack mode changing beyond the agreed cue-scale fix (see "Cue scale fix").

## Constraints

- **Runtime.** It is the spike's port: LiteRT `com.google.ai.edge.litert:litert` ≥ 2.2.0
  (`CompiledModel`, XNNPACK CPU, weight cache).
  - Pipeline: T5Gemma → rung DiT → SAME-S rung decoder.
  - Files are bound by tensor name, never by position.
  - The spike's PARITY tooling (`sa3spike/pc_reference/`) and the bit-exact upstream check are the
    correctness references, and the ported engine must pass PARITY on a device.
  - Contracts in `sa3spike/README.md`.
- **Release module.** `sa3spike` must never ship and `:app` must not import it. The engine moves to a
  new release library module with its own README contract, modelled on `:kittentts`. LiteRT has never
  been tested in one APK with sherpa-onnx's ONNX Runtime and the Kitten/llama natives; that must be
  proven first.
- **Model files** (~1.2 GB) come from the ungated HF repo `stabilityai/stable-audio-3-optimized`
  (`tflite/…`). The tokenizer comes from the GitHub `optimized/tflite/models/tokenizer.model`.
  - Files: `t5gemma/encoder_fp16.tflite`, `sa3-sm-sfx/dit_w8a8.tflite`, `same-s/dec_w8a8.tflite`,
    `tokenizer.model`.
  - Each file is pinned to a commit and a SHA-256, as Kitten pins its files.
  - The XNNPACK weight caches (`*.xnnwc`, about as large again) are written next to the models on
    first load, so the free-space check must cover both.
- **Licensing.** The weights are under the Stability AI Community License (free commercial use below
  $1M revenue, with registration) plus the Gemma Terms. Settings shows a licence row, as Kitten does.
  The owner signs this off before release; it does not block building.
- **Memory and threads.** Peak RSS is about 1.9 GB (T5 stage); the DiT is 0.9–1.2 GB. One model is
  loaded at a time within a generation. The engine is not thread-safe.
- **Pre-release DB stance.** Schema changes ship without migrations (destructive fallback), but this
  design needs no schema change (see below).
- **Thermal.** Back-to-back long renders reached thermal status 4 while charging. Generation is bursty
  and short per cue, which is acceptable for v1 (see risks).

## Approaches considered

| | Approach | Trade-off |
|---|---|---|
| **A (chosen)** | A step at the start of each scene job, on ONE process-wide model thread. *(Refined after the builder check: models are loaded and unloaded on demand per job, and generation never runs beside another big model; see "Memory coordination".)* | Fits the orchestrator's per-scene unit of work and the existing Kitten/Supertonic engine pattern. Early scenes pay for most of the book's cues. |
| B | A batch step before each run of queued scene jobs: generate every missing cue for all of them, release, then voices. | The model and a voice engine are never co-resident, and there is one load per batch. But it adds a stage outside the scene job (queue, progress, stop and idle semantics all change) and delays the first page. |
| C | Generate a book's whole cue set right after analysis. | Doesn't fit chunk-by-chunk processing (cues keep arriving), and it spends time on scenes never generated. Ruled out. |

The owner picked **A**.

## Design

Items marked *(my call)* were filled in by me, not decided by the owner. Review them.

### Setting and gating

- **Preference.** In the Soundscape category, add a ListPreference **Sound source** with the values
  *Pre-made audio packs* (`packs`, default) and *On-device generation* (`generate`). It sits under
  `soundscape_enabled` and depends on it. *(my call: a list, not a switch, so that a future option,
  e.g. a cloud generator, fits.)*
- **Model rows.** Below it, a model row (download / resume / delete, same states and dialog as
  `kitten_model`) and a licence row.
- **Device gate.** Offered only where the device passes a support check with Kitten's criteria:
  arm64-v8a, `asimddp` and `i8mm`, and total RAM ≥ 7.5 GB. 8 GB phones are in scope (owner's decision).
  They fit because generation never runs beside another big model (see "Memory coordination").
  *(my call: the CPU features, since XNNPACK would run elsewhere, just slowly.)*
- **Unsupported devices:** the entry is hidden and a stored `generate` resets to `packs`, as Kitten does.
- **Model not ready:** choosing generation shows the same toast pattern as the voice engines ("packs
  will be used until the model is downloaded").
- **Per-job fallback:** the job resolves the effective source once. Generation runs only when the
  preference says so, the device is supported and the model is installed; otherwise the job uses packs.
  A model that fails to **load** also falls back to packs for that job (logged) rather than aborting the
  page. *(my call: ambience is decoration; voices are the product.)*

### Where generated sounds live

- **Storage reuses `ambienceAsset`, so the render path doesn't change.** Generated sounds are
  per-project `AmbienceAsset` rows with these fields:
  - `project_id` set;
  - `source = GENERATED`;
  - `semantic_key` = cue key;
  - `category` = `BED` or `ONESHOT`;
  - `intensity_level` = intensity tier;
  - `file_path` = absolute path;
  - `license = "SA3-Generated"`;
  - `provenance` = generator id, i.e. model id, prompt-template version, steps and seed.
- **No schema change.** The render path already resolves non-bundled rows to their absolute file
  (`AmbienceLibraryRepository.resolveBundledFile`), and `renderAmbienceForScene` already merges the
  project's assets into its lookup.
- **Files** go under `filesDir/ambience_gen/<projectId>/`, as 44.1 kHz stereo 16-bit WAV.
  - Rows CASCADE on project delete; files are removed with the project's other files. *(builder: find
    where project files are deleted and add the directory.)*
- **Dedup key: `(project, role, semantic_key, intensity tier, generator id)`.**
  - **Intensity tier** = cue intensity bucketed to 3 tiers (low 1–3, mid 4–6, high 7–10). *(my call)*
    The analysis emits 1–10. Dune has 74 distinct key+role pairs; with raw intensity that would be 141
    generations, and tiers keep it near ~100.
  - **Generator id** is in the key. Changing the model, the prompt template or the step count stops old
    rows matching. They are then orphans, and are deleted when the next job for that project finds them.
    *(my call, mirroring the content-addressed clip cache.)*
  - `distance` is **not** in the key. It stays advisory, as today.

### Prompt from a cue *(my call; the template is versioned)*

- **Inputs:** cue key, role and intensity tier, plus the project's `genre_label`
  (`ProjectProcessingState`, e.g. "science fiction"). `AudiobookData.genre` is never populated.
- **The genre must settle first (owner's decision: it needs 2–3 chunks).** `genre_label` is rewritten
  after every chunk, so automatic generation waits until the genre has settled. That means at least 3
  chunks processed, or extraction finished for shorter books, whichever comes first.
  - In generation mode, the automatic path does not enqueue scene audio for a project before that point.
    Those scenes are enqueued on the first auto-enqueue after it. *(my call: deferring beats baking
    early scenes with packs that would never be revisited.)*
  - A manual Generate before that point uses the current label. *(my call: the user asked explicitly.)*
  - The genre used is recorded in each asset's `provenance` but is NOT part of the dedup key. A cue is
    generated once per book (owner's decision).
- **Template:** a short English descriptive phrase per vocabulary key, a table of all 150
  `SemanticVocabulary` keys, plus an intensity adjective (soft / moderate / intense) and the genre. For
  example: bed `desert`, tier high, sci-fi → "intense open desert ambience, strong wind over dunes,
  blowing sand hiss, science fiction".
- **Role wording:**
  - Beds say "continuous ambience, no music, no voices".
  - One-shots say "single short … sound effect, isolated".
- **Mood-bed keys** (dread, tension, wonder, …) map to an ambient drone or texture description, not to
  music.
- **Why a table:** the spike showed SA3 drops parts of long multi-idea prompts. In the Dune bed test the
  "rumble" swallowed the "wind" and "sand". Short, single-idea phrases per key are the safer default.
- **Seed:** deterministic from `(project, key, role, tier)`.

### Generation and post-processing per cue

- **Beds.**
  - Length: 38.6 s, which is an exact DiT rung (416).
  - Make the clip loop-safe at generation time: crossfade its tail into its head over ~2 s (equal-power),
    and write the trimmed loop. Then the renderer's hard wrap is seamless.
  - Normalize loudness to a target matching the bundled beds' typical level, so `BED_BUS_BUDGET` volumes
    behave as with packs. *(builder: measure the bundled beds and pick the target.)*
- **One-shots.**
  - Length: 4.46 s (rung 48).
  - Trim trailing near-silence and add a short fade-out.
  - Normalize loudness to the bundled one-shots' typical level. This matters: the spike's footsteps were
    25–30 dB below the engine.
- **Write files atomically** (tmp, then rename) **before** inserting the row. A row exists only for a
  complete file, so existence == validity, as for voice clips.
- **Steps: 8** (the trained default), with 4 threads (best measured).

### Scene job change (approach A)

In `SceneAudioOrchestrator.runSceneJob`, the new step runs only when the effective source is
`generate` and soundscape is enabled. It comes after the page short-circuit and before
`gcOrphanClips`/synthesis:

1. Parse the scene's cues and run them through the **same selection rules as packs**: the caps
   (`MAX_BEDS`, `MAX_ONESHOT_POOLS`, lowest prominence dropped), bed volumes on `BED_BUS_BUDGET`, and
   one-shot volume and frequency. Only the asset lookup differs: it uses the project's GENERATED rows,
   not the owned packs.
   - Factor that out of `SoundscapeSelector` so both modes share it. *(my call)*
   - A key outside the vocabulary is dropped, as today.
2. For each surviving cue without a matching GENERATED row, generate it on the model thread.
3. Write the scene's layers (`sceneLayerDao.replaceLayersForScene`) pointing at the generated assets.
4. Continue as today: synthesis, ambience render, bake.

**Mode switch.** Layers are derived data, so each job re-resolves its scene's layers for the **active**
source.
- In pack mode, a scene whose layers point at GENERATED assets is re-resolved from packs.
- In generation mode, the job always rewrites them from generated assets.

That makes switching back and forth automatic. The end-of-extraction pack resolution
(`resolveProjectSoundscapeSync`) stays as it is. It is harmless in generation mode because the job
overwrites the scene's layers.

**Failure.** If generating one cue fails, that layer is dropped for this job (logged), and the next job
retries it. Generation never aborts the page.

**Stop.** Out of scope. Scene jobs have no cancel path today: the processing Stop only stops
extraction, and synthesis already runs to the end. Generation behaves the same way. *(my call)*

**Baked pages are not invalidated by a source switch.** This follows the voice-engine precedent
("scene pages are never touched"). A finished page keeps its sound until the user presses Generate on
it, and new or forced bakes use the active source. *(my call)*

**Progress.** For a scene whose cues are all cached, the bar is unchanged. When generating, the first
part of the bar covers generation (cues done / cues to generate). *(builder: pick the split. The rest
keeps today's synthesis 0–0.5 and bake 0.5–1 proportions.)*

### Engine ownership (mirrors Kitten)

- One repository (e.g. `SoundGenRepository`) owns ONE static single-thread executor and the engine.
  Every load, generate and unload runs on it.
- **Models are loaded and unloaded on demand (owner's decision).** Nothing heavy stays resident between
  jobs; only the tokenizer (~4 MB) is kept.
  - A job's cues are generated **stage-major**: T5 for all its prompts, then the DiT for all, then the
    decoder for all.
  - Each stage's model is loaded once per job and closed straight after, so peak memory is the largest
    single stage (~1.9 GB, T5). *(my call: stage-major amortizes the loads; the weight cache makes
    reloads ~0.1–1 s.)*
- Two parallel scene jobs that both need cues queue on this one thread.

### Memory coordination (owner's decision: support 8 GB phones by pausing)

Generation never runs while another big model is resident. Before a job's generation batch, the
generator takes a process-wide **big-model lease**:

- **The on-device analysis model loaded** (`LocalLlm.Factory.isLoaded()`): generation **waits**. It does
  not unload it, because the analysis model is reused across chunks.
  - Books processed on-device therefore get their sounds, and their scene pages, after extraction
    releases the model.
  - The owner accepted that this slows books down.
- **Kitten engine loaded but idle:** the generator asks it to release (`KittenTtsRepository.releaseEngine`).
  Kitten reloads lazily for the next synthesis, as it already does after an idle release.
  - Waiting is not an option here: Kitten is only released when the queue goes idle, and a waiting
    generation step keeps the queue busy. That would deadlock.
- **While the generator holds the lease,** loading the analysis model or Kitten waits until the current
  batch finishes. A batch is seconds per cue.
- **Supertonic and cloud/OpenAI paths are small or remote** and don't take the lease. *(my call)*

*(builder: the exact primitive — a fair lock or semaphore plus the two "is loaded" probes, wired into
the analysis model's load in `CloudLlmRepository.clientFor` and Kitten's load. No other engine
behaviour changes.)*
- A model repository (download / resume / verify / install / delete) reuses `ResumableDownload`, with
  process-wide state and a LiveData status for Settings, exactly like `KittenModelRepository`.

### Visual feedback (owner's request; option B picked from mockups)

The new work, and especially the new **waits**, must never look like a stuck scene.

Two layouts of the scene screen were mocked up for the owner (the mockup was a throwaway page of
the brainstorm and is not kept in the repository; what it showed is written out here):

- **Option A: captions only.** Every scene row says what its job is doing in one line under its
  progress bar, and the status pill gains a "Waiting" state, so a scene held back by a wait never
  looks stuck.
- **Option B (picked): the same captions, plus a status card for the sound generator.** A card at
  the top of the scene list, like the analysis model's live status card, says what the shared
  generator is making right now and how fast. The mockup's card read: "Sound generator · creating
  'desert' bed (intense)", and under it "Step 5 of 8 · 2.1 s per sound · scene 12 · 2 of 4 new
  sounds". Below it the rows were as in A: a generating scene with its bar and "Creating sounds
  2 of 4 · desert bed", a waiting scene with the Waiting pill, a running bar and "Waiting for the
  book analysis to finish (on-device model in use)", and a finished scene with "Sounds ready:
  3 reused, 1 new".

The same page proposed the notification's extra line, shown once while generating and once while
waiting (see "Notification" below). The details of option B:

**Scene screen** (`TextPreparationFragment` scene list, `SceneAdapter`):
- **Per-scene caption under the progress bar,** saying what the job is doing:
  - "Creating sounds 2 of 4 · desert bed"
  - "Voices 14 of 31"
  - "Mixing"
- **A new Waiting pill state** (its own colour), with a caption saying why, plus an indeterminate bar
  where it makes sense:
  - "Waiting for the book analysis to finish (on-device model in use)"
  - "Sounds start after the genre is settled (chunk 2 of 3)"
  - A scene deferred for the genre is not in the queue (see the genre rule), so its caption comes from
    the project's settle state, not from a running job.
- **A finished scene in generation mode** may show "Sounds ready: 3 reused, 1 new". *(my call; drop it
  if it clutters.)*
- **A status card at the top for the shared sound generator,** modelled on the analysis model's live
  card (`ModelActivity` / `ModelActivityText`). It shows:
  - what it's making now ("Sound generator · creating 'desert' bed (intense)");
  - the diffusion step (5 of 8);
  - seconds per sound;
  - which scene, and n of m new sounds.
  - It is visible only while the generator is loading, generating or waiting for its lease.

**Notification** (the existing `ProcessingService` notification): one extra line while sound
generation is active or waiting. The chunk, analysis step and heat lines stay.
- Generating: "Creating sounds for scene 12 (2 of 4)" and "Sound generator: 'desert' bed, intense".
- Waiting: "Sounds wait for the analysis model (5 scenes queued)".
- *(my call: the owner didn't comment on the notification mockups, so treat them as the proposal.)*

**Plumbing** *(my call)*:
- **Per-scene state.** The orchestrator's per-scene progress gains a phase and caption alongside the
  existing fraction: generating sounds (n/m, current cue) / waiting (reason) / voices (n/m) / mixing.
  It is published the same way as `getSceneProgress`, at the same whole-percent throttling, plus phase
  changes.
- **Generator status.** The generator posts a process-wide `ModelActivity`-style LiveData: loading
  stage, cue, step k/8, waiting-for-lease reason. The card and the notification read it.
- *(builder: whether that is a new LiveData or new `ModelActivity` phases; keep the analysis card's
  behaviour unchanged.)*

### One-shot placement

- Unchanged: `SoundscapeInputBuilder` → `OneShotScheduler` (density, seed). Generated one-shots plug
  into the same `LayerSpec` path.
- Piece 2 will replace or augment this step with anchored times, so don't fold scheduling into the
  generation code.

## Verification expectations

- **Engine.** The release module passes PARITY on the device against the spike's PC reference
  (int8-vs-fp32 cos at the spike's levels), and the tokenizer test vectors pass.
- **Pure helpers are JVM-tested:**
  - cue → generation key (tiering, generator id);
  - prompt template (every vocabulary key has a phrase);
  - loop crossfade (a looped render has no level jump at the seam);
  - loudness normalization;
  - the shared selection rules giving the same layers as before in pack mode.
- **On device:**
  - one Dune scene in generation mode → page bakes with the generated bed and one-shots;
  - a second scene with the same cue reuses the file (no generation);
  - switching back to packs re-resolves;
  - with on-device analysis running, generation waits until the analysis model is released;
  - Kitten is released before a generation batch and reloads for the next synthesis;
  - no OOM on an 8 GB-class phone through a whole on-device-analysed, Kitten-voiced book.
- **Feedback on device:** a generating scene shows its caption and the generator card; a scene waiting
  on the analysis model or the genre shows the Waiting pill and reason; the notification line appears
  and clears.
- **Pack mode** gets the same layers as before; only the cue-scale fix changes volumes (JVM-pinned).

## Left to the builder

These are listed above as *(builder: …)*. In addition:
- exact module and class names;
- how LiteRT coexists with the other natives in one APK (packaging options, ABI filters);
- the free-space threshold;
- the exact loudness targets and fade lengths.

## Risks / open items

- **APK native coexistence** (LiteRT plus ONNX Runtime plus llama/ggml) is unproven. Prove it before
  anything else.
- **Thermal:** a first scene of a new book may generate ~10 cues back to back. There's no pacing in
  v1, so watch it on device. *(Withdrawn after the phone run: see Amendments, item 2.)*
- **Prompt adherence:** the per-key phrase table is a first draft, and it gets tuned by ear.
- **Waiting on the analysis model** means on-device-analysed books get their scene audio only after
  extraction. That's accepted, but watch that the processing service and wake lock don't drop queued
  generation (`runWhenIdle` consumers).

## Cue scale fix (both modes; owner's decision)

- **The bug.** The analysis emits cue `intensity` and `prominence` on a 1–10 scale (the chain prompt
  states it). `SoundscapeSelector` assumes intensity 1–4 and prominence 0–100. As a result:
  - one-shot volume = `round(25·prominence/100)` is 0–2;
  - a prominence-5 one-shot plays at about −40 dB, and prominence 1 is dropped;
  - bed budget splits and caps are off too.
- **The fix, in the shared selection rules,** so it applies to packs as well:
  - treat cue intensity and prominence as 1–10;
  - map prominence onto the volume formulas' 0–100 range;
  - map intensity onto the packs' intensity levels (and the generated tiers above);
  - make the gpt-5.4 extraction prompt state the same 1–10 scale.
- **Pack mode changes audibly.** One-shots become audible. The owner accepted this: the packs can be
  regenerated or re-levelled with `tools/soundscape` if needed.
- *(builder: the exact maps, plus JVM tests that pin a prominence-5 one-shot to an audible volume and
  keep bed budget normalization.)*

## Amendments — 2026-11-29 (owner's decisions after the on-device run)

The Task 13 phone run measured three things that changed the design. The owner decided:

1. **Beds are generated longer and cropped to their steady part** *(since 2026-12-01 only when
   that part is 20 s or longer: see the withdrawn rule below)*.
   - The problem: on 7 of 13 generated beds the model faded the sound out over its last 5–9 s, and some
     fade in over the first 1–2 s. The looped ambience then nearly vanished for seconds every 36.6 s
     loop, which is the "broken bed loop" anti-goal.
   - Beds are now generated at an exact DiT rung of **704 latents (≈ 65.4 s)** instead of 416.
   - After generation, the level is measured per 1-second block. Only the longest **steady** run is
     kept: blocks within ±3 dB of the clip's plateau, i.e. its 80th-percentile block level.
     - The plateau replaced the median after the first phone check: a fade-dominated desert bed put
       the median on its slope.
     - The clip is cropped to the run, made into a loop with the existing 2 s equal-power crossfade,
       then normalised as before.
   - **Withdrawn (R49, owner, 2026-12-01): the steady run as a gate, and the second take.** As
     first built, a steady run shorter than 12 s, or one that was dead air, was generated once more
     with the next seed in the same batch and counted as a failed sound if that take had none
     either; runs between 12 and 20 s were used and logged. On a whole book that dropped 4 of 14
     beds (their scenes had no bed), generated 7 twice and left loops of 13-16 s. The owner: "get
     rid of this — beds sounded fine yesterday".
     - Now a steady run of 20 s or more is the loop, as above. With a shorter one the WHOLE
       65.4 s clip is made into the loop and normalised.
     - *(builder's call: the ruling does not say)* A steady run of 20 s or more that is dead air
       (under -70 dBFS) counts as none, so that bed loops its whole clip too. Cropped to, it
       would be the clip's hiss lifted into a bed; the old rule failed such a bed.
     - A bed is never failed, and never generated again, for its steady run. Every other failure
       rule stays (engine error, no prompt, NaN/Inf, a raw clip under -70 dBFS, a failed write).
     - The cost, accepted: a bed the model fades dips once per 63 s loop.
   - Generation cost per bed is about 1.7× (owner accepted).
   - The generator id moves to `p2`, so every sound generated before this change is regenerated once.
     The version rule now applies, because real sounds were generated during the phone run. R49
     moves it to `p3` for the same reason.
2. **Heat pacing.** Automatic generation with cloud analysis took the phone to thermal status 4
   (critical) within 30 s. "No pacing in v1" is withdrawn. The owner's decision was "wait while the
   phone is hot, by the existing cool-down setting, with a safety floor, and fewer threads beside
   another job". The rulings made while it was built settled the rest. They are numbered R39 to R43
   in the build's working ledger, which is not kept in the repository, so each is stated in full
   here. The owner changed two points on 2026-12-01, after the phone run: what the heat rule
   promises, and which job counts as busy for the thread count (both marked below). This item is
   the rule as built:
   - **The contract is "pause at status 3", not "never above 3" (owner, 2026-12-01).** The generator
     stops starting and stops going on while the phone is severely hot. It does not promise that
     the status never passes 3: on the phone run it reached 4 twice, for about 10 s and 27 s, both
     times while the batch was already paused at 3 (the other scene job's voices and the cloud
     analysis kept heating it). Short spikes to status 4 during automatic generation are accepted.
   - **The safety floor is everybody's.** No batch starts, and none goes on, at thermal status ≥ 3
     (severe). No setting turns it off. Every wait looks again every 2 s.
   - **The cool-down setting applies only with on-device analysis (R42).** The owner's existing
     on-device-model cool-down setting (`CooldownPolicy`: fixed pause since the last batch, wait
     while warm, or battery temperature) paces generation only while the on-device analysis model
     is the selected provider. Its Settings rows are shown only then, and a setting nobody touched
     reads as "while warm", on: applied to everybody, it would make every cloud user's batches
     wait, up to ten minutes each on a merely warm phone, by a switch they cannot see. With any
     other provider the stored value is ignored and only the safety floor applies. The setting is
     looked at only BEFORE a batch, never inside one.
   - **Before a batch, holding nothing.** A call that has something to generate first waits (the
     floor, and the setting where it applies) BEFORE it asks for the big-model lease, so a generator
     that only cools down keeps no other model out of memory.
   - **Again once the lease is held (R39).** The wait for the lease has no time limit (the analysis
     model for a whole extraction run, a busy Kitten), so a batch could otherwise start hot. With
     the lease in hand the floor is checked again; severely hot, the lease is given back, the call
     cools as before and asks again.
   - **Cooling before a batch is bounded at 10 minutes per call.** The waits before the lease and
     after it share ONE ten minutes. After that the lease is kept and the batch starts, hot or not
     (logged as a warning). Without the bound a phone that stays hot would hand the lease back and
     forth for ever and the scene job would never end.
   - **Inside a batch (R40).** A batch that only looked before it started would run on for minutes
     on a phone that got hot meanwhile, so the floor is applied in the middle of a batch too:
     before every unit of work, i.e. each prompt, every DiT step and each decode (so at every step
     and every stage boundary), the engine is held in its progress callback, with the lease, while
     the status is ≥ 3. The unit in hand is not interrupted.
   - **One 10-minute pause budget per batch (R43).** All the pauses of one call, over every
     unit, share ONE ten minutes of their own, counted apart from the cooling before the batch.
     Once it is spent the batch goes on without pausing, hot or not (logged as a warning). Ten
     minutes per unit would let a four-sound batch (40 units) pause for almost seven
     hours with every job queued behind it. The cost, accepted: on a phone that stays severe the
     batch runs hot after its ten minutes.
   - **Reuse never waits.** A job that needs nothing generated does not read the heat, take the
     lease or queue behind a batch that does.
   - **Shown like the other waits** (Waiting pill, card, notification), with its own reason:
     "Cooling down". It is shown before a batch and when a running batch pauses; the scene's bar
     then stays where the batch had brought it.
   - **2 threads instead of 4 beside any scene job that still has work to do (owner, 2026-12-01;
     replaces R41).** The owner's rule: "A scene is busy if there's still work to be done on it,
     and the work is queued." So another scene job counts as busy from the moment it is queued
     until it ends, done or failed: one that no job thread has picked up yet, one in its sound step
     (waiting for the generator or not), one making voices, one mixing. The batch's own job never
     counts. The generator asks once, as its batch starts, and keeps that count for the whole
     batch. With no other job queued or running it uses 4. As first built (R41) only a running job
     that was making voices or mixing, and not waiting, counted. On the phone every batch that
     started right after another scene's batch (3 of 3) took 4 threads, because that scene's status
     still read as its sound step, and the scene then made its voices beside it. The cost,
     accepted: while several scenes are queued, as in automatic generation, the batches run on 2
     threads; only a batch that starts with no other job queued or running gets 4.
3. **Genre rule unchanged.** The genre can still change after chunk 3: a test book went from Science
   Fiction to Fantasy at chunk 5. Sounds made earlier keep their flavour. Accepted.
