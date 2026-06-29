# Task 02 — readSpan byte-range reader

**Phase:** A · **Depends on:** 01 · **State:** Open

## Goal
Read an arbitrary `[startByte, endByte)` slice of the immutable book file and
decode it as UTF-8, correctly handling multibyte characters. This is the
read-half of the source-of-truth store.

## Scope
- New `data/repository/BookSourceRepository.java` (listener/executor pattern like
  the other repositories — see handoff §1). For THIS task only implement the
  **synchronous, pure** core so it is unit-testable:
  - `static String readSpan(File file, long startByte, long endByte)` — open with
    `RandomAccessFile`/`FileChannel`, `seek(startByte)`, read
    `(endByte - startByte)` bytes into a buffer, decode with an explicit UTF-8
    `CharsetDecoder` / `new String(bytes, StandardCharsets.UTF_8)`.
  - Validate bounds (`0 <= start <= end <= file length`); throw
    `IllegalArgumentException` on violation.
- Keep it a plain static method (no `Context`) so it runs on the JVM unit test
  runner. A thin instance method wrapper that resolves the project's
  `BookSource.file_path` can be added later (task 04/05); not now.

## Critical correctness rule
Offsets are **byte** offsets. Slice on byte boundaries and decode the byte range
as a whole. NEVER `String.substring` a char index against a byte offset, and
NEVER decode a partial multibyte sequence. The span boundaries are guaranteed by
the chunker (task 03) to fall on character boundaries — your job is to decode the
exact bytes given.

## RED (`app/src/test/java/.../BookSourceRepositoryTest.java`, pure JUnit)
Write a temp file (`File.createTempFile`, write bytes with
`StandardCharsets.UTF_8`) containing mixed content, e.g.
`"Hello, Иван! 🔥 fin"` (ASCII + Cyrillic 2-byte + emoji 4-byte). Assert:
1. Full-file span (`0..len`) round-trips to the original string.
2. A span covering exactly the Cyrillic word (byte offsets you compute from
   `"…".getBytes(UTF_8)` lengths) returns exactly `"Иван"`.
3. A span covering the emoji returns exactly `"🔥"`.
4. `start>end`, negative start, and `end>length` each throw
   `IllegalArgumentException`.
Run — confirm RED (method/class missing).

## GREEN
Implement `readSpan` minimally to pass.

## REFACTOR
Extract bounds-check; ensure the file handle is closed (try-with-resources).

## Done when
Unit test green via the `testDebugUnitTest` command (handoff §2); compile gate
green; index row → Closed; handoff log appended (note the exact byte-length facts
you relied on for the fixture, so task 03 can reuse them).
