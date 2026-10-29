package com.nimbusbg.audiobookcanvas.util;

import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.relations.BlockStateSummary;

import java.util.ArrayList;
import java.util.List;

/**
 * A book's pipeline state on the shelf, derived from its chunks' persisted
 * {@link BlockState}s (the legacy {@code AudiobookProject.lastProcessedBlockId} /
 * {@code isCompleted} fields are never written by the current pipeline).
 *
 * <p>Pure: built from {@link BlockStateSummary} rows only, so the rules are
 * JVM-testable (see {@code ShelfStatusTest}).</p>
 */
public final class ShelfStatus
{
    public enum Kind
    {
        /** No chunks yet, or none processed and nothing in flight. */
        NOT_STARTED,
        /** Some chunks processed, the rest not requested; nothing running. */
        IN_PROGRESS,
        /** At least one chunk is waiting on the AI. */
        PROCESSING,
        /** At least one chunk failed (wins over everything else: it needs the user). */
        ERROR,
        /** Every chunk processed. */
        PROCESSED
    }

    /** One strip segment: a pipeline state and the share of the book's bytes it covers. */
    public static final class Segment
    {
        public final Kind kind;
        public final long byteLength;

        Segment(Kind kind, long byteLength)
        {
            this.kind = kind;
            this.byteLength = byteLength;
        }
    }

    public final Kind kind;
    public final int processed;
    public final int total;
    public final int failed;
    /** Processed → processing → failed → not yet requested, sized by source bytes. */
    public final List<Segment> segments;

    private ShelfStatus(Kind kind, int processed, int total, int failed, List<Segment> segments)
    {
        this.kind = kind;
        this.processed = processed;
        this.total = total;
        this.failed = failed;
        this.segments = segments;
    }

    /** Status for one project from its summary rows (rows of other projects are ignored). */
    public static ShelfStatus of(int projectId, List<BlockStateSummary> rows)
    {
        int processed = 0, waiting = 0, failed = 0, pending = 0;
        long processedBytes = 0, waitingBytes = 0, failedBytes = 0, pendingBytes = 0;
        if (rows != null)
        {
            for (BlockStateSummary row : rows)
            {
                if (row == null || row.projectId != projectId || row.state == null)
                {
                    continue;
                }
                long bytes = Math.max(0, row.byteLength);
                switch (row.state)
                {
                    case NOT_REVIEWED:
                    case REVIEWED:
                        processed += row.blockCount;
                        processedBytes += bytes;
                        break;
                    case WAITING_RESPONSE:
                        waiting += row.blockCount;
                        waitingBytes += bytes;
                        break;
                    case ERROR:
                        failed += row.blockCount;
                        failedBytes += bytes;
                        break;
                    case NOT_REQUESTED:
                    default:
                        pending += row.blockCount;
                        pendingBytes += bytes;
                        break;
                }
            }
        }
        int total = processed + waiting + failed + pending;

        Kind kind;
        if (total == 0)
        {
            kind = Kind.NOT_STARTED;
        }
        else if (failed > 0)
        {
            kind = Kind.ERROR;
        }
        else if (waiting > 0)
        {
            kind = Kind.PROCESSING;
        }
        else if (processed == total)
        {
            kind = Kind.PROCESSED;
        }
        else if (processed == 0)
        {
            kind = Kind.NOT_STARTED;
        }
        else
        {
            kind = Kind.IN_PROGRESS;
        }

        List<Segment> segments = new ArrayList<>();
        addSegment(segments, Kind.PROCESSED, processedBytes);
        addSegment(segments, Kind.PROCESSING, waitingBytes);
        addSegment(segments, Kind.ERROR, failedBytes);
        addSegment(segments, Kind.NOT_STARTED, pendingBytes);
        return new ShelfStatus(kind, processed, total, failed, segments);
    }

    private static void addSegment(List<Segment> segments, Kind kind, long bytes)
    {
        if (bytes > 0)
        {
            segments.add(new Segment(kind, bytes));
        }
    }
}
