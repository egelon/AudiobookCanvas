package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.listeners.InsertedItemListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.BookSourceDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithTextBlocksDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.util.ChunkOffsets;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * The immutable book source-of-truth store.
 *
 * <p>The full book is an immutable UTF-8 file; chunks and scenes reference it as
 * UTF-8 <em>byte</em> offsets (never character offsets — a Cyrillic char is 2
 * bytes, an emoji 4). The static core ({@link #readSpan(File, long, long)},
 * {@link #writeSourceFile(File, String)}, {@link #concatSource(List)}) is pure
 * and unit-testable on the JVM; the instance methods are thin async wrappers
 * that resolve a project's file/DAO and run on
 * {@link AudiobookProjectDatabase#databaseWriteExecutor} per the repository
 * convention.
 *
 * <p><b>Source-of-truth decision (Task 04):</b> because the chunker CLEANS text
 * (collapses whitespace, trims, drops empties), the cleaned chunks do NOT
 * concatenate back to the raw upload. Therefore the canonical source file IS the
 * byte-exact concatenation of the emitted chunk strings — {@code concatSource(chunks)}
 * — and offsets are derived from {@link ChunkOffsets#byteSpans(List)} over those
 * same strings. This guarantees {@code readSpan(start, end)} returns exactly the
 * block text NER/TTS consume. The file is written ONCE and never mutated.
 */
public class BookSourceRepository
{
    private static final String SOURCE_FILE_PREFIX = "book_";
    private static final String SOURCE_FILE_SUFFIX = ".txt";
    private static final String ENCODING = "UTF-8";

    private BookSourceDao bookSourceDao;
    private ProjectWithTextBlocksDao projectWithTextBlocksDao;
    private File filesDir;

    /**
     * Async/DB constructor. Use this from ViewModels. The default (no-arg)
     * constructor is intentionally absent — the pure static core needs no state.
     */
    public BookSourceRepository(Application application)
    {
        AudiobookProjectDatabase database = AudiobookProjectDatabase.getInstance(application);
        bookSourceDao = database.bookSourceDao();
        projectWithTextBlocksDao = database.projectWithTextBlocksDao();
        filesDir = application.getApplicationContext().getFilesDir();
    }

    // ------------------------------------------------------------------
    // Pure static core (unit-testable — no Context, no Room)
    // ------------------------------------------------------------------

    /**
     * Read the {@code [startByte, endByte)} slice of {@code file} and decode it as
     * UTF-8.
     *
     * @param file      the immutable UTF-8 book file
     * @param startByte inclusive byte offset (>= 0)
     * @param endByte   exclusive byte offset (>= startByte, <= file length)
     * @return the decoded UTF-8 string for the byte range
     * @throws IllegalArgumentException if the span itself is invalid
     *                                  ({@code 0 <= start <= end} is violated): a caller bug
     * @throws IOException              if the file cannot be read: missing
     *                                  ({@link java.io.FileNotFoundException}), or shorter than
     *                                  the span (a damaged book copy). Both are failed reads, never
     *                                  {@code IllegalArgumentException}: callers that handle a
     *                                  failed read must not let a missing book copy kill the app
     */
    public static String readSpan(File file, long startByte, long endByte) throws IOException
    {
        if (startByte < 0 || startByte > endByte)
        {
            throw new IllegalArgumentException(
                    "Invalid byte span [" + startByte + ", " + endByte + ")");
        }
        if (!file.isFile())
        {
            throw new java.io.FileNotFoundException("book copy missing: " + file.getPath());
        }
        long length = file.length();
        if (endByte > length)
        {
            throw new IOException("book copy shorter than the span [" + startByte + ", " + endByte
                    + "): file length " + length);
        }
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

    /**
     * Concatenate the ordered parts (chunk/block strings) with NO separator into
     * the canonical source string. This is the exact byte content the source file
     * holds; {@link ChunkOffsets#byteSpans(List)} over the same {@code parts}
     * indexes it.
     */
    public static String concatSource(List<String> parts)
    {
        StringBuilder sb = new StringBuilder();
        for (String p : parts)
        {
            if (p != null)
            {
                sb.append(p);
            }
        }
        return sb.toString();
    }

    /**
     * Write {@code fullText} to {@code file} as UTF-8 bytes (no BOM), overwriting
     * any existing content. Returns the number of UTF-8 bytes written (the source's
     * {@code byte_length}). This is the ONLY place that creates the source file; it
     * must never be called again for the same file (immutability invariant).
     */
    public static long writeSourceFile(File file, String fullText) throws IOException
    {
        byte[] bytes = fullText.getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(file))
        {
            fos.write(bytes);
        }
        return bytes.length;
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

    // ------------------------------------------------------------------
    // Instance (async, DB/IO) surface — thin wrappers over the static core
    // ------------------------------------------------------------------

    /**
     * Deterministic per-project source file location: {@code book_<projectId>.txt}
     * under the app internal files dir.
     */
    public File sourceFileFor(int projectId)
    {
        return new File(filesDir, SOURCE_FILE_PREFIX + projectId + SOURCE_FILE_SUFFIX);
    }

    /**
     * Write {@code fullText} as the project's immutable UTF-8 source file and insert
     * the matching {@link BookSource} row. Runs on the DB write executor. Reports the
     * new {@code BookSource} id (or {@code -1} on failure) via {@code listener}.
     *
     * @param fullText typically {@code concatSource(chunks)} — the byte-exact
     *                 concatenation of the emitted chunk strings.
     */
    public void writeSource(int projectId, String fullText, InsertedItemListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            int newId = -1;
            try
            {
                File file = sourceFileFor(projectId);
                long byteLength = writeSourceFile(file, fullText);
                BookSource source = new BookSource(
                        projectId, file.getAbsolutePath(), byteLength, ENCODING, new Date());
                newId = (int) bookSourceDao.insert(source);
            }
            catch (IOException e)
            {
                newId = -1;
            }
            if (listener != null)
            {
                listener.onInsert(newId);
            }
        });
    }

    /**
     * Instance wrapper around {@link #readSpan(File, long, long)} that resolves the
     * project's source file via {@link BookSourceDao#getByProjectId(int)}. Synchronous;
     * call it off the main thread (e.g. on the DB executor).
     *
     * @throws IOException if no {@code BookSource} exists for the project or the read fails
     */
    public String readSpan(int projectId, long startByte, long endByte) throws IOException
    {
        BookSource source = bookSourceDao.getByProjectId(projectId);
        if (source == null)
        {
            throw new IOException("No BookSource for project " + projectId);
        }
        return readSpan(new File(source.getFilePath()), startByte, endByte);
    }

    /**
     * Legacy back-fill: if {@code projectId} has {@link TextBlock}s but no
     * {@link BookSource}, reconstruct the source by concatenating the existing block
     * {@code text} in ascending id order, write it as the immutable source file, and
     * set each block's {@code start_offset}/{@code end_offset} from the cumulative
     * UTF-8 byte lengths. The reconstruction is byte-identical to the original
     * concatenation, so {@code readSpan(block.start, block.end)} returns that block's
     * stored text exactly. No-op (reports the existing source id) if a source already
     * exists. Runs as a single sequence on the DB write executor.
     *
     * <p>Reports the resulting {@code BookSource} id (or {@code -1} on failure / no
     * blocks) via {@code listener}.
     */
    public void backfillLegacyProject(int projectId, InsertedItemListener listener)
    {
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            int resultId = -1;
            try
            {
                BookSource existing = bookSourceDao.getByProjectId(projectId);
                if (existing != null)
                {
                    resultId = existing.getId();
                }
                else
                {
                    List<TextBlock> blocks =
                            projectWithTextBlocksDao.getTextBlocksByProjectIdSync(projectId);
                    if (blocks != null && !blocks.isEmpty())
                    {
                        List<String> texts = new ArrayList<>(blocks.size());
                        for (TextBlock b : blocks)
                        {
                            texts.add(b.getText());
                        }

                        String source = concatSource(texts);
                        File file = sourceFileFor(projectId);
                        long byteLength = writeSourceFile(file, source);

                        BookSource row = new BookSource(
                                projectId, file.getAbsolutePath(), byteLength, ENCODING, new Date());
                        resultId = (int) bookSourceDao.insert(row);

                        List<long[]> spans = ChunkOffsets.byteSpans(texts);
                        for (int i = 0; i < blocks.size(); i++)
                        {
                            long[] span = spans.get(i);
                            projectWithTextBlocksDao.setTextBlockOffsets(
                                    blocks.get(i).getId(), span[0], span[1]);
                        }
                    }
                }
            }
            catch (IOException e)
            {
                resultId = -1;
            }
            if (listener != null)
            {
                listener.onInsert(resultId);
            }
        });
    }
}
