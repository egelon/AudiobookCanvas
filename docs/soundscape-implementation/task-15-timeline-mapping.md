# Task 15 — Timeline mapping (offsets → audio time window)

**Phase:** C · **Depends on:** none · **State:** Open

## Goal
Translate a scene's **byte-offset** span into a **time window** `[startUs, endUs]`
on the rendered page audio, using per-line audio durations. The mixer (task 16)
needs to know *when* in the stitched audio a scene is active.

## Background
- A block's page audio is the SEQUENTIAL concatenation of per-line clips
  (`AudioMixingRepository.stitchAudioFiles`). The play order + each clip's
  duration define a cumulative timeline: line 0 occupies `[0, d0)`, line 1
  `[d0, d0+d1)`, etc.
- Each line maps to a byte sub-range of the block (cumulative UTF-8 byte lengths
  of the block's lines, offset by the block's `start_offset`). A scene's offset
  span intersected with the block selects a contiguous set of lines → a time
  window.

## Scope
`data/analysis/TimelineMapper.java` (pure Java):
- `LineTimeline buildTimeline(long blockStartOffset, String[] lines, long[]
  lineDurationsUs)` — produces, per line, its `[byteStart,byteEnd)` (absolute) and
  `[timeStart,timeEnd)` (µs).
- `long[] timeWindowForSpan(LineTimeline t, long sceneStartByte, long
  sceneEndByte)` → `{startUs, endUs}` covering all lines that OVERLAP the scene's
  byte span, clamped to the block. Returns an empty/sentinel window if the scene
  doesn't overlap this block.

## RED (`app/src/test/java/.../TimelineMapperTest.java`, pure JUnit)
1. Build a timeline for 3 lines with known durations; assert each line's
   time/byte ranges are contiguous and cumulative.
2. A scene span covering exactly line 1's bytes → time window equals line 1's
   `[timeStart,timeEnd)`.
3. A scene span straddling lines 0–1 → window `[0, end-of-line-1]`.
4. A scene span fully outside the block → empty/sentinel window.
5. Multibyte safety: lines containing Cyrillic map bytes correctly (cumulative
   UTF-8 lengths, not char counts).
Confirm RED.

## GREEN / REFACTOR
Implement with cumulative arrays; keep it pure and total.

## Gotcha
Durations come from the actual rendered clips (mp3). In production the mixer
supplies them (e.g. via `MediaExtractor`/the audio_mixer lib). Keep
`buildTimeline` independent of how durations are obtained so it stays unit-
testable; obtaining durations is task 16's wiring.

## Done when
Unit tests green; compile gate green; index row → Closed; handoff log appended
(note the sentinel value chosen for "no overlap").
