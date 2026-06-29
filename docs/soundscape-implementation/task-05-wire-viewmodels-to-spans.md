# Task 05 — Wire ViewModels to spans

**Phase:** A · **Depends on:** 04 · **State:** Open

## Goal
Make the running app fetch block text via `readSpan` (offsets) instead of relying
on copied chunk strings, completing the source-of-truth cutover. After this,
`TextBlock.text` is no longer the source of truth (kept only as a cache/legacy).

## Scope
- **Import flow:** at the point a new project's text is chunked and blocks are
  inserted, call `BookSourceRepository.writeSource(...)` first, then insert blocks
  with offsets (task 04). Entry points: `TextChunkingViewModel` (chunk preview /
  `databaseRepository.insertTextBlocks`) and/or
  `ProcessTextFileViewModel.insertTextBlocks`. Trace the actual import path and
  wire it once.
- **Processing:** `ProcessTextFileViewModel.processChunk` currently uses
  `block.getText()` as the NER input and as `prev`. Change these to
  `bookSourceRepository.readSpan(block.start_offset, block.end_offset)` (and the
  previous block's span for `prev`). Behaviour must be identical to today for a
  freshly imported project.
- **Preview:** `TextChunkingViewModel` chunk preview reads spans for display.
- Trigger `backfillLegacyProject` (task 04) for projects opened without a
  `BookSource` so existing users keep working.

## RED
This is mostly integration glue, hard to unit-test headlessly. Make it testable:
- Extract any non-trivial decision (e.g. "does this project need back-fill?",
  "resolve prev-span for index i") into pure helper methods and unit-test those.
  Example `SpanResolverTest`: given blocks with offsets, `prevSpanFor(i)` returns
  `[blocks[i-1].start, blocks[i-1].end)` and `[0,0)`/empty for i==0.
- For the wiring itself, the gate is: compile green + a manual smoke note. Do NOT
  fake LiveData/OkHttp in a unit test.

## GREEN / REFACTOR
Implement wiring; remove now-dead reliance on `block.getText()` where replaced
(but keep the column). Keep the listener/`postValue` flow intact.

## Gotchas
- `ProcessTextFileViewModel` is nav-graph-scoped and resume-safe (it restarts
  from the first non-processed block). Reading spans must work on resume — i.e.
  the `BookSource` must already exist by the time processing starts (it is created
  at import / via back-fill).
- Keep `prev` semantics (previous chunk as read-only context) exactly as today.

## Done when
Helper unit tests green; compile gate green; **manually verify** (or clearly log
as needing device verification) that a fresh import → process still produces NER
output. Index row → Closed; handoff log appended (note every call site you
changed and the back-fill trigger).
