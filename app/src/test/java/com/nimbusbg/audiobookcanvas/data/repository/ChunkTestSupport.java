package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.preference.PreferenceManager;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.nimbusbg.audiobookcanvas.data.listeners.FileOperationListener;
import com.nimbusbg.audiobookcanvas.util.ChunkingPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared fixtures and helpers of the chunker tests. */
final class ChunkTestSupport
{
    static final char CURLY_OPEN = '“';
    static final char CURLY_CLOSE = '”';
    static final char DASH = '—';

    private static final Encoding ENCODING =
            Encodings.newDefaultEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    private ChunkTestSupport() { }

    static void setBudget(Application app, int tokens)
    {
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putInt(ChunkingPreferences.KEY_CHUNK_SIZE_TOKENS, tokens).commit();
    }

    /** Runs the app's chunker on {@code text} with the given dialogue marks. */
    static List<String> chunk(Application app, String text, char start, char end) throws Exception
    {
        return chunk(app, text, start, end, new ArrayList<>());
    }

    /** The same, with each chunk's paragraph starts ({@code ParagraphBreaks.encode}) put into {@code paragraphs}. */
    static List<String> chunk(Application app, String text, char start, char end, List<String> paragraphs)
            throws Exception
    {
        TextFileRepository repo = new TextFileRepository(app);
        repo.setDialogueStartChar(start);
        repo.setDialogueEndChar(end);
        AtomicReference<ArrayList<String>> chunks = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        repo.GetSanitisedChunks(text, new FileOperationListener()
        {
            @Override public void OnFileLoaded(String data) { }
            @Override public void OnFileChunked(ArrayList<String> c, ArrayList<String> starts)
            {
                paragraphs.addAll(starts);
                chunks.set(c);
                latch.countDown();
            }
            @Override public void OnChunkingStopped() { latch.countDown(); }
        });
        assertTrue("chunking finished", latch.await(60, TimeUnit.SECONDS));
        return chunks.get();
    }

    static int countTokens(String text)
    {
        return ENCODING.countTokens(text);
    }

    /** A chunk's size as the chunker counts it: the sum of its lines' token counts. */
    static int chunkTokens(String chunk)
    {
        int sum = 0;
        for (String line : chunk.split("\n"))
        {
            sum += countTokens(line);
        }
        return sum;
    }

    static List<Integer> tokensPerChunk(List<String> chunks)
    {
        List<Integer> out = new ArrayList<>();
        for (String c : chunks) { out.add(chunkTokens(c)); }
        return out;
    }

    static String withoutWhitespace(String text)
    {
        return text.replaceAll("\\s+", "");
    }

    // ---- fixtures -------------------------------------------------------------------------

