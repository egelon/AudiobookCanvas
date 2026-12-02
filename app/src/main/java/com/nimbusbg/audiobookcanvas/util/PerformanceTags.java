package com.nimbusbg.audiobookcanvas.util;

import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates and renders the performance markup the NER pass may attach to a line: one leading
 * mood (held separately), inline {@code <event>} tags and {@code (((emphasis)))} spans. Pure
 * (no Android types) — JVM-tested.
 *
 * <p>The markup is only ever trusted if, once the tags are stripped, it is the line's exact
 * text (whitespace-normalised): the model may decorate a line but never rewrite it.</p>
 */
public final class PerformanceTags
{
    public static final List<String> MOODS = Collections.unmodifiableList(Arrays.asList(
            "angry", "contemplative", "excited", "joyful", "mundane",
            "nervous", "sad", "stern", "surprised", "tender"));

    public static final List<String> EVENTS = Collections.unmodifiableList(Arrays.asList(
            "pause", "sigh", "gasp", "laugh", "giggle", "sob", "scoff", "growl", "um", "gulp"));

    private static final String EVENT_ALT = "pause|sigh|gasp|laugh|giggle|sob|scoff|growl|um|gulp";

    /** Whitespace in the Unicode sense (NBSP, thin space, ...). */
    private static final String SP = "[\\s\\p{Z}]";
    /** Punctuation / closers an inline tag may sit directly in front of. */
    private static final String PUNCT = "[.,;:!?…\"”’»)\\]]";

    /** A tag together with the whitespace before it; group 1 = body. */
    private static final Pattern TAG_WITH_LEAD = Pattern.compile(SP + "*<([^<>]*)>");
    private static final Pattern PUNCT_AT_START = Pattern.compile("^" + PUNCT);
    private static final Pattern TRAILING_PUNCT = Pattern.compile(PUNCT + "+$");
    private static final Pattern EMPHASIS =
            Pattern.compile("\\(\\(\\((.*?)\\)\\)\\)", Pattern.DOTALL);
    private static final Pattern EMPHASIS_DELIM = Pattern.compile("\\(\\(\\(|\\)\\)\\)");
    /** Cues in order: group 1 = event name; otherwise an emphasis open or close delimiter. */
    private static final Pattern CUE =
            Pattern.compile("<(" + EVENT_ALT + ")>|\\(\\(\\(|\\)\\)\\)");
    private static final Pattern WS = Pattern.compile(SP + "+");


    /** Value in the tables below for a mood or event the engine has no tag for. */
    private static final String NONE = "";

    // Premium engines speak English tags, also inside Bulgarian text. Every MOODS / EVENTS entry
    // has a row (NONE = dropped on purpose), so a vocabulary addition fails PremiumTagsTest.
    static final Map<String, String> SONIOX_MOODS = table(
            "angry", "[angry]", "contemplative", "[calm]", "excited", "[excited]",
            "joyful", "[happy]", "mundane", NONE, "nervous", "[nervous]", "sad", "[sad]",
            "stern", "[stern]", "surprised", "[surprised]", "tender", "[warm]");
    static final Map<String, String> ELEVENLABS_MOODS = table(
            "angry", "[angry]", "contemplative", "[thoughtful]", "excited", "[excited]",
            "joyful", "[happy]", "mundane", NONE, "nervous", "[nervous]", "sad", "[sad]",
            "stern", "[stern]", "surprised", "[surprised]", "tender", "[warmly]");
    static final Map<String, String> SONIOX_EVENTS = table(
            "pause", "[pause]", "sigh", "[sighs]", "gasp", "[gasps]", "laugh", "[laughs]",
            "giggle", "[giggles]", "sob", "[sobs]", "scoff", NONE, "growl", NONE,
            "um", NONE, "gulp", NONE);
    static final Map<String, String> ELEVENLABS_EVENTS = table(
            "pause", "[short pause]", "sigh", "[sighs]", "gasp", "[gasps]", "laugh", "[laughs]",
            "giggle", "[giggles]", "sob", "[sobs]", "scoff", "[scoffs]", "growl", "[growls]",
            "um", NONE, "gulp", "[gulps]");

