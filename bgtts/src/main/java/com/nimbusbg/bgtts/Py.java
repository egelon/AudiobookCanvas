package com.nimbusbg.bgtts;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Python {@code re} / {@code str} semantics on Java, for the 1:1 port of the bgmtts2 frontend.
 *
 * <p>Patterns are written exactly as in the Python source and translated by {@link #re}: Python 3's
 * {@code \w \d \s \b} are Unicode-aware with definitions that differ from Java's (Python's {@code \w}
 * is letters, numbers and {@code _} only; Java's Unicode {@code \w} also takes combining marks such as
 * the stress accent U+0300, which would move every {@code \b}), so they are spelled out as explicit
 * classes. {@code UNIX_LINES} makes {@code .} and {@code $} treat only {@code \n} as a line end, as
 * Python does.</p>
 */
final class Py
{
    private static final String W_IN = "\\p{L}\\p{N}_";
    private static final String W = "[" + W_IN + "]";
    private static final String S_IN = "\\s\\p{Z}\\x1c-\\x1f\\x85";
    private static final String B = "(?:(?<=" + W + ")(?!" + W + ")|(?<!" + W + ")(?=" + W + "))";

    private Py()
    {
    }

    /** Compiles a Python pattern. */
    static Pattern re(String python)
    {
        return re(python, 0);
    }

    /** Compiles a Python pattern; {@code flags} may carry {@link Pattern#CASE_INSENSITIVE} / DOTALL. */
    static Pattern re(String python, int flags)
    {
        if ((flags & Pattern.CASE_INSENSITIVE) != 0)
        {
            flags |= Pattern.UNICODE_CASE;
        }
        return Pattern.compile(translate(python), flags | Pattern.UNIX_LINES);
    }

