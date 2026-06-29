# Task 04 — writeSource + insert offsets + legacy back-fill

**Phase:** A · **Depends on:** 01, 02, 03 · **State:** Open

## Goal
Persist the immutable source file at import, store byte offsets on each
`TextBlock` insert, and back-fill existing (pre-v6) projects so they gain a
`BookSource` + offsets without data loss.

## DECISION — read first (resolved from Task 03's finding)
The existing chunker (`GetSanitisedChunks`/`processText`) **cleans** text
(collapses whitespace, trims, drops empties), so the cleaned chunks do NOT
concatenate back to the raw uploaded file. Therefore:

**The immutable `BookSource` file IS the concatenation of the emitted (cleaned)
chunk strings — NOT the raw upload.** Write `String.join("", chunks)` (the exact
chunk strings, in order, with no extra separators) as the source file, and derive
offsets with `ChunkOffsets.byteSpans(chunks)` (Task 03). This guarantees
`readSpan(block.start_offset, block.end_offset)` returns exactly that block's
chunk text — the same text NER/TTS consume. Do not try to preserve raw-upload
bytes; the pipeline's source of truth is the processed text.

For **back-fill**, the same rule applies: the reconstructed source is
`String.join("", blockTextsInIdOrder)` and offsets come from
`ChunkOffsets.byteSpans(blockTextsInIdOrder)` — byte-identical to those blocks'
stored `text`.

## Scope
- `BookSourceRepository` (from task 02): add instance methods on the
  executor/listener pattern (handoff §1):
  - `writeSource(int projectId, String fullText, FileOperationListener/InsertedItemListener)`:
    write `fullText` as UTF-8 to an internal-storage file (one per project; use a
    deterministic name e.g. `book_<projectId>.txt` under the app files dir),
    compute `byte_length`, insert a `BookSource` row (via `BookSourceDao`), return
    the id/path. The file is written ONCE and never mutated.
  - `readSpan(int bookSourceId, long start, long end)` instance wrapper that
    resolves the path via `BookSourceDao.getByProjectId`/by id then calls the
    static `readSpan` from task 02.
- `AudiobookRepository.insertTextBlocks(...)`: extend so each inserted `TextBlock`
  carries its `start_offset`/`end_offset` (from task 03's spans). Keep deriving
  the audio path `<projID>_textBlock_<i>.mp3` exactly as today.
- **Legacy back-fill** `backfillLegacyProject(int projectId, listener)`: if a
  project has `TextBlock`s but no `BookSource`, reconstruct the source by
  concatenating existing `TextBlock.text` in ascending id order, `writeSource`
  it, and set each block's offsets from the cumulative byte lengths (same math as
  task 03). Must be **byte-identical** to the original concatenation.

## RED
Pure-JVM where possible:
1. `BackfillOffsetsTest` (pure): given an ordered list of block texts, the
   computed offsets + the written-file bytes reconstruct each block's text
   exactly (reuse task 03's helper). Cover Cyrillic.
2. `writeSource` round-trip: write a temp file via the static core and read spans
   back (can be exercised with the static helpers without `Context`).
DB-touching parts (`BookSourceDao` insert, `getByProjectId`) are
instrumented-only — write a smoke instrumented test if cheap, else log as
deferred and rely on the compile gate.

## GREEN / REFACTOR
Implement; keep file IO and offset math in pure helpers; the repository instance
methods are thin wrappers resolving paths/DAOs.

## Gotchas
- Do not mutate the source file after creation (immutability is the invariant the
  whole offset index relies on).
- `databaseWriteExecutor` is an 8-thread pool — do not assume write ordering;
  back-fill must be self-consistent within its own transaction/sequence.

## Done when
Pure tests green; compile gate green; index row → Closed; handoff log appended
(record the file naming/location you chose and the back-fill trigger point).
