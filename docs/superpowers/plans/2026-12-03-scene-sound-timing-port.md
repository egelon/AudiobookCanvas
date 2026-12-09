# Scene sound timing — port plan (2026-12-03)

Branch `feature/scene-sound-timing`. Lab results: `tools/llm_extraction/LEDGER.md` rows 53–66, contract in
`tools/llm_extraction/README.md` § Sound timing.

## Goal

Each scene plays ONE overall bed (the place) for the whole scene, up to two layered beds (weather, fire, a crowd,
a vehicle, machinery, bells) from the sentence that first describes them, and up to 6 one-shots at the sentences
that describe them. Characters' body/voice sounds are never effects; an un-anchored one-shot keeps a sparse random
placement. Language-generic: no word lists anywhere, decisions are the model's, rules use keys and positions.

## Decisions taken

- Bed cap 4 (place + 2 layers + mood) — DONE (`SoundscapeSelector.MAX_BEDS`, budget trim).
- One-shot cap 6 (owner, 2026-12-02): `MAX_ONESHOT_POOLS` 3 → 6; it also raises what is generated/bought per scene.
- Anchors are stored INSIDE `scene.sound_cues_json` as absolute UTF-8 byte spans (both ends of the sentence; the
  render picks the point), optional fields: an untimed cue (the OpenAI single call, a failed timing pass, an old
  book) behaves as today except for the sparse one-shot rate.
- Timing reaches the render on the cue → layer spec (`resolveLayers`), never by re-matching layers to cues by key
  (V-A fallback, repeated keys and tie-breaks break that). The `sceneLayer` row gets ONE nullable column for it,
  added by a written additive migration (no destructive wipe: the owner's phone holds bought ElevenLabs sounds).
- A failed timing pass leaves the chunk's cues untimed; it never fails the chunk.
- Provider options: cloud (Nemotron, Gemini) and on-device differ only by decode options (on-device adds the
  indoor-weather rule; `drop_undescribed` is chosen per provider after the re-check below).

## Stages

### A. Lab (before any Java; the Java chain must stay byte-identical to `chain.py`)
1. `chains/best9.json` = best8 + sound v11 + timing; `chain.py` runs timing after `assemble` on the assembled
   `scene_breakdown` and writes each cue's anchors as code-point spans of the chunk text (`at` for one-shots,
   `from`/`until` for layer beds). Timing failure → untimed cues.
2. Run best9 on Gemma (the on-device path end to end: its own scenes, sound and timing) over the gold chunks.
3. Gemini (`LAB_BACKEND=gemini`): the timing schema's unit-id enums may be relaxed and snapped like the sound
   schema's, which would remove the forced pointer. BLOCKED: needs a Gemini key for the lab.
4. Re-decide `drop_undescribed` per provider (redecode v10 vs v10d on `_g11`/`_n11`, no model calls).
5. The one-shot cap 6 in the lab: the sound prompt still says "3 is the maximum".
6. A continued scene (`continues_open`): the "described in the opening 2 units = whole scene" rule must not
   apply (the chunk's first unit is not the scene's opening).

### B. Persistence
- `LlmSceneAnalyzer.parseChunkScenes` converts the chunk code-point spans to absolute byte spans in the stored
  cue JSON. `carryForward` + `SceneRepository.persistScenes` currently REPLACE a continued scene's cues with the
  new chunk's (the earlier part's cues are lost, today too): merge on continuation — keep the stored scene's
  timed cues anchored before the new chunk, add the new chunk's.

