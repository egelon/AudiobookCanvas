# Task 16 — Soundscape baking mixer + preferences

**Phase:** C · **Depends on:** 13, 14, 15 · **State:** Open

## Goal
Replace the hardcoded single-track background music with the layered soundscape:
for each block, mix the per-scene beds (placed at their time windows) + scheduled
one-shots under the stitched narration, at low volume. v1 is intentionally simple
(static low bed volume, placed one-shots) — crossfade & dynamic ducking are
logged follow-ups, not this task.

## Context — what exists today
- `viewmodels/CharacterLinesViewModel.java` ~line 375 calls
  `audioMixingRepository.addBackgroundMusic(pageWithAudio, mergedAudioFile,
  copyResourceToFile(R.raw.enchanted_duel,...), 20, listener)` — ONE looping
  track at 20%, then moves the file to the Music dir. **This is what we replace.**
- `AudioMixingRepository.addBackgroundMusic(out, page, bg, volume, listener)` uses
  the `android_audio_mixer` lib in PARALLEL mode with looping + per-input volume +
  `setStartTimeUs`. Reuse these primitives.

## Scope
- New `AudioMixingRepository.mixSoundscape(File pageAudio, File output,
  List<SoundscapeInput> inputs, listener)` where each `SoundscapeInput =
  {file, role, volume, startUs, endUs, looping, long[] oneShotTimesUs}`. For v1:
  - BED: add as a PARALLEL input at `volume`, `setStartTimeUs(startUs)`, looping;
    if the lib cannot end an input at `endUs`, pre-trim/loop-fill the bed to the
    window duration BEFORE adding (see risk below).
  - ONESHOT: for each time in `oneShotTimesUs`, add the sample as a PARALLEL input
    with `setStartTimeUs(t)`.
  - Mix under `pageAudio` (narration) at full volume.
- New ViewModel method (replacing `addBackgroundMusic`'s body): for the current
  block, load its `Scene`s overlapping the block (task 07 DAO), for each get its
  `SceneLayer`s (task 11) selected via `SoundscapeSelector` (task 13), compute the
  time window via `TimelineMapper` (task 15) and one-shot times via
  `OneShotScheduler` (task 14), build `SoundscapeInput`s, call `mixSoundscape`,
  then move the result to the Music dir as today. Gate on
  `SoundscapePreferences.isEnabled()`.
- `util/SoundscapePreferences.java` + entries in `res/xml/root_preferences.xml` +
  `strings.xml` (copy the `ChunkingPreferences` pattern): `soundscape_enabled`
  (default true), `bed_volume` (default 15), `oneshots_enabled` (default true),
  `oneshot_volume`.
- Remove the `R.raw.enchanted_duel` hardcoding (the bundled raws may stay in
  `res/raw` but are no longer the active path).

## RED
- `SoundscapePreferencesTest` (pure, like `ChunkingPreferences` tests): default
  values + parse + clamp (volumes 0–100).
- `SoundscapeInputBuilderTest` (pure): factor the "scenes + layers + timeline +
  scheduler → List<SoundscapeInput>" assembly into a pure function and test it
  (given fixture scenes/layers/timeline, produces inputs with correct
  start/endUs, volumes, and one-shot times). The actual `AudioMixer` call is glue
  (compile gate / manual device check).
Confirm RED.

## GREEN / REFACTOR
Implement; keep the input-assembly pure; the mixer call + file moves are thin.

## CONSISTENCY GOTCHA — line-span newline convention (from Task 15)
`TimelineMapper.buildTimeline` derives each line's byte range from line lengths
**without** the inter-line `\n` separator, while Task 10's persisted scene byte
spans **include** the `\n` bytes between lines. If you feed `timeWindowForSpan`
a scene span computed with one convention against a timeline built with the
other, boundary lines can be mis-mapped by ~1 byte/line. To stay correct:
- Build the `LineTimeline` from the SAME `lines` (`block text.split("\n")`) and
  `blockStartOffset` (`textBlock.start_offset`) that the block was rendered from,
  AND reconcile the newline convention — either include the `\n` byte in each
  line's span when building the timeline, or recompute line byte offsets directly
  from the chunk's source bytes. Pick one, unit-test a Cyrillic+multiline case,
  and LOG which convention you standardized on. Ambience windowing tolerates tiny
  drift, but make the choice deliberately rather than by accident.

## RISK / GOTCHA (log your findings)
`android_audio_mixer` (zeroonezero) is simple. It may NOT support per-input END
time, crossfade, or loop-to-fill. v1 strategy: pre-generate a per-scene bed WAV of
the exact window length (loop-and-concatenate the source bed to fill duration)
using existing stitching primitives, then place it with `setStartTimeUs`. If even
that is too hard for v1, fall back to ONE dominant-scene bed per block at low
volume + one-shots, and LOG crossfade/multi-scene-per-block + ducking as
follow-ups. Be honest in the handoff about what v1 actually does.

## Done when
Pure tests green; compile gate green; the hardcoded enchanted_duel path is gone;
index row → Closed; handoff log appended (document exactly what v1 mixes and the
mixer-capability limits you hit).
