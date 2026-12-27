package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;

import com.nimbusbg.audiobookcanvas.data.listeners.FileOperationListener;
import com.nimbusbg.audiobookcanvas.data.listeners.FileSampleListener;
import com.nimbusbg.audiobookcanvas.util.ChunkingPreferences;
import com.nimbusbg.audiobookcanvas.util.ParagraphBreaks;
import com.nimbusbg.audiobookcanvas.util.SegmentCutter;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class TextFileRepository
{
    private volatile boolean isCancelled = false;
    ArrayList<String> textChunks;
    private int maxChunkSize;

    // Per-block token target. Set to 5,000 (well above the plan's ~800-1,200 attribution-
    // accuracy sweet spot) to favour fewer/larger blocks; NER max_completion_tokens is sized
    // accordingly in GptApiRepository so the larger line-by-line output isn't truncated.
    private static final int TOKEN_BUDGET = 5000;

    private static Encoding tokenEncoding;
    private static boolean tokenEncodingInitialised = false;

    private char dialogueStartChar, dialogueEndChar;

    private final Context appContext;

    public static final ExecutorService fileOperationExecutor = Executors.newFixedThreadPool(1);

    public TextFileRepository(Application application)
    {
        this.appContext = application.getApplicationContext();
        maxChunkSize = 2500;
    }
    
    public void setDialogueStartChar(char dialogueStartChar)
    {
        this.dialogueStartChar = dialogueStartChar;
    }
    
    public void setDialogueEndChar(char dialogueEndChar)
    {
        this.dialogueEndChar = dialogueEndChar;
    }
    
    public int getMaxChunkSize()
    {
        return maxChunkSize;
    }
    
    public void setMaxChunkSize(int maxChunkSize)
    {
        this.maxChunkSize = maxChunkSize;
    }
    
    /**
     * One run of the text as the chunker sees it: {@code text} is the cleaned run, which becomes
     * a line of a chunk. A narration run also keeps what it was read from ({@code source}, line
     * breaks intact), so a run larger than a whole chunk can be cut at its paragraphs. A speech
     * run is a known dialogue span and is never cut.
     */
    private static final class Segment
    {
        final String text;
        final String source;
        final boolean speech;
        /**
         * Where the run was read from in the book's text ({@code source} is then a substring of it), or
         * -1 for a piece of a dash-language paragraph, which holds no paragraph start except its own.
         */
        final int from;
        /** Only for {@code from == -1}: this run opens a paragraph. */
        final boolean opensParagraph;

        private Segment(String text, String source, boolean speech, int from, boolean opensParagraph)
        {
            this.text = text;
            this.source = source;
            this.speech = speech;
            this.from = from;
            this.opensParagraph = opensParagraph;
        }

        static Segment read(String text, String source, boolean speech, int from)
        {
            return new Segment(text, source, speech, from, false);
        }

        static Segment inParagraph(String text, boolean speech, boolean opensParagraph)
        {
            return new Segment(text, text, speech, -1, opensParagraph);
        }
    }

    // Function to process text and extract direct speech and narration
    public ArrayList<String> processText(String text, char dialogueStartChar, char dialogueEndChar)
    {
        ArrayList<String> segments = new ArrayList<>();
        for (Segment segment : segmentText(text, dialogueStartChar, dialogueEndChar, null))
        {
            segments.add(segment.text);
        }
        return segments;
    }

    /** @param paragraphs where the text's paragraphs start ({@link ParagraphBreaks#starts}), or null */
    private ArrayList<Segment> segmentText(String text, char dialogueStartChar, char dialogueEndChar, int[] paragraphs)
    {
        ArrayList<Segment> segments = new ArrayList<>();
        
        if(dialogueStartChar != dialogueEndChar)
        {
            //languages such as English, French, etc.
            // Build the regex using the provided start and end dialogue characters
            String speechRegex = Pattern.quote(String.valueOf(dialogueStartChar)) + "(.*?)" + Pattern.quote(String.valueOf(dialogueEndChar));
            Pattern speechPattern = Pattern.compile(speechRegex, Pattern.DOTALL);
            Matcher matcher = speechPattern.matcher(text);
            ArrayList<int[]> speeches = new ArrayList<>();
            while (matcher.find())
            {
                speeches.add(new int[]{matcher.start(), matcher.end()});
            }

            // The marks come from the book's LANGUAGE, not from its text. A text that holds
            // none of them may be typed with straight quotes; then those are its dialogue
            // marks. A text with at least one pair of the language's marks is never read this
            // way, so its segments stay exactly as they were.
            if (speeches.isEmpty())
            {
                speeches = straightQuoteSpeeches(text);
            }
            
            int lastIndex = 0;
            
            // Iterate through matches of direct speech
            for (int[] speech : speeches)
            {
                // Extract narration before direct speech
                if (speech[0] > lastIndex)
                {
                    String narrationSource = text.substring(lastIndex, speech[0]);
                    String narrationSegment = cleanText(narrationSource);
                    if (!narrationSegment.isEmpty())
                    {
                        segments.add(Segment.read(narrationSegment, narrationSource, false, lastIndex));
                    }
                }
                
                // Extract the direct speech
                String speechSource = text.substring(speech[0], speech[1]);
                String speechSegment = cleanText(speechSource);
                if (!speechSegment.isEmpty())
                {
                    segments.add(Segment.read(speechSegment, speechSource, true, speech[0]));
                }
                
                lastIndex = speech[1];
            }
            
            // Extract any narration after the last speech segment
            if (lastIndex < text.length())
            {
                String narrationSource = text.substring(lastIndex);
                String narrationSegment = cleanText(narrationSource);
                if (!narrationSegment.isEmpty())
                {
                    segments.add(Segment.read(narrationSegment, narrationSource, false, lastIndex));
                }
            }
        }
        else
        {
            //languages such as Bulgarian
            // Split the text into paragraphs based on newlines and excessive whitespace
            String[] lines = text.split("\\r?\\n\\s*");
            Matcher lineBreak = Pattern.compile("\\r?\\n\\s*").matcher(text);
            int lineStart = 0;
            
            for (String paragraph : lines)
            {
                boolean opensParagraph = opensParagraph(paragraph, lineStart, paragraphs);
                lineStart = lineBreak.find() ? lineBreak.end() : text.length();
                // Clean leading spaces, tabs, or other artifacts
                paragraph = cleanText(paragraph);
                
                // Check if the paragraph contains the dialogue marker at the start (which means it's speech)
                //we use dialogueStartChar as the dialogue and narration marker
                String dialogueMarker = String.valueOf(dialogueStartChar);
                if (paragraph.startsWith(dialogueMarker))
                {
                    processSpeechAndNarration(paragraph, dialogueMarker, segments, opensParagraph);
                }
                else
                {
                    // If it doesn't start with the dialogue marker, it's narration
                    String narrationSegment = cleanText(paragraph);
                    segments.add(Segment.inParagraph(narrationSegment, false, opensParagraph));
                }
            }
        }
        
        return segments;
    }
    
    /** True when the line read at {@code start} opens one of the {@code paragraphs}. */
    private static boolean opensParagraph(String line, int start, int[] paragraphs)
    {
        if (paragraphs == null) { return false; }
        int first = 0;
        while (first < line.length() && ParagraphBreaks.isSpace(line.charAt(first))) { first++; }
        return first < line.length() && Arrays.binarySearch(paragraphs, start + first) >= 0;
    }

    /**
     * The speeches of a text typed with straight quotes, as {@code [start, end)} spans, marks
     * included. A straight mark opens and closes with the same character, so it is read by its
     * place: a mark that STARTS a word opens a speech (the start of the text, whitespace, an
     * opening bracket or a dash before it, no whitespace after it), and once a speech is open
     * the next mark that ENDS a word (no whitespace before it) closes it, exactly as a curly
     * opening mark is paired with the next closing one. Line breaks are whitespace like any
     * other, so a hard-wrapped speech is still one span. Outside a speech, a mark that does not
     * start a word (6" by 4") is ordinary text, so a stray mark cannot turn the rest of the book
     * into speech, as it would if the marks were simply counted off in pairs.
     */
    private static ArrayList<int[]> straightQuoteSpeeches(String text)
    {
        ArrayList<int[]> speeches = new ArrayList<>();
        int open = -1;
        int length = text.length();
        for (int i = text.indexOf('"'); i >= 0; i = text.indexOf('"', i + 1))
        {
            boolean spaceBefore = i == 0 || isSpace(text.charAt(i - 1));
            if (open < 0)
            {
                boolean spaceAfter = i + 1 >= length || isSpace(text.charAt(i + 1));
                if ((spaceBefore || "([{—–-".indexOf(text.charAt(i - 1)) >= 0) && !spaceAfter)
                {
                    open = i;
                }
            }
            else if (!spaceBefore)
            {
                speeches.add(new int[]{open, i + 1});
                open = -1;
            }
        }
        return speeches;
    }

    private static boolean isSpace(char c)
    {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    // Function to process speech and narration within a paragraph
    private void processSpeechAndNarration(String paragraph, String dialogueMarker, ArrayList<Segment> segments,
                                           boolean opensParagraph)
    {
        // Pattern to find any occurrences of the dialogue marker (e.g., an em dash)
        String markerRegex = Pattern.quote(dialogueMarker);
        Pattern markerPattern = Pattern.compile(markerRegex);
        Matcher matcher = markerPattern.matcher(paragraph);
        
        int lastIndex = 0;
        boolean isSpeech = false;
        int before = segments.size();   // only the paragraph's first run opens it
        
        // Iterate through each occurrence of the dialogue marker
        while (matcher.find())
        {
            // Include everything between the last marker and the current marker in the correct segment
            String segment = paragraph.substring(lastIndex, matcher.start()).trim();
            if (!segment.isEmpty())
            {
                if (isSpeech)
                {
                    // Add the marker to speech segment
                    segments.add(Segment.inParagraph(dialogueMarker + " " + segment, true,
                            opensParagraph && segments.size() == before));
                }
                else
                {
                    // Add the narration segment without the marker
                    segments.add(Segment.inParagraph(segment, false, opensParagraph && segments.size() == before));
                }
            }
            isSpeech = !isSpeech;  // Switch between speech and narration
            lastIndex = matcher.end();
        }
        
        // Process the last segment after the final marker
        if (lastIndex < paragraph.length())
        {
            String lastSegment = paragraph.substring(lastIndex).trim();
            if (!lastSegment.isEmpty())
            {
                if (isSpeech)
                {
                    segments.add(Segment.inParagraph(dialogueMarker + " " + lastSegment, true,
                            opensParagraph && segments.size() == before));  // Speech with marker
                }
                else
                {
                    segments.add(Segment.inParagraph(lastSegment, false,
                            opensParagraph && segments.size() == before));  // Narration without marker
                }
            }
        }
    }
    
    // Function to clean text from unwanted OCR artifacts such as extra spaces, tabs, etc.
    private String cleanText(String text)
    {
        // Replace multiple spaces or tabs with a single space
        return text.replaceAll("\\s+", " ").trim();
    }
    
    
    
    
    
    private String getTextStartSample(String fileContents, int sampleLength)
    {
        if (fileContents.length() <= sampleLength)
        {
            return fileContents;
        }
        return fileContents.substring(0, sampleLength);
    }

    public void getTextStartSample(String fileContents, FileSampleListener listener)
    {
        fileOperationExecutor.execute(() -> {
            listener.OnSampleLoaded(getTextStartSample(fileContents, maxChunkSize));
        });
    }


    private ArrayList<String> chunkFileData(String fileData) {
        ArrayList<String> textChunks = new ArrayList<>();
        StringBuilder currentChunk = new StringBuilder();  // Holds the current chunk being built
        boolean inDialogue = false;  // Track whether we're inside a direct speech segment
        boolean dialogueBoundaryIsSame = dialogueStartChar == dialogueEndChar;  // Check if start and end markers are the same
        int lastSentenceBoundary = -1;  // Track the last sentence boundary in narration
        
        for (int i = 0; i < fileData.length(); i++) {
            char currentChar = fileData.charAt(i);
            
            if(currentChar == dialogueEndChar)
            {
                inDialogue = true;
            }
            
            if (inDialogue) {
                // We are inside a direct speech segment
                currentChunk.append(currentChar);
                
                // Check for the end of the dialogue segment
                if (currentChar == dialogueEndChar || (dialogueBoundaryIsSame && currentChar == '\n')) {
                    inDialogue = false;  // Exit dialogue segment
                }
                
                // If this chunk exceeds maxChunkSize, move the entire dialogue to the next chunk
                if (currentChunk.length() > maxChunkSize) {
                    moveToNextChunk(textChunks, currentChunk);
                }
            } else {
                // We are inside a narration segment
                currentChunk.append(currentChar);
                
                // Track sentence boundaries (e.g., ".", "!", "?")
                if (".!?".indexOf(currentChar) >= 0) {
                    lastSentenceBoundary = currentChunk.length();
                }
                
                // Check for the start of a dialogue segment
                if (currentChar == dialogueStartChar) {
                    // If we are about to enter a dialogue segment, we check the chunk size
                    if (currentChunk.length() > maxChunkSize) {
                        // If the current chunk exceeds the max size, split it at the last sentence boundary
                        if (lastSentenceBoundary > 0) {
                            textChunks.add(currentChunk.substring(0, lastSentenceBoundary).trim());
                            currentChunk.delete(0, lastSentenceBoundary);  // Remove the text that was added to the chunk
                        }
                    }
                    
                    // Now start the new dialogue segment
                    inDialogue = true;
                    currentChunk.append(currentChar);  // Add the dialogueStartChar if not already added
                }
                
                // If the chunk exceeds maxChunkSize and we are in narration, split at the last sentence boundary
                if (currentChunk.length() > maxChunkSize && lastSentenceBoundary > 0) {
                    textChunks.add(currentChunk.substring(0, lastSentenceBoundary).trim());
                    currentChunk.delete(0, lastSentenceBoundary);  // Remove the text that was added to the chunk
                    lastSentenceBoundary = -1;  // Reset the sentence boundary
                }
            }
        }
        
        // Add any remaining text in the buffer to the chunks
        if (currentChunk.length() > 0) {
            textChunks.add(currentChunk.toString().trim());
        }
        
        return textChunks;
    }
    
    private void moveToNextChunk(ArrayList<String> textChunks, StringBuilder currentChunk) {
        // Move the entire content of currentChunk to the next chunk
        String chunk = currentChunk.toString().trim();
        textChunks.add(sanitiseChunk(chunk));  // Add the entire dialogue as a separate chunk
        currentChunk.setLength(0);  // Clear the current chunk
    }
    
    public String sanitiseChunk(String chunk) {
        StringBuilder sanitisedChunk = new StringBuilder();
        boolean insideDialogue = false; // To track if we are inside a dialogue segment
        boolean enteredDialogue = false;
        boolean insideDialogueParagraph = false;
        for (int i = 0; i < chunk.length(); i++)
        {
            char currentChar = chunk.charAt(i);
            
    
            //We are entering a dialogue segment
            if (currentChar == dialogueStartChar && !insideDialogue)
            {
                // Check if the em dash is preceded by a new line (i.e., the start of dialogue)
                if (i > 1 && (chunk.charAt(i - 1) == '\n'))
                {
                    insideDialogue = true;
                    enteredDialogue = true;
                    insideDialogueParagraph = true;
                }
            }
    
            if (insideDialogue)
            {
                //we are inside a dialogue segment
                sanitisedChunk.append(currentChar);
    
                if (dialogueStartChar == dialogueEndChar)
                {
                    //DialogueStartChar and DialogueEndChar are the same (for certain languages, such as Bulgarian). This marks the end of this dialogue segment.
                    if(currentChar == '\n')
                    {
                        insideDialogue = false;
                    }
                    if (currentChar == dialogueEndChar)
                    {
                        if(enteredDialogue)
                        {
                            //DialogueStartChar and DialogueEndChar are the same, we are seeing one of them, and we just entered dialogue
                            enteredDialogue = false;
                        }
                        else
                        {
                            // We are exiting a dialogue segment
                            sanitisedChunk.append("\n");
                            insideDialogue = false;
                        }
                    }
                }
            }
            else
            {
                //We are inside a narration
                sanitisedChunk.append(currentChar);
        
                //And we've hit a sentence boundary (".", "!", "?")
                if (currentChar == '.' || currentChar == '!' || currentChar == '?' || currentChar == '…')
                {
                    // Check if the next character is a newline. If so, avoid adding an extra newline.
                    if (i + 2 < chunk.length() && chunk.charAt(i + 1) != '\r' && chunk.charAt(i + 2) != '\n')
                    {
                        sanitisedChunk.append("\n");
                    }
                }
            }
        }

        // Remove leading whitespace from each line and remove empty lines
        String[] lines = sanitisedChunk.toString().split("\n");
        for (int i = 0; i < lines.length; i++)
        {
            lines[i] = lines[i].stripLeading();
        }
    
        return Arrays.stream(lines)
                .filter(line -> !line.isEmpty())
                .collect(Collectors.joining("\n"));
    }
    
    
    
    private String sanitiseFileContents(String input)
    {
        // Replace each special character sequence or character with a space
        String output = input.replace("\r\n", " ");
        output = output.replace("\n", " ");
        output = output.replace("\r", " ");
        output = output.replace("\t", " ");
    
        // Replace a period followed by a non-space character with a period, a space, and the character
        output = output.replaceAll("(\\.)(\\S)", "$1 $2");
        
        return output;
    }
 
    
    
    private static synchronized Encoding getTokenEncoding()
    {
        if (!tokenEncodingInitialised)
        {
            tokenEncodingInitialised = true;
            try
            {
                EncodingRegistry registry = Encodings.newDefaultEncodingRegistry();
                tokenEncoding = registry.getEncoding(EncodingType.CL100K_BASE);
            }
            catch (Throwable t)
            {
                // JTokkit could not be resolved/initialised -> fall back to char estimate.
                tokenEncoding = null;
            }
        }
        return tokenEncoding;
    }

    private int countTokens(String text)
    {
        if (text == null || text.isEmpty())
        {
            return 0;
        }
        Encoding enc = getTokenEncoding();
        if (enc != null)
        {
            try
            {
                return enc.countTokens(text);
            }
            catch (Throwable t)
            {
                // fall through to estimate
            }
        }
        // FALLBACK (JTokkit unavailable): approximate ~4 characters per token.
        return (int) Math.ceil(text.length() / 4.0);
    }

    /**
     * Builds the chunks of a text: its speech and narration runs become lines ("\n"-joined),
     * and lines are collected into a chunk until the next one would pass the token budget.
     *
     * <p>No chunk is larger than the budget, with one exception: a line that is larger by
     * itself and cannot be cut. A narration run larger than the budget IS cut (by
     * {@link SegmentCutter}: at its paragraphs, then at sentence ends, then at whitespace), so a
     * book with no dialogue marks at all does not become one chunk. A speech run (a known dialogue
     * span) and a single word are never cut.</p>
     *
     * <p>Runs that all fit the budget are collected exactly as they always were, so such a text
     * gives the chunks it always gave (unless its runs themselves are new: a text with none of
     * its language's marks, read with straight quotes). That matters because the canonical
     * source file is the concatenation of these strings, and every stored byte offset is
     * derived from them.</p>
     *
     * <p>The text's paragraph breaks are not in these strings (a run's paragraphs are joined, and a
     * line does not say whether it opens one). They are reported beside them.</p>
     *
     * @param paragraphStarts gets one entry per chunk: where its paragraphs start, as offsets in the
     *                        chunk's string ({@link ParagraphBreaks#encode}); null entries when the
     *                        text's layout does not show its paragraphs. May be null (not wanted).
     */
    ArrayList<String> buildChunks(String text, int tokenBudget, List<String> paragraphStarts)
    {
        ArrayList<String> chunks = new ArrayList<>();
        int[] paragraphs = paragraphStarts == null ? null : ParagraphBreaks.starts(text);
        ArrayList<Integer> chunkParagraphs = new ArrayList<>();
        StringBuilder stringBuilder = new StringBuilder();
        int currentTokens = 0;
        for (Segment segment : segmentText(text, dialogueStartChar, dialogueEndChar, paragraphs))
        {
            ArrayList<String> lines = new ArrayList<>();
            ArrayList<List<Integer>> lineParagraphs = new ArrayList<>();   // per line: starts in the line
            int segmentTokens = countTokens(segment.text);
            if (segmentTokens > tokenBudget && !segment.speech)
            {
                int at = 0;   // the pieces joined are the source, so this is where the next one starts
                for (String piece : SegmentCutter.cut(segment.source, tokenBudget, t -> countTokens(cleanText(t))))
                {
                    String line = cleanText(piece);
                    if (!line.isEmpty())
                    {
                        lineParagraphs.add(paragraphsOf(segment, piece, at, line, lines.isEmpty(), paragraphs));
                        lines.add(line);
                    }
                    at += piece.length();
                }
            }
            else
            {
                lineParagraphs.add(paragraphsOf(segment, segment.source, 0, segment.text, true, paragraphs));
                lines.add(segment.text);
            }

            for (int k = 0; k < lines.size(); k++)
            {
                String s = lines.get(k);
                int lineTokens = lines.size() == 1 ? segmentTokens : countTokens(s);
                // Flush the accumulated chunk BEFORE adding s when it would overflow the budget,
                // but only if the chunk already has content (never produce an empty chunk).
                if (currentTokens > 0 && currentTokens + lineTokens > tokenBudget)
                {
                    chunks.add(stringBuilder.toString());
                    report(paragraphs, chunkParagraphs, paragraphStarts);
                    stringBuilder.setLength(0);
                    currentTokens = 0;
                }
                // Always append the current line s (an old else branch dropped it at every
                // boundary).
                if (stringBuilder.length() > 0)
                {
                    stringBuilder.append("\n");
                }
                for (int p : lineParagraphs.get(k))
                {
                    chunkParagraphs.add(stringBuilder.length() + p);
                }
                stringBuilder.append(s);
                currentTokens += lineTokens;
            }
        }
        if (stringBuilder.length() > 0)
        {
            chunks.add(stringBuilder.toString());
            report(paragraphs, chunkParagraphs, paragraphStarts);
        }
        return chunks;
    }

    /** Hands over one finished chunk's paragraph starts (null when they are not known) and empties the list. */
    private static void report(int[] paragraphs, List<Integer> chunkParagraphs, List<String> paragraphStarts)
    {
        if (paragraphStarts == null) { return; }
        int[] starts = new int[chunkParagraphs.size()];
        for (int i = 0; i < starts.length; i++) { starts[i] = chunkParagraphs.get(i); }
        paragraphStarts.add(paragraphs == null ? null : ParagraphBreaks.encode(starts));
        chunkParagraphs.clear();
    }

    /**
     * Where paragraphs start inside {@code line}, the cleaned form of {@code piece} (the part of the run's
     * source at {@code at}). The paragraphs of the piece are cleaned one by one: joined by single spaces they
     * are the line, so each one's place in it is the length of what came before.
     */
    private List<Integer> paragraphsOf(Segment segment, String piece, int at, String line, boolean firstLine,
                                       int[] paragraphs)
    {
        List<Integer> out = new ArrayList<>();
        if (paragraphs == null) { return out; }
        if (segment.from < 0)
        {
            if (segment.opensParagraph && firstLine) { out.add(0); }
            return out;
        }
        int from = segment.from + at, to = from + piece.length();
        int length = 0, done = from;
        for (int k = ParagraphBreaks.before(paragraphs, from); k < paragraphs.length && paragraphs[k] < to; k++)
        {
            String before = cleanText(piece.substring(done - from, paragraphs[k] - from));
            if (!before.isEmpty()) { length += (length > 0 ? 1 : 0) + before.length(); }
            out.add(length > 0 ? length + 1 : 0);
            done = paragraphs[k];
        }
        String rest = cleanText(piece.substring(done - from));
        if (!rest.isEmpty()) { length += (length > 0 ? 1 : 0) + rest.length(); }
        // Not the line (a stray control character at a break): better no starts than wrong ones.
        return length == line.length() ? out : new ArrayList<>();
    }

    public void GetSanitisedChunks(String fileContents, FileOperationListener listener)
    {
        fileOperationExecutor.execute(() -> {
            listener.OnFileLoaded(fileContents);

            // Read the user-configured per-block token budget once at the start of chunk building.
            int tokenBudget = ChunkingPreferences.getChunkSizeTokens(appContext);

            ArrayList<String> paragraphStarts = new ArrayList<>();
            textChunks = buildChunks(fileContents, tokenBudget, paragraphStarts);

            if (isCancelled)
            {
                listener.OnChunkingStopped();
            }
            else
            {
                listener.OnFileChunked(textChunks, paragraphStarts);
            }
            isCancelled = false;
        });
    }

    public char getDialogueStartChar()
    {
        return dialogueStartChar;
    }
    
    public char getDialogueEndChar()
    {
        return dialogueEndChar;
    }
    
    public void StopChunking()
    {
        isCancelled = true;
        //fileOperationExecutor.shutdown();
    }
}
