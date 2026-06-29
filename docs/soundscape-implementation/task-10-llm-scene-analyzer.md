# Task 10 — LlmSceneAnalyzer (BYO-key)

**Phase:** B · **Depends on:** 06, 08 · **State:** Open

## Goal
The richer analysis source: extend the per-chunk NER call to also return scenes,
parse them, map line ranges → byte offsets, and carry an "open scene" across chunk
boundaries so a scene spanning chunks becomes ONE `Scene`.

## Context
- NER runs per chunk in `ProcessTextFileViewModel.processChunk` via
  `GptApiRepository.getCompletion(...)` with the strict schema in
  `data/network/CharacterLinesResponseSchema.java` (a hardcoded JSON string).
  `gpt-5.4` is a reasoning model (uses `reasoning_effort` + `max_completion_tokens`).
- The chunk's lines are the input lines (one NER `characterLines` entry per line).

## Scope
1. **Schema extension** — add a top-level `scenes` array to the NER strict schema
   (new file `data/network/SceneAwareNerResponseSchema.java`, or extend the
   existing one behind a flag). Each scene object:
   `{start_line, end_line, valence(number), arousal(number), primary, secondary,
   description, participants(array of canonical names), continues_open(bool),
   open_at_end(bool)}`. Keep `strict:true`, `additionalProperties:false`, all
   required. Update the system prompt to instruct: emit scenes covering the chunk;
   `continues_open=true` ONLY on the first scene if it continues the carried-over
   open scene; `open_at_end=true` on the last scene if it continues past the
   chunk.
2. **Parse + map** — `data/analysis/LlmSceneAnalyzer.java`: parse the `scenes`
   array; map each `start_line/end_line` (0-based line indices within the chunk)
   to **byte offsets** using the chunk's line→byte table (cumulative UTF-8 byte
   lengths of the chunk's lines + the chunk's own `start_offset`). Emit
   `SceneDraft`s.
3. **Open-scene carry-forward** — maintain an `OpenScene` holder
   `{sceneId, startOffset, runningDescription, valence, arousal}`. If a chunk's
   first scene has `continues_open=true`, EXTEND the existing `Scene`
   (update its `end_offset`, optionally merge description / average V-A) instead
   of creating a new one; if the last scene has `open_at_end=true`, store it as
   the new `OpenScene` for the next chunk; otherwise close it.

## RED (pure JUnit — keep parsing/mapping/carry-forward pure)
1. `LineToByteOffsetTest`: given chunk `start_offset` + the chunk's line strings,
   `byteOffsetOfLine(i)` returns cumulative UTF-8 byte offset; covers Cyrillic.
2. `SceneParseTest`: a sample `scenes` JSON parses into drafts with correct
   offsets and V-A.
3. `CarryForwardTest`: feed chunk-1 (last scene `open_at_end=true`) then chunk-2
   (first scene `continues_open=true`) into the pure carry-forward function →
   yields ONE merged scene span `[chunk1.sceneStart, chunk2.firstSceneEnd]`, not
   two; and a non-continuing case yields two distinct scenes.
Confirm RED.

## GREEN / REFACTOR
Implement parsing/mapping/carry-forward as pure functions; the wiring into
`processChunk` + `SceneRepository.persistScenes` (task 08) is thin glue (compile
gate only). Reuse `MoodVocabulary` only for deriving atmosphere at persist time
(task 08 already does this) — the LLM supplies V-A.

## Gotchas
- Line indices are within-chunk; convert to ABSOLUTE byte offsets by adding the
  chunk's `start_offset`. Off-by-one on `end_line` (inclusive vs exclusive) is the
  likely bug — pin the convention in a test and the prompt.
- Persisting must go through `SceneRepository` (idempotent) so re-running a chunk
  doesn't duplicate; carry-forward must survive a chunk retry.

## Done when
Pure tests green; compile gate green; index row → Closed; handoff log appended
(document the inclusive/exclusive line convention + the carry-forward merge rule).
