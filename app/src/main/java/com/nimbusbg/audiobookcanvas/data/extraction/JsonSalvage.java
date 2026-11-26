package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;

/**
 * Reply parsing for providers that do not enforce the whole schema (port of {@code salvage_object} in
 * {@code lab/common.py}). Pure, JVM-tested.
 */
public final class JsonSalvage
{
    private JsonSalvage() { }

    /** The reply as a JSON object: parsed whole, else salvaged, else null. */
    public static JsonObject parseObject(String text)
    {
        if (text == null) { return null; }
        String t = stripFence(text.trim());
        try
        {
            JsonElement e = JsonParser.parseString(t);
            if (e.isJsonObject()) { return e.getAsJsonObject(); }
        }
        catch (RuntimeException ignored)
        {
            // fall through to salvage
        }
        return salvage(t);
    }

    /** A ```json fenced reply (prompt-mode endpoints) without the fence. */
    static String stripFence(String t)
    {
        if (t.startsWith("```"))
        {
            int nl = t.indexOf('\n');
            int end = t.lastIndexOf("```");
            if (nl > 0 && end > nl) { return t.substring(nl + 1, end).trim(); }
        }
        return t;
    }

    /**
     * Repairs a JSON object cut off mid-way: cuts at the last comma (or closed container) at ANY depth after
     * which the text closes cleanly, closes the open brackets, and parses. Incomplete trailing members are
     * dropped. Null if nothing usable.
     */
    static JsonObject salvage(String text)
    {
        String t = text.trim();
        if (!t.startsWith("{")) { return null; }
        Deque<Character> stack = new ArrayDeque<>();
        boolean inStr = false, esc = false;
        List<int[]> cutAt = new ArrayList<>();
        List<String> closers = new ArrayList<>();
        for (int k = 0; k < t.length(); k++)
        {
            char ch = t.charAt(k);
            if (inStr)
            {
                if (esc) { esc = false; }
                else if (ch == '\\') { esc = true; }
                else if (ch == '"') { inStr = false; }
                continue;
            }
            if (ch == '"') { inStr = true; }
            else if (ch == '{' || ch == '[') { stack.push(ch == '{' ? '}' : ']'); }
            else if (ch == '}' || ch == ']')
            {
                if (!stack.isEmpty()) { stack.pop(); }
                cutAt.add(new int[]{k + 1});
                closers.add(close(stack));
            }
            else if (ch == ',')
            {
                cutAt.add(new int[]{k});
                closers.add(close(stack));
            }
        }
        for (int n = cutAt.size() - 1; n >= 0; n--)
        {
            try
            {
                JsonElement e = JsonParser.parseString(t.substring(0, cutAt.get(n)[0]) + closers.get(n));
                if (e.isJsonObject()) { return e.getAsJsonObject(); }
            }
            catch (RuntimeException ignored)
            {
                // try an earlier cut
            }
        }
        return null;
    }

    private static String close(Deque<Character> stack)
    {
        StringBuilder sb = new StringBuilder();
        Iterator<Character> it = stack.iterator();   // top of the stack first = innermost first
        while (it.hasNext()) { sb.append(it.next()); }
        return sb.toString();
    }
}