    static String translate(String p)
    {
        StringBuilder out = new StringBuilder(p.length() + 32);
        boolean inClass = false;
        for (int i = 0; i < p.length(); i++)
        {
            char c = p.charAt(i);
            if (c == '\\' && i + 1 < p.length())
            {
                char e = p.charAt(++i);
                switch (e)
                {
                    case 'w':
                        out.append(inClass ? W_IN : W);
                        break;
                    case 'W':
                        if (inClass)
                        {
                            throw new IllegalArgumentException("\\W inside a class: " + p);
                        }
                        out.append("[^").append(W_IN).append(']');
                        break;
                    case 'd':
                        out.append("\\p{Nd}");
                        break;
                    case 's':
                        out.append(inClass ? S_IN : "[" + S_IN + "]");
                        break;
                    case 'S':
                        if (inClass)
                        {
                            throw new IllegalArgumentException("\\S inside a class: " + p);
                        }
                        out.append("[^").append(S_IN).append(']');
                        break;
                    case 'b':
                        if (inClass)
                        {
                            throw new IllegalArgumentException("\\b inside a class: " + p);
                        }
                        out.append(B);
                        break;
                    default:
                        out.append('\\').append(e);
                }
                continue;
            }
            if (inClass)
            {
                if (c == ']')
                {
                    inClass = false;
                }
                else if (c == '[' || c == '&')
                {
                    out.append('\\');   // literal in Python, special in Java classes
                }
                out.append(c);
                continue;
            }
            if (c == '[')
            {
                inClass = true;
                out.append(c);
                if (i + 1 < p.length() && p.charAt(i + 1) == '^')
                {
                    out.append('^');
                    i++;
                }
                continue;
            }
            if (c == '(' && p.startsWith("(?P<", i))
            {
                int end = p.indexOf('>', i);
                out.append("(?<").append(p.substring(i + 4, end).replace("_", "")).append('>');
                i = end;
                continue;
            }
            if (c == '(' && p.startsWith("(?i)", i))
            {
                out.append("(?iu)");
                i += 3;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    /** {@code re.sub(pattern, fn, text)}. */
    static String sub(Pattern p, String text, Function<Matcher, String> fn)
    {
        Matcher m = p.matcher(text);
        StringBuilder sb = null;
        int last = 0;
        // Java's find() steps past an empty match the way Python's sub does for these patterns
        // (none of the frontend's patterns can match empty anyway).
        while (m.find())
        {
            if (sb == null)
            {
                sb = new StringBuilder(text.length() + 16);
            }
            sb.append(text, last, m.start()).append(fn.apply(m));
            last = m.end();
        }
        if (sb == null)
        {
            return text;
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }

    /** {@code re.sub(pattern, literal, text)} (no backreferences in the replacement). */
    static String sub(Pattern p, String text, String literal)
    {
        return sub(p, text, m -> literal);
    }

    /** {@code re.split(pattern, text)} WITH the capture groups kept (as Python does). */
    static List<String> splitKeep(Pattern p, String text)
    {
        List<String> out = new ArrayList<>();
        Matcher m = p.matcher(text);
        int last = 0;
        while (m.find())
        {
            if (m.end() == m.start() && m.start() == 0)
            {
                continue;
            }
            out.add(text.substring(last, m.start()));
            for (int g = 1; g <= m.groupCount(); g++)
            {
                out.add(m.group(g));
            }
            last = m.end();
        }
        out.add(text.substring(last));
        return out;
    }

    /** Python {@code str.isspace()} for one char. */
    static boolean isSpace(char c)
    {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085'
                || (c >= '\u001c' && c <= '\u001f');
    }

    /** Python {@code str.strip()}. */
    static String strip(String s)
    {
        int a = 0;
        int z = s.length();
        while (a < z && isSpace(s.charAt(a)))
        {
            a++;
        }
        while (z > a && isSpace(s.charAt(z - 1)))
        {
            z--;
        }
        return s.substring(a, z);
    }

    /** Python {@code str.rstrip()}. */
    static String rstrip(String s)
    {
        int z = s.length();
        while (z > 0 && isSpace(s.charAt(z - 1)))
        {
            z--;
        }
        return s.substring(0, z);
    }

    /** Python {@code str.strip(chars)}. */
    static String strip(String s, String chars)
    {
        int a = 0;
        int z = s.length();
        while (a < z && chars.indexOf(s.charAt(a)) >= 0)
        {
            a++;
        }
        while (z > a && chars.indexOf(s.charAt(z - 1)) >= 0)
        {
            z--;
        }
        return s.substring(a, z);
    }

    /** Python {@code ' '.join(s.split())}: whitespace runs to one space, trimmed. */
    static String collapse(String s)
    {
        StringBuilder sb = new StringBuilder(s.length());
        boolean pendingSpace = false;
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            if (isSpace(c))
            {
                pendingSpace = sb.length() > 0;
                continue;
            }
            if (pendingSpace)
            {
                sb.append(' ');
                pendingSpace = false;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** Python {@code str.isupper()}: at least one cased char and no lower-case one. */
    static boolean isUpper(String s)
    {
        boolean cased = false;
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            if (Character.isLowerCase(c) || Character.isTitleCase(c))
            {
                return false;
            }
            if (Character.isUpperCase(c))
            {
                cased = true;
            }
        }
        return cased;
    }

    /** Python {@code str.isalpha()} (non-empty, every char a letter). */
    static boolean isAlpha(String s)
    {
        if (s.isEmpty())
        {
            return false;
        }
        for (int i = 0; i < s.length(); i++)
        {
            if (!Character.isLetter(s.charAt(i)))
            {
                return false;
            }
        }
        return true;
    }

    /** {@code str.lower()}. */
    static String lower(String s)
    {
        return s.toLowerCase(java.util.Locale.ROOT);
    }

    /** {@code str.upper()}. */
    static String upper(String s)
    {
        return s.toUpperCase(java.util.Locale.ROOT);
    }

    /** {@code int(s)} for a run of decimal digits (any script, as Python accepts). */
    static long toInt(String s)
    {
        long v = 0;
        for (int i = 0; i < s.length(); i++)
        {
            int d = Character.digit(s.charAt(i), 10);
            if (d < 0)
            {
                throw new NumberFormatException(s);
            }
            v = v * 10 + d;
        }
        return v;
    }

    /** {@code s[a:b]} with Python's clamping (negative = from the end). */
    static String slice(String s, int a, int b)
    {
        int n = s.length();
        a = a < 0 ? Math.max(0, n + a) : Math.min(a, n);
        b = b < 0 ? Math.max(0, n + b) : Math.min(b, n);
        return a >= b ? "" : s.substring(a, b);
    }

    /** {@code s[-k:]}. */
    static String tail(String s, int k)
    {
        return s.length() <= k ? s : s.substring(s.length() - k);
    }
}