    /** A story of {@code paragraphs} paragraphs, each with two quoted speeches. */
    static String story(int paragraphs, String open, String close, String paragraphBreak)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= paragraphs; i++)
        {
            sb.append("The traveller reached milestone ").append(i)
                    .append(" on the lantern road as the wind turned cold. ")
                    .append(open).append("We should rest here tonight,").append(close)
                    .append(" said Mira, counting ").append(i).append(" stars. ")
                    .append(open).append("No. The storm is coming.").append(close)
                    .append(" Tobin shook his head and walked on.")
                    .append(paragraphBreak);
        }
        return sb.toString();
    }

    /** A text of {@code paragraphs} paragraphs with no dialogue at all. */
    static String narrationOnly(int paragraphs, String paragraphBreak)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= paragraphs; i++)
        {
            sb.append("Milestone ").append(i)
                    .append(" stood crooked beside the lantern road. Nobody had cut the grass around")
                    .append(" it for years, and the paint had worn away. The traveller counted it and")
                    .append(" walked on.")
                    .append(paragraphBreak);
        }
        return sb.toString();
    }

    /** A Bulgarian story: a narration paragraph, a dash dialogue paragraph with a tag, narration. */
    static String bulgarianStory(int scenes, String lineBreak)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= scenes; i++)
        {
            sb.append("Пътникът стигна до камък номер ").append(i)
                    .append(" по пътя на фенерите, когато вятърът стана студен.").append(lineBreak)
                    .append("— Да спрем тук тази нощ — каза Мира. — Бурята идва.").append(lineBreak)
                    .append("Тобин поклати глава и продължи напред.").append(lineBreak);
        }
        return sb.toString();
    }

    /** A Bulgarian text with no dialogue. */
    static String bulgarianNarration(int sentences, String separator)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= sentences; i++)
        {
            sb.append("Камък номер ").append(i)
                    .append(" стоеше накриво край пътя на фенерите и никой не косеше тревата около него.")
                    .append(separator);
        }
        return sb.toString();
    }

    /** Re-wraps every paragraph (blank-line separated) to lines of at most {@code width} characters. */
    static String hardWrap(String text, int width)
    {
        StringBuilder out = new StringBuilder();
        for (String paragraph : text.split("\n\n"))
        {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.trim().split("\\s+"))
            {
                if (line.length() > 0 && line.length() + 1 + word.length() > width)
                {
                    out.append(line).append("\n");
                    line.setLength(0);
                }
                if (line.length() > 0) { line.append(' '); }
                line.append(word);
            }
            out.append(line).append("\n\n");
        }
        return out.toString();
    }

    // ---- the chunker as it was before the budget fix ----------------------------------------

    /**
     * A copy of {@code TextFileRepository}'s segmenter and chunk builder as they were before
     * oversized segments were cut (commit af1983b). The compatibility tests compare the app's
     * chunks with this copy byte for byte.
     */
    static final class Legacy
    {
        private Legacy() { }

        static List<String> chunks(String text, char start, char end, int tokenBudget)
        {
            List<String> chunks = new ArrayList<>();
            StringBuilder sb = new StringBuilder();
            int currentTokens = 0;
            for (String s : segments(text, start, end))
            {
                int segmentTokens = s.isEmpty() ? 0 : countTokens(s);
                if (currentTokens > 0 && currentTokens + segmentTokens > tokenBudget)
                {
                    chunks.add(sb.toString());
                    sb.setLength(0);
                    currentTokens = 0;
                }
                if (sb.length() > 0) { sb.append("\n"); }
                sb.append(s);
                currentTokens += segmentTokens;
            }
            if (sb.length() > 0) { chunks.add(sb.toString()); }
            return chunks;
        }

        static List<String> segments(String text, char dialogueStartChar, char dialogueEndChar)
        {
            List<String> segments = new ArrayList<>();
            if (dialogueStartChar != dialogueEndChar)
            {
                String speechRegex = Pattern.quote(String.valueOf(dialogueStartChar)) + "(.*?)"
                        + Pattern.quote(String.valueOf(dialogueEndChar));
                Matcher matcher = Pattern.compile(speechRegex, Pattern.DOTALL).matcher(text);
                int lastIndex = 0;
                while (matcher.find())
                {
                    if (matcher.start() > lastIndex)
                    {
                        String narration = clean(text.substring(lastIndex, matcher.start()));
                        if (!narration.isEmpty()) { segments.add(narration); }
                    }
                    String speech = clean(matcher.group());
                    if (!speech.isEmpty()) { segments.add(speech); }
                    lastIndex = matcher.end();
                }
                if (lastIndex < text.length())
                {
                    String narration = clean(text.substring(lastIndex));
                    if (!narration.isEmpty()) { segments.add(narration); }
                }
            }
            else
            {
                String marker = String.valueOf(dialogueStartChar);
                for (String paragraph : text.split("\\r?\\n\\s*"))
                {
                    paragraph = clean(paragraph);
                    if (paragraph.startsWith(marker))
                    {
                        speechAndNarration(paragraph, marker, segments);
                    }
                    else
                    {
                        segments.add(clean(paragraph));
                    }
                }
            }
            return segments;
        }

        private static void speechAndNarration(String paragraph, String marker, List<String> segments)
        {
            Matcher matcher = Pattern.compile(Pattern.quote(marker)).matcher(paragraph);
            int lastIndex = 0;
            boolean isSpeech = false;
            while (matcher.find())
            {
                String segment = paragraph.substring(lastIndex, matcher.start()).trim();
                if (!segment.isEmpty())
                {
                    segments.add(isSpeech ? marker + " " + segment : segment);
                }
                isSpeech = !isSpeech;
                lastIndex = matcher.end();
            }
            if (lastIndex < paragraph.length())
            {
                String last = paragraph.substring(lastIndex).trim();
                if (!last.isEmpty())
                {
                    segments.add(isSpeech ? marker + " " + last : last);
                }
            }
        }

        private static String clean(String text)
        {
            return text.replaceAll("\\s+", " ").trim();
        }
    }
}
