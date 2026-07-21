package com.nimbusbg.audiobookcanvas.util;

import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

/**
 * Deterministic, pure repair pass that turns an arbitrary set of {@link Scene} spans into an
 * exact tiling of the book: contiguous, non-overlapping, gap-free coverage of
 * {@code [0, bookLength)} in UTF-8 byte offsets (half-open spans, {@code start} inclusive /
 * {@code end} exclusive).
 *
 * <p>Runs after scene persistence (Phase 1 of the scene-anchored domain model) so that every
 * byte of the book belongs to exactly one scene. No I/O, no logging, no randomness — the same
 * input always yields the same output. The passed {@code Scene} objects are mutated in place
 * (offsets only); the returned list is the repaired, ordered tiling.
 *
 * <h3>Repair rules (applied in this order)</h3>
 * <ol>
 *   <li><b>Degenerate input:</b> {@code bookLength <= 0} or a {@code null}/empty scene list
 *       returns an empty list — the caller owns the no-scenes case.</li>
 *   <li><b>Deterministic order:</b> scenes are sorted by {@code startOffset}, tie-broken by
 *       {@code endOffset}, then by {@code id}. The input list itself is never reordered
 *       (a copy is sorted).</li>
 *   <li><b>Clamping:</b> every span is clamped into {@code [0, bookLength]}; an inverted span
 *       ({@code end < start} after clamping) is normalized to a zero-width span at its start.</li>
 *   <li><b>Overlaps — the later scene wins its start boundary:</b> whenever a scene starts
 *       before the previous surviving scene has ended, the EARLIER scene's {@code endOffset} is
 *       truncated down to the later scene's {@code startOffset}. A scene whose width collapses
 *       to {@code <= 0} through this truncation is dropped, and the truncation cascades to the
 *       scene before it. Consequence for a strictly contained scene (inner ⊂ outer): the outer
 *       scene keeps only {@code [outer.start, inner.start)}; the outer scene's tail after the
 *       inner scene is <em>not</em> restored — the inner scene lingers (rule 5) until the next
 *       scene or the end of the book. A contained scene sharing the outer's start truncates the
 *       shorter (earlier-sorted) scene to zero width, which is then dropped.</li>
 *   <li><b>Gaps — a scene's mood lingers until the next scene starts:</b> the EARLIER scene's
 *       {@code endOffset} is extended forward to the next scene's {@code startOffset}. A leading
 *       gap extends the first scene's {@code startOffset} back to {@code 0}; a trailing gap
 *       extends the last scene's {@code endOffset} to {@code bookLength}.</li>
 *   <li><b>Zero-width removal:</b> any scene still of width {@code <= 0} after gap filling is
 *       dropped. (Gap filling runs first so an isolated zero-width scene is rescued by the space
 *       around it — e.g. a single zero-width scene stretches to the whole book.) Because the
 *       survivors of gap filling tile {@code [0, bookLength)} exactly and their widths sum to
 *       {@code bookLength > 0}, the result is never empty here and dropping a zero-width span
 *       cannot reintroduce a gap.</li>
 * </ol>
 *
 * <p><b>Post-condition</b> (for non-degenerate input): the returned list is ordered by
 * {@code startOffset}; the first scene starts at {@code 0}; the last scene ends at
 * {@code bookLength}; every adjacent pair satisfies {@code prev.end == next.start}; every scene
 * has width {@code > 0}. The pass is idempotent: repairing an already-valid tiling changes
 * nothing.
 */
public final class SceneTiler {

    /** Sort by startOffset, tie-break by endOffset, then by id — fully deterministic. */
    private static final Comparator<Scene> SPAN_ORDER = new Comparator<Scene>() {
        @Override
        public int compare(Scene a, Scene b) {
            int byStart = Long.compare(a.getStartOffset(), b.getStartOffset());
            if (byStart != 0) {
                return byStart;
            }
            int byEnd = Long.compare(a.getEndOffset(), b.getEndOffset());
            if (byEnd != 0) {
                return byEnd;
            }
            return Integer.compare(a.getId(), b.getId());
        }
    };

    private SceneTiler() {
        // static utility — no instances
    }

    /**
     * Repairs {@code scenes} into an exact tiling of {@code [0, bookLength)}.
     *
     * @param scenes     the detected scenes (may be null/empty; offsets may overlap, leave gaps,
     *                   lie outside the book, or be inverted). Offsets are mutated in place.
     * @param bookLength the book's UTF-8 byte length; the tiling target is {@code [0, bookLength)}
     * @return the repaired, ordered tiling — never null; empty only for degenerate input
     *         (rule 1)
     */
    public static List<Scene> repair(List<Scene> scenes, long bookLength) {
        // Rule 1: degenerate input — nothing to tile.
        if (scenes == null || scenes.isEmpty() || bookLength <= 0) {
            return new ArrayList<>();
        }

        // Rule 2: deterministic order, on a copy so the caller's list order is untouched.
        List<Scene> sorted = new ArrayList<>(scenes);
        Collections.sort(sorted, SPAN_ORDER);

        // Rule 3: clamp to [0, bookLength]; normalize inverted spans to zero width at start.
        // Clamping start is monotone, so the sorted-by-start order is preserved.
        for (Scene s : sorted) {
            long start = Math.max(0L, Math.min(s.getStartOffset(), bookLength));
            long end = Math.max(start, Math.min(s.getEndOffset(), bookLength));
            s.setStartOffset(start);
            s.setEndOffset(end);
        }

        // Rule 4: overlap sweep — the later scene wins its start boundary. Truncation cascades:
        // if truncating the previous survivor collapses it, drop it and truncate the one before.
        List<Scene> result = new ArrayList<>(sorted.size());
        for (Scene s : sorted) {
            while (!result.isEmpty()) {
                Scene prev = result.get(result.size() - 1);
                if (prev.getEndOffset() > s.getStartOffset()) {
                    prev.setEndOffset(s.getStartOffset());
                    if (prev.getEndOffset() - prev.getStartOffset() <= 0L) {
                        result.remove(result.size() - 1);
                        continue; // cascade: the scene before prev may also overlap s
                    }
                }
                break;
            }
            result.add(s);
        }

        // Rule 5: gap fill — earlier scene lingers forward; first snaps back to 0, last to
        // bookLength. After this pass the survivors tile [0, bookLength) exactly.
        result.get(0).setStartOffset(0L);
        for (int i = 0; i < result.size() - 1; i++) {
            Scene cur = result.get(i);
            Scene next = result.get(i + 1);
            if (cur.getEndOffset() < next.getStartOffset()) {
                cur.setEndOffset(next.getStartOffset());
            }
        }
        result.get(result.size() - 1).setEndOffset(bookLength);

        // Rule 6: drop spans still of zero width. Their neighbours already touch at the same
        // offset, so removal preserves the tiling; widths sum to bookLength > 0, so at least
        // one scene survives.
        Iterator<Scene> it = result.iterator();
        while (it.hasNext()) {
            Scene s = it.next();
            if (s.getEndOffset() - s.getStartOffset() <= 0L) {
                it.remove();
            }
        }

        return result;
    }
}
