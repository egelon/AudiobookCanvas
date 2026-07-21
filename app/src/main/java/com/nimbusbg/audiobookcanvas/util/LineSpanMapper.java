package com.nimbusbg.audiobookcanvas.util;

import java.util.List;

/**
 * Pure, deterministic mapper from NER-echoed lines back to absolute UTF-8 BYTE spans in the
 * BookSource file. Phase 2 of the scene-anchored domain model: the NER response echoes each
 * input line verbatim, and this helper anchors every echoed line to the byte range it occupies
 * within its block, so {@code CharacterLine.start_offset}/{@code end_offset} can be persisted
 * as absolute file offsets.
 *
 * <p>No I/O, no logging, no randomness — the same input always yields the same output.
 *
 * <h3>Algorithm</h3>
 * <p>A forward-only CHAR cursor walks {@code blockText} alongside its running UTF-8 BYTE
 * offset. The byte offset is advanced <em>incrementally</em> as the cursor moves (never by
 * re-encoding the whole prefix), so mapping all lines of a block is linear in the block's
 * length — not O(n&sup2;).
 *
 * <p>Per NER line, in order:
 * <ol>
 *   <li><b>Newline strip:</b> a single trailing {@code "\n"} is stripped from the needle (the
 *       model echoes lines with or without their terminator).</li>
 *   <li><b>Null/empty needle:</b> yields a zero-width span at the current cursor byte.</li>
 *   <li><b>Primary match:</b> {@code blockText.indexOf(needle, cursorChar)}. On a hit the span
 *       is {@code [byteOffsetOf(hit), byteOffsetOf(hit) + utf8Len(needle))} and the cursor
 *       advances past the match — duplicate identical lines therefore bind to successive
 *       occurrences in source order.</li>
 *   <li><b>Trim fallback:</b> on a miss, retry with {@code needle.trim()} (the model sometimes
 *       drops or adds surrounding whitespace). A trim hit advances the cursor like a primary
 *       hit.</li>
 *   <li><b>Best-effort fallback:</b> still missing (the model altered the line), the span is
 *       {@code [cursorByte, cursorByte + utf8Len(needle))} clamped to the block's byte length,
 *       and the cursor does NOT advance — so the next verbatim line can still match from the
 *       same position. Consequence: consecutive misses may produce OVERLAPPING best-effort
 *       spans. That is deliberate degradation (approximate anchors), not corruption — spans
 *       always stay inside the block.</li>
 * </ol>
 *
 * <p><b>Post-conditions:</b> the result is never {@code null}; {@code result.length ==
 * nerLines.size()}; every span {@code {start, end}} satisfies {@code blockStartOffset <= start
 * <= end <= blockStartOffset + utf8Len(blockText)}.
 *
 * <p><b>UTF-8 byte accounting</b> matches {@code String.getBytes(StandardCharsets.UTF_8)}:
 * 1 byte below U+0080, 2 below U+0800, 3 for the rest of the BMP, 4 per surrogate pair, and
 * 1 for an unpaired surrogate (Java's UTF-8 encoder replaces it with {@code '?'}).
 */
public final class LineSpanMapper {

    private LineSpanMapper() {
        // static utility — no instances
    }

    /**
     * Maps each NER-echoed line to its absolute UTF-8 byte span within the BookSource file.
     *
     * @param blockStartOffset absolute UTF-8 byte offset of {@code blockText}'s first byte in
     *                         the BookSource file
     * @param blockText        the exact source text of the block (null is treated as empty)
     * @param nerLines         the lines echoed by the model, in block order (null is treated
     *                         as empty; individual elements may be null)
     * @return one {@code {startByte, endByte}} pair per input line (half-open, absolute);
     *         never null; {@code result.length == nerLines.size()}
     */
    public static long[][] mapSpans(long blockStartOffset, String blockText, List<String> nerLines) {
        if (nerLines == null || nerLines.isEmpty()) {
            return new long[0][];
        }
        String text = (blockText == null) ? "" : blockText;
        long blockByteLen = utf8Length(text, 0, text.length());

        long[][] spans = new long[nerLines.size()][];
        int cursorChar = 0;   // forward-only char index into text
        long cursorByte = 0;  // UTF-8 byte offset of cursorChar within text (kept in lockstep)

        for (int i = 0; i < nerLines.size(); i++) {
            String needle = nerLines.get(i);
            // Rule 1: strip a single trailing "\n" (the model echoes with or without it).
            if (needle != null && needle.endsWith("\n")) {
                needle = needle.substring(0, needle.length() - 1);
            }
            // Rule 2: null/empty needle → zero-width span at the cursor.
            if (needle == null || needle.isEmpty()) {
                long at = blockStartOffset + cursorByte;
                spans[i] = new long[]{at, at};
                continue;
            }

            // Rule 3: primary verbatim match from the cursor.
            String matched = needle;
            int hit = text.indexOf(needle, cursorChar);
            if (hit < 0) {
                // Rule 4: trim fallback (only if trimming actually changes the needle).
                String trimmed = needle.trim();
                if (!trimmed.isEmpty() && !trimmed.equals(needle)) {
                    hit = text.indexOf(trimmed, cursorChar);
                    if (hit >= 0) {
                        matched = trimmed;
                    }
                }
            }

            if (hit >= 0) {
                // Advance the byte offset incrementally over the skipped chars, then over the
                // match itself — the cursor only ever moves forward, so total byte accounting
                // is linear in the block length.
                cursorByte += utf8Length(text, cursorChar, hit);
                long matchedBytes = utf8Length(text, hit, hit + matched.length());
                long start = blockStartOffset + cursorByte;
                spans[i] = new long[]{start, start + matchedBytes};
                cursorChar = hit + matched.length();
                cursorByte += matchedBytes;
            } else {
                // Rule 5: best-effort — anchor at the cursor, clamp to the block, do NOT
                // advance (consecutive misses may overlap; degradation, not corruption).
                long start = cursorByte;
                long end = Math.min(start + utf8Length(needle, 0, needle.length()), blockByteLen);
                spans[i] = new long[]{blockStartOffset + start, blockStartOffset + Math.max(start, end)};
            }
        }
        return spans;
    }

    /**
     * UTF-8 byte length of {@code s[from, to)}, matching
     * {@code String.getBytes(StandardCharsets.UTF_8)}: an unpaired surrogate (including a pair
     * split by the range boundary) counts as 1 byte — the {@code '?'} the encoder emits.
     */
    private static long utf8Length(CharSequence s, int from, int to) {
        long bytes = 0;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < to
                    && Character.isLowSurrogate(s.charAt(i + 1))) {
                bytes += 4; // supplementary code point (e.g. emoji)
                i++;
            } else if (Character.isSurrogate(c)) {
                bytes += 1; // unpaired surrogate → '?' replacement
            } else {
                bytes += 3; // rest of the BMP
            }
        }
        return bytes;
    }
}
