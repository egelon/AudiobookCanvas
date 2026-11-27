package com.nimbusbg.audiobookcanvas.util;

/**
 * When AUTOMATIC scene audio may start in on-device sound-generation mode (pure, JVM-tested).
 *
 * <p>The book's genre flavours every generated sound, and a generated sound is reused for the
 * whole book. The genre takes the first few chunks to settle, so automatic scene audio waits
 * for them. A manual Generate never waits.
 */
public final class SoundGenPolicy
{
    /** The number of processed chunks after which the book's genre counts as settled. */
    public static final int SETTLE_CHUNKS = 3;

    private SoundGenPolicy()
    {
    }

    /**
     * @param lastProcessedChunkIndex the 0-based index of the last processed chunk, -1 for none
     * @param extractionFinished      true once every chunk is processed (a book shorter than
     *                                {@link #SETTLE_CHUNKS} chunks settles here)
     */
    public static boolean genreSettled(int lastProcessedChunkIndex, boolean extractionFinished)
    {
        return extractionFinished || lastProcessedChunkIndex >= SETTLE_CHUNKS - 1;
    }

    /**
     * Whether automatic scene audio must wait: only when the scene jobs would generate their
     * sounds on the phone ({@code useGeneration}) and the genre is not settled yet. The
     * pre-made packs never wait.
     */
    public static boolean defersAutomaticSounds(boolean useGeneration, int lastProcessedChunkIndex,
                                                boolean extractionFinished)
    {
        return useGeneration && !genreSettled(lastProcessedChunkIndex, extractionFinished);
    }
}