### C. Selection
- `SoundscapeSelector.parseCues` reads the anchors; `resolveLayers` carries them on `SceneLayerSpec`; `layerRows`
  writes them to the new `sceneLayer` column. Check that `MAX_BEDS` can never drop the place bed (the overall bed
  rule = the lab's `overall_bed(setting_only)`). `MAX_ONESHOT_POOLS` = 6.

### D. Java chain (`data/extraction/`)
- Unit cutter port with a PERMANENT JVM golden test (units exported from Python for the labelled chunks,
  Bulgarian, CJK and Arabic strings; code points vs UTF-16 in the 40-character minimum and in offsets).
- Sound v11 option `layer_beds`; timing pass build/decode; `PASSES` = 7 and the step strings; a `ChainBudget`
  check for the timing request (estimate calibrated on English; Cyrillic tokenises heavier).
- `gen_java_prompts.py` regenerates `ChainPrompts`; `export_chain_golden.py` parity; then the phone replay.

### E. Render
- One-shot times: `TimelineMapper` bytes → µs, once per anchor; untimed one-shots at a sparse rate (≤ 1/min).
- A layered bed with a start/end inside the scene goes to `BedSegmentPlanner` as its own time window, so the
  existing envelope code fades it.
- Pause snapping (owner, 2026-12-03, from librosa's silence-split idea): 48–78 % of the lab's e2e9 one-shots sit
  at a sentence INSIDE a voiced line, where the byte interpolation is a guess. DONE: `PauseFinder` + `AnchorClock`
  snaps, tuned on 24 of the phone's Supertonic clips / 67 inner sentence ends with faster-whisper word times as
  ground truth (`tools/llm_extraction/pause_snap`): in the pause 36 % → 88 % (held-out halves 95 % / 85 %), worst
  2.69 s → 2.53 s; ordered alignment, not nearest-pause, which reached 4 s by taking a neighbour's pause. The Java
  port places all 67 within 10 ms of the Python. Not measured: other voice engines (Kitten and Soniox join pieces
  with 120 ms gaps, under the 0.25 s minimum), Bulgarian audio (none voiced on the phone yet). Not yet run on the
  phone: no book there has timed sounds. Onset alignment of the sound files was not taken up.

## Status (2026-12-03, end of the port session; nothing committed)

- **A1 done:** `chains/best9.json` (cloud, timing `v11`) and `best9_local.json` (on-device, timing `v11i`). Anchors
  are UTF-8 BYTE spans of the chunk text (not code points: the app stores bytes). End to end over the gold chunks
  (tag `e2e9`): Nemotron one-shot precision 0.67 / recall 0.40 (English), 0.68 / 0.42 (Bulgarian), bed starts
  0.91 / 0.96 right. Gemma's run: LEDGER row 67.
- **A2:** in LEDGER row 67. **A3 blocked** (Gemini key).
- **Owner (2026-12-03): every provider gets timing.** OpenAI: a second request per chunk after its single call
  (`CloudLlmRepository.addSoundTiming` → `ExtractionChain.addTiming`, `OpenAiChainClient`); OpenAI and Gemini
  get the timing schema with its enums relaxed and the reply snapped back (OpenAI strict mode: at most 1,000 enum
  values). Neither is measured in the lab yet. **A4 done:** cloud keeps a `not_described` bed (`v11`),
  on-device drops it (`v11i`). **A6 done:** `continued_anchor`.
- **A5 open:** pass 5 still says "3 is the maximum" one-shots; the timing pass can add text-anchored ones, so the
  app's cap of 6 is reachable, but pass 5's own wording needs a new lab variant and a re-score.
- **B, C, D, E done** (JVM-tested; full unit suite green). B: `cuesInBook` + `ContinuedSceneCues`
  (merge only when timed; untimed lists replace as before). C: also skips body keys, keeps the place bed under the
  cap, and limits to 1/min only a one-shot the pass looked at and could not place (written with an EMPTY `at`);
  a cue never asked (a failed timing pass) keeps its density. That narrowing of the owner's "un-anchored =
  sparse" decision is OPEN for the owner. D: the
  request parity is proven by a throwaway golden replay test (cloud + on-device, 70 calls each), to be deleted
  before commit. E: `AnchorClock` from the measured clips instead of `TimelineMapper`.
- **Phone replay: done** (LEDGER row 68). **Not yet done:** a listening check of a baked timed page.

## Open questions for the owner
- A Gemini key for the lab check (A3).
