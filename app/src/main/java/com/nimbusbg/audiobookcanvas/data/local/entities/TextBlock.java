package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Ignore;
import androidx.room.PrimaryKey;

import java.io.Serializable;

@Entity(tableName = "textBlock",
        foreignKeys = {
                @ForeignKey(entity = AudiobookProject.class,
                        parentColumns = "id",
                        childColumns = "project_id",
                        onDelete = ForeignKey.CASCADE)
        })
public class TextBlock  implements Serializable {
    @NonNull
    @ColumnInfo(name = "id")
    @PrimaryKey(autoGenerate = true)
    private int id;

    @NonNull
    @ColumnInfo(name = "project_id")
    private int projectId;

    @NonNull
    @ColumnInfo(name = "generated_audio_path")
    private String generatedAudioPath;

    @NonNull
    @ColumnInfo(name = "text")
    private String text;
    
    @NonNull
    @ColumnInfo(name="state")
    private BlockState state;

    @ColumnInfo(name = "start_offset", defaultValue = "0")
    private long startOffset;

    @ColumnInfo(name = "end_offset", defaultValue = "0")
    private long endOffset;

    // NULLABLE (v17): where the chunk's paragraphs start, as offsets in its text ("0,57,190",
    // util/ParagraphBreaks); null = not known (imported before v17, or a file that does not show it).
    // The text itself joins the paragraphs of a narration run and never changes for this.
    @ColumnInfo(name = "paragraph_starts")
    private String paragraphStarts;

    @Ignore
    private String[] textLines;

    public TextBlock(final int projectId, String generatedAudioPath, String text) {
        this.projectId = projectId;
        this.generatedAudioPath = generatedAudioPath;
        this.text = text;
        this.state = BlockState.NOT_REQUESTED;

        storeTextLines();
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getProjectId() {
        return projectId;
    }

    public void setProjectId(int projectId) {
        this.projectId = projectId;
    }

    public String getGeneratedAudioPath() {
        return generatedAudioPath;
    }

    public void setGeneratedAudioPath(String generatedAudioPath) {
        this.generatedAudioPath = generatedAudioPath;
    }

    public String getText() {
        return text;
    }
    
    private void storeTextLines()
    {
        if(!this.text.isEmpty())
        {
            this.textLines = this.text.split("\n");
        }
    }

    public void setText(String text)
    {
        this.text = text;
        storeTextLines();
    }
    
    public String getLineByIndex(int index)
    {
        if(this.textLines != null && index >= 0 && index < this.textLines.length)
        {
            return this.textLines[index];
        }
        return null;
    }
    
    public String getLineAudioPath(int index)
    {
        if(index >= 0 && index < this.textLines.length)
        {
            return lineAudioFileName(id, index);
        }
        else
        {
            return "textBlock_" + String.valueOf(id) + "_Line_-1.mp3";
        }
    }

    /**
     * The canonical per-line clip filename for (block, line index) — usable without a
     * loaded {@link TextBlock} instance (e.g. cache invalidation working from persisted
     * {@code CharacterLine} rows). {@link #getLineAudioPath(int)} delegates here so the
     * naming scheme stays in one place with {@link #parseLineAudioIndex}.
     */
    public static String lineAudioFileName(int blockId, int index)
    {
        return "textBlock_" + blockId + "_Line_" + index + ".mp3";
    }

    /**
     * True iff {@code fileName} is a canonical per-line clip of ANY block (used by cache
     * sweeps that don't know block ids, e.g. the voice-mode-flip purge). Rejects the
     * {@code _Line_-1} error filename like {@link #parseLineAudioIndex}.
     */
    public static boolean isLineAudioFileName(String fileName)
    {
        return fileName != null && fileName.matches("textBlock_\\d+_Line_\\d+\\.mp3");
    }

    /**
     * Reverse of {@link #getLineAudioPath(int)}: the line start index encoded in a per-line
     * clip filename of block {@code blockId}, or {@code -1} when {@code fileName} is not a
     * valid line clip of that block (different block, foreign naming, unparsable or negative
     * index — including the {@code _Line_-1} error filename the encoder emits). Keeps the
     * per-line naming scheme in ONE place, next to the encoder above.
     */
    public static int parseLineAudioIndex(int blockId, String fileName)
    {
        if (fileName == null)
        {
            return -1;
        }
        String prefix = "textBlock_" + blockId + "_Line_";
        int dot = fileName.lastIndexOf('.');
        if (!fileName.startsWith(prefix) || dot <= prefix.length())
        {
            return -1;
        }
        try
        {
            int index = Integer.parseInt(fileName.substring(prefix.length(), dot));
            return index < 0 ? -1 : index;
        }
        catch (NumberFormatException ex)
        {
            return -1;
        }
    }

    @NonNull
    public BlockState getState()
    {
        return state;
    }
    
    public void setState(BlockState state)
    {
        this.state = state;
    }

    public long getStartOffset()
    {
        return startOffset;
    }

    public void setStartOffset(long startOffset)
    {
        this.startOffset = startOffset;
    }

    public long getEndOffset()
    {
        return endOffset;
    }

    public void setEndOffset(long endOffset)
    {
        this.endOffset = endOffset;
    }

    /** Where the chunk's paragraphs start ({@code util/ParagraphBreaks.decode}); null when not known. */
    public String getParagraphStarts() {
        return paragraphStarts;
    }

    public void setParagraphStarts(String paragraphStarts) {
        this.paragraphStarts = paragraphStarts;
    }
}
