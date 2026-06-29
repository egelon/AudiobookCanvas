package com.nimbusbg.audiobookcanvas.data.repository;

import java.io.IOException;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Read-half of the immutable book source-of-truth store.
 *
 * <p>The full book is an immutable UTF-8 file; chunks and scenes reference it as
 * UTF-8 <em>byte</em> offsets (never character offsets — a Cyrillic char is 2
 * bytes, an emoji 4). {@link #readSpan(File, long, long)} slices the file on byte
 * boundaries and decodes the whole range as UTF-8. The span boundaries are
 * guaranteed by the chunker to fall on character boundaries; this method's job is
 * to decode the exact bytes given.
 *
 * <p>For now only the synchronous, pure static core exists so it is unit-testable
 * on the JVM. A thin instance wrapper resolving a project's
 * {@code BookSource.file_path} (and the listener/executor async surface) can be
 * added by a later task.
 */
public class BookSourceRepository
{
    /**
     * Read the {@code [startByte, endByte)} slice of {@code file} and decode it as
     * UTF-8.
     *
     * @param file      the immutable UTF-8 book file
     * @param startByte inclusive byte offset (>= 0)
     * @param endByte   exclusive byte offset (>= startByte, <= file length)
     * @return the decoded UTF-8 string for the byte range
     * @throws IllegalArgumentException if the bounds are invalid
     *                                  ({@code 0 <= start <= end <= length} is violated)
     * @throws IOException              if the file cannot be read
     */
    public static String readSpan(File file, long startByte, long endByte) throws IOException
    {
        long length = file.length();
        checkBounds(startByte, endByte, length);

        int count = (int) (endByte - startByte);
        byte[] buffer = new byte[count];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r"))
        {
            raf.seek(startByte);
            raf.readFully(buffer);
        }
        return new String(buffer, StandardCharsets.UTF_8);
    }

    private static void checkBounds(long startByte, long endByte, long length)
    {
        if (startByte < 0 || startByte > endByte || endByte > length)
        {
            throw new IllegalArgumentException(
                    "Invalid byte span [" + startByte + ", " + endByte
                            + ") for file length " + length);
        }
    }
}
