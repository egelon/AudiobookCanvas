# Task 03 — Chunker emits byte offsets

**Phase:** A · **Depends on:** 02 · **State:** Open

## Goal
Make chunking produce `(startByte, endByte)` spans over the immutable UTF-8
source instead of (only) copied substrings, such that concatenating the spans
reconstructs the source exactly and every boundary is on a character boundary.

## Context
`data/repository/TextFileRepository.java` currently splits text into
`maxChunkSize`-bounded chunks (`GetSanitisedChunks` / `processText`), returning
strings. It reads the upload as raw UTF-8 bytes already. We need the **byte
offset** of each chunk boundary in the canonical UTF-8 encoding.

## Scope
- Add a pure, unit-testable method that, given the full source `String` (or its
  UTF-8 bytes), returns an ordered `List<long[]>` of `[startByte, endByte)` spans:
  - Spans are **contiguous and non-overlapping**, cover `[0, totalBytes)` with no
    gaps, and each boundary lands between whole characters (never mid-multibyte).
  - Reuse the EXISTING chunk-size logic / dialogue-aware splitting; only change
    the *output* from strings to offset pairs. The simplest correct approach:
    compute each chunk string as today, then derive its byte length via
    `chunkString.getBytes(StandardCharsets.UTF_8).length` and accumulate a
    running byte cursor. Because UTF-8 encoding of concatenated strings equals
    concatenation of their encodings, cumulative lengths give exact boundaries.
- Do NOT change the DB insert here (that's task 04). Keep returning strings too
  if existing callers still need them, or return a small `{offsets, strings}`
  holder — minimal disruption, but the offsets are the new contract.

## RED (`app/src/test/java/.../ChunkOffsetsTest.java`, pure JUnit)
1. **Reconstruction:** for a fixture containing ASCII + Cyrillic + an emoji and
   several paragraphs, compute spans, then for each span slice the source UTF-8
   bytes `[start,end)` and decode; concatenation **equals** the original source
   byte-for-byte.
2. **Contiguity:** `spans[0].start == 0`, `spans[last].end == totalBytes`, and
   `spans[i].end == spans[i+1].start` for all i.
3. **Char-boundary safety:** decoding each span individually never throws / never
   produces the U+FFFD replacement char (i.e. no boundary split a multibyte seq).
Confirm RED.

## GREEN
Implement the offset accumulation against the existing chunking.

## REFACTOR
Factor the offset math into a static helper independent of `Context`/file IO so
it stays unit-testable.

## Gotcha
The existing chunker has TWO strategies keyed on whether `dialogueStartChar ==
dialogueEndChar` (e.g. English `“ ”` vs Bulgarian `—`). Test BOTH strategies if
your chunk-size logic differs between them; the offset accumulation must be
correct regardless of which path built the chunk strings.

## Done when
Unit tests green; compile gate green; index row → Closed; handoff log appended
(note which chunking path(s) you covered and any dead code you avoided —
`chunkFileData`/`sanitiseChunk` are dead; use `GetSanitisedChunks`/`processText`).