    private static Map<String, String> table(String... keyValues)
    {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2)
        {
            m.put(keyValues[i], keyValues[i + 1]);
        }
        return Collections.unmodifiableMap(m);
    }

    private PerformanceTags()
    {
    }

    /** The lower-cased mood if it is one of {@link #MOODS}, else null. */
    @Nullable
    public static String normalizeMood(@Nullable String mood)
    {
        if (mood == null)
        {
            return null;
        }
        String m = mood.trim().toLowerCase(Locale.ROOT);
        return MOODS.contains(m) ? m : null;
    }

    /** Removes known event tags and unwraps emphasis, leaving plain text. */
    public static String strip(String markup)
    {
        String s = replaceTags(markup, false);
        s = EMPHASIS.matcher(s).replaceAll("$1");
        return ws(s);
    }

    /**
     * Returns the cleaned markup (unknown tags removed, whitespace collapsed) iff it strips to
     * exactly {@code line} and its emphasis spans are balanced and un-nested; otherwise null.
     */
    @Nullable
    public static String sanitize(@Nullable String performance, String line)
    {
        if (performance == null || ws(performance).isEmpty())
        {
            return null;
        }
        String markup = ws(removeUnknownTags(performance));
        if (!ws(line).equals(strip(markup)) || !emphasisBalanced(markup))
        {
            return null;
        }
        return markup;
    }

    /** The text handed to Kitten: optional {@code [mood] } prefix + performance or plain text. */
    public static String kittenText(@Nullable String mood, @Nullable String performance,
                                    String spokenText, boolean translated)
    {
        String body = (performance != null && !translated) ? performance : spokenText;
        return mood != null ? "[" + mood + "] " + body : body;
    }

    /** The text handed to Soniox: optional mood tag + performance (events as tags) or plain text. */
    public static String sonioxText(@Nullable String mood, @Nullable String performance,
                                    String spokenText, boolean translated)
    {
        return premiumText(SONIOX_MOODS, SONIOX_EVENTS, mood, performance, spokenText, translated);
    }

    /**
     * The Soniox mood tag {@link #sonioxText} put in front of {@code text} ({@code "[calm]"}),
     * when the text starts with one followed by a space; else null. Only {@link #SONIOX_MOODS}
     * tags count: a leading event tag ({@code [sighs]}) is not a mood. Used to give every piece
     * of a split line its mood.
     */
    @Nullable
    public static String leadingSonioxMoodTag(@Nullable String text)
    {
        if (text == null)
        {
            return null;
        }
        for (String tag : SONIOX_MOODS.values())
        {
            if (!tag.isEmpty() && text.startsWith(tag + " "))
            {
                return tag;
            }
        }
        return null;
    }

    /** The text handed to ElevenLabs: optional mood tag + performance (events as tags) or plain text. */
    public static String elevenLabsText(@Nullable String mood, @Nullable String performance,
                                        String spokenText, boolean translated)
    {
        return premiumText(ELEVENLABS_MOODS, ELEVENLABS_EVENTS, mood, performance, spokenText,
                translated);
    }

    /**
     * Mood tag, a space, then the body. The body is the rendered performance markup, or
     * {@code spokenText} unchanged when there is none or the line is a translation (the markup
     * is in the source language). An unknown or null mood, or one with no tag, gives no prefix.
     */
    private static String premiumText(Map<String, String> moods, Map<String, String> events,
                                      @Nullable String mood, @Nullable String performance,
                                      String spokenText, boolean translated)
    {
        String body = (performance != null && !translated)
                ? renderInline(performance, events) : spokenText;
        String m = normalizeMood(mood);
        String tag = m == null ? null : moods.get(m);
        return (tag == null || tag.isEmpty()) ? body : tag + " " + body;
    }

    /**
     * The performance markup as plain text: each {@code <event>} becomes its tag in
     * {@code events} (a single space when the tag is empty), emphasis delimiters go, whitespace
     * is normalised. A tag is a word break, so a kept one is set off by single spaces and a
     * removed one leaves one; punctuation right after a tag takes no space before it.
     */
    private static String renderInline(String performance, Map<String, String> events)
    {
        String markup = removeUnknownTags(performance);
        Matcher m = CUE.matcher(markup);
        StringBuilder out = new StringBuilder();
        int pos = 0;
        while (m.find())
        {
            out.append(markup, pos, m.start());
            pos = m.end();
            if (m.group(1) == null)
            {
                continue; // an emphasis delimiter
            }
            String tag = events.get(m.group(1));
            boolean punctFollows = pos < markup.length()
                    && PUNCT_AT_START.matcher(markup.substring(pos, pos + 1)).find();
            if (tag != null && !tag.isEmpty())
            {
                // A tag is a word break: it stands alone between single spaces.
                out.append(' ').append(tag);
                if (!punctFollows)
                {
                    out.append(' ');
                }
            }
            else if (punctFollows)
            {
                int end = out.length();
                while (end > 0 && WS.matcher(out.substring(end - 1, end)).matches())
                {
                    end--;
                }
                out.setLength(end);
            }
            else
            {
                out.append(' '); // a dropped tag still breaks the words around it
            }
        }
        out.append(markup, pos, markup.length());
        return ws(out.toString());
    }

    /**
     * Voice-direction notes for OpenAI TTS: the emotion followed by one sentence per cue.
     * Null when there is nothing to say.
     */
    @Nullable
    public static String openAiInstructions(@Nullable String emotion, @Nullable String performance)
    {
        String markup = performance == null ? "" : removeUnknownTags(performance);
        Matcher m = CUE.matcher(markup);
        boolean hasCues = m.find();
        StringBuilder sb = new StringBuilder();
        String e = emotion == null ? "" : emotion.trim();
        if (!e.isEmpty())
        {
            sb.append(e);
            char last = e.charAt(e.length() - 1);
            // A bare emotion stays verbatim; the full stop only separates it from cue sentences.
            if (hasCues && last != '.' && last != '!' && last != '?')
            {
                sb.append('.');
            }
        }
        StringBuilder spoken = new StringBuilder();
        int emphasisFrom = -1;
        int pos = 0;
        while (hasCues)
        {
            spoken.append(markup, pos, m.start());
            pos = m.end();
            String sentence = null;
            if (m.group(1) != null)
            {
                sentence = eventSentence(m.group(1), ws(spoken.toString()));
            }
            else if (m.group().charAt(0) == '(')
            {
                emphasisFrom = spoken.length();
            }
            else if (emphasisFrom >= 0)
            {
                // Events inside the span are never appended to `spoken`, so the text is clean.
                String stressed = ws(spoken.substring(emphasisFrom));
                emphasisFrom = -1;
                if (!stressed.isEmpty())
                {
                    sentence = "Stress '" + stressed + "'.";
                }
            }
            if (sentence != null)
            {
                if (sb.length() > 0)
                {
                    sb.append(' ');
                }
                sb.append(sentence);
            }
            hasCues = m.find();
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String eventSentence(String ev, String before)
    {
        if (before.isEmpty())
        {
            return "um".equals(ev) ? "Start with a hesitation ('um')." : "Start with a " + ev + ".";
        }
        String[] words = before.split(" ");
        int from = Math.max(0, words.length - 3);
        String context = String.join(" ", Arrays.copyOfRange(words, from, words.length));
        context = TRAILING_PUNCT.matcher(context).replaceAll("");
        String word = "um".equals(ev) ? "Hesitate ('um')"
                : Character.toUpperCase(ev.charAt(0)) + ev.substring(1);
        return word + " after '" + context + "'.";
    }

    /** Drops every {@code <...>} tag that is not a known event. */
    private static String removeUnknownTags(String s)
    {
        return replaceTags(s, true);
    }

    /**
     * Removes the unknown ({@code unknown == true}) or the known-event tags, keeping the rest.
     * A removed tag takes its leading whitespace with it when punctuation follows, else it
     * becomes one space.
     */
    private static String replaceTags(String s, boolean unknown)
    {
        Matcher m = TAG_WITH_LEAD.matcher(s);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find())
        {
            out.append(s, last, m.start());
            last = m.end();
            if (EVENTS.contains(m.group(1)) == unknown)
            {
                out.append(m.group());
            }
            else
            {
                boolean punctNext = last < s.length()
                        && PUNCT_AT_START.matcher(s.substring(last, last + 1)).find();
                out.append(punctNext ? "" : " ");
            }
        }
        out.append(s, last, s.length());
        return out.toString();
    }

    private static boolean emphasisBalanced(String s)
    {
        boolean open = false;
        Matcher m = EMPHASIS_DELIM.matcher(s);
        while (m.find())
        {
            boolean isOpen = m.group().charAt(0) == '(';
            if (isOpen == open)
            {
                return false; // nested open, or close without open
            }
            open = isOpen;
        }
        return !open;
    }

    /** Collapses every Unicode whitespace run to one space and trims (Unicode-aware). */
    private static String ws(String s)
    {
        String r = WS.matcher(s).replaceAll(" ");
        int from = r.startsWith(" ") ? 1 : 0;
        int to = r.length() > from && r.endsWith(" ") ? r.length() - 1 : r.length();
        return r.substring(from, to);
    }
}
