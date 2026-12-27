package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text helpers of the multi-pass chain, ported 1:1 from the PC lab ({@code tools/llm_extraction/lab/}) so the
 * prompts the app sends are byte-identical to the ones the lab scored. Pure Java, no Android types.
 *
 * <p>Python semantics kept on purpose: {@link #dumps} writes JSON the way {@code json.dumps(x,
 * ensure_ascii=False)} does (", " and ": " separators), {@link #split} is {@code str.split()} (runs of any
 * whitespace), lengths count code points.</p>
 */
final class ChainText
{
    private ChainText() { }

    static final String NARRATOR = "Narrator";
    static final String UNKNOWN = "Unknown";

    // ---------------------------------------------------------------- Python-style JSON

    /** {@code json.dumps(x, ensure_ascii=False)}. Numbers keep the text they were parsed from. */
    static String dumps(JsonElement e)
    {
        StringBuilder sb = new StringBuilder();
        write(sb, e);
        return sb.toString();
    }

    private static void write(StringBuilder sb, JsonElement e)
    {
        if (e == null || e.isJsonNull())
        {
            sb.append("null");
        }
        else if (e.isJsonObject())
        {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, JsonElement> m : e.getAsJsonObject().entrySet())
            {
                if (!first) { sb.append(", "); }
                first = false;
                quote(sb, m.getKey());
                sb.append(": ");
                write(sb, m.getValue());
            }
            sb.append('}');
        }
        else if (e.isJsonArray())
        {
            sb.append('[');
            boolean first = true;
            for (JsonElement x : e.getAsJsonArray())
            {
                if (!first) { sb.append(", "); }
                first = false;
                write(sb, x);
            }
            sb.append(']');
        }
        else
        {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isBoolean()) { sb.append(p.getAsBoolean() ? "true" : "false"); }
            else if (p.isNumber()) { sb.append(num(p)); }
            else { quote(sb, p.getAsString()); }
        }
    }

    /** A number as Python prints it: the parsed text, else Python's repr of a Java int / double. */
    static String num(JsonPrimitive p)
    {
        Number n = p.getAsNumber();
        if (n instanceof Double || n instanceof Float)
        {
            double d = n.doubleValue();
            if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e16)
            {
                return ((long) d) + ".0";
            }
            return Double.toString(d);
        }
        return n.toString();
    }

    private static void quote(StringBuilder sb, String s)
    {
        sb.append('"');
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            switch (c)
            {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) { sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c)); }
                    else { sb.append(c); }
            }
        }
        sb.append('"');
    }

    /** {@code str(x)} of a JSON value used inside a prompt (a number keeps its text, a string is bare). */
    static String str(JsonElement e)
    {
        if (e == null || e.isJsonNull()) { return "None"; }
        if (e.isJsonPrimitive())
        {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isNumber()) { return num(p); }
            if (p.isBoolean()) { return p.getAsBoolean() ? "True" : "False"; }
            return p.getAsString();
        }
        return dumps(e);
    }

    // ---------------------------------------------------------------- schema + template helpers

    /** {@code obj(props)}: a strict object schema, every property required. */
    static JsonObject obj(JsonObject props)
    {
        JsonObject o = new JsonObject();
        o.addProperty("type", "object");
        o.add("properties", props);
        JsonArray req = new JsonArray();
        for (String k : props.keySet()) { req.add(k); }
        o.add("required", req);
        o.addProperty("additionalProperties", false);
        return o;
    }

    static JsonObject enumOf(Collection<?> values)
    {
        JsonArray a = new JsonArray();
        for (Object v : values)
        {
            if (v instanceof Number) { a.add((Number) v); } else { a.add(String.valueOf(v)); }
        }
        JsonObject o = new JsonObject();
        o.add("enum", a);
        return o;
    }

    static JsonObject type(String t)
    {
        JsonObject o = new JsonObject();
        o.addProperty("type", t);
        return o;
    }

    /** {@code fill(template, **kw)}: plain {name} replacement in the given order. */
    static String fill(String template, String... kv)
    {
        String out = template;
        for (int i = 0; i + 1 < kv.length; i += 2)
        {
            out = out.replace("{" + kv[i] + "}", kv[i + 1]);
        }
        return out;
    }

    /** {@code render_lines}: one segment per row, "L<k> (speech|narration)[ [label]]: text". */
    static String renderLines(List<ChainSegment> segs, List<String> labels)
    {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < segs.size(); k++)
        {
            ChainSegment s = segs.get(k);
            if (k > 0) { sb.append('\n'); }
            if (s.gapBefore) { sb.append('\n'); }
            sb.append('L').append(k).append(" (").append(s.speech ? "speech" : "narration").append(')');
            String lab = labels == null ? null : labels.get(k);
            if (lab != null && !lab.isEmpty()) { sb.append(" [").append(lab).append(']'); }
            sb.append(": ").append(s.text);
        }
        return sb.toString();
    }

    /** {@code cast_block}: "- [label = ]Canonical ([aliases: a, b; ]gender, age)" per person. */
    static String castBlock(List<JsonObject> cast, boolean withAliases, Map<String, String> labels)
    {
        StringBuilder sb = new StringBuilder();
        for (JsonObject m : cast)
        {
            String canonical = string(m, "canonical_name", "");
            List<String> al = new ArrayList<>();
            for (String a : strings(m, "aliases"))
            {
                if (!a.equals(canonical)) { al.add(a); }
            }
            String extra = withAliases && !al.isEmpty() ? "aliases: " + String.join(", ", al) + "; " : "";
            String desc = string(m, "description", "");
            if (!desc.isEmpty())
            {
                extra = rstrip(desc.trim(), '.') + "; " + extra;
            }
            if (sb.length() > 0) { sb.append('\n'); }
            sb.append("- ");
            if (labels != null) { sb.append(labels.get(canonical)).append(" = "); }
            sb.append(canonical).append(" (").append(extra).append(string(m, "gender", "unknown"))
              .append(", ").append(string(m, "age", "unknown")).append(')');
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- names (lab/passes2.py)

    private static final Set<String> TITLES = new HashSet<>(java.util.Arrays.asList(
            "the", "a", "an", "of", "prince", "princess", "king", "queen", "lord", "lady", "sir", "elder", "captain",
            "unnamed", "mr", "mrs", "miss", "madame", "master", "archmage", "high", "general", "commander", "dame"));
    private static final Pattern WORD = Pattern.compile("[a-z']+");

    /** {@code tokens(name)}: lower-case ASCII name words minus titles. */
    static Set<String> tokens(String name)
    {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = WORD.matcher(name.toLowerCase(Locale.ROOT).replace('’', '\'').replace('‘', '\''));
        while (m.find())
        {
            if (!TITLES.contains(m.group())) { out.add(m.group()); }
        }
        return out;
    }

    /** {@code names_match}: any form of A equals or token-subsumes a form of B ('Uther' ~ 'Sir Uther'). */
    static boolean namesMatch(List<String> aForms, List<String> bForms)
    {
        for (String a : aForms)
        {
            for (String b : bForms)
            {
                if (a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT))) { return true; }
                Set<String> ta = tokens(a), tb = tokens(b);
                if (!ta.isEmpty() && !tb.isEmpty() && (tb.containsAll(ta) || ta.containsAll(tb))) { return true; }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- Python string semantics

    private static final Pattern WS = Pattern.compile("[\\s\\p{Z}\\u0085\\u001c-\\u001f]+");

    /** {@code str.split()}: split on runs of whitespace, no empty parts. */
    static List<String> split(String s)
    {
        List<String> out = new ArrayList<>();
        for (String t : WS.split(s))
        {
            if (!t.isEmpty()) { out.add(t); }
        }
        return out;
    }

    /** {@code s[:1].isupper()}. */
    static boolean upperFirst(String s)
    {
        if (s == null || s.isEmpty()) { return false; }
        return Character.isUpperCase(s.codePointAt(0));
    }

    static int len(String s)
    {
        return s.codePointCount(0, s.length());
    }

    /** {@code text.count(sub)}: non-overlapping occurrences. */
    static int count(String text, String sub)
    {
        if (sub.isEmpty()) { return len(text) + 1; }
        int n = 0, at = 0;
        while ((at = text.indexOf(sub, at)) >= 0)
        {
            n++;
            at += sub.length();
        }
        return n;
    }

    /** {@code s.strip(chars)}. */
    static String strip(String s, String chars)
    {
        int a = 0, b = s.length();
        while (a < b && chars.indexOf(s.charAt(a)) >= 0) { a++; }
        while (b > a && chars.indexOf(s.charAt(b - 1)) >= 0) { b--; }
        return s.substring(a, b);
    }

    static String rstrip(String s, char c)
    {
        int b = s.length();
        while (b > 0 && s.charAt(b - 1) == c) { b--; }
        return s.substring(0, b);
    }

    static String lower(String s)
    {
        return s.toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- JSON access

    static String string(JsonObject o, String key, String dflt)
    {
        JsonElement e = o == null ? null : o.get(key);
        if (e == null || e.isJsonNull()) { return dflt; }
        return e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }

    static List<String> strings(JsonObject o, String key)
    {
        List<String> out = new ArrayList<>();
        JsonElement e = o == null ? null : o.get(key);
        if (e != null && e.isJsonArray())
        {
            for (JsonElement x : e.getAsJsonArray())
            {
                if (x != null && x.isJsonPrimitive()) { out.add(x.getAsString()); }
            }
        }
        return out;
    }

    static JsonArray array(Collection<String> values)
    {
        JsonArray a = new JsonArray();
        for (String v : values) { a.add(v); }
        return a;
    }

    /** {@code dict(m, key=value)}: a copy with one key set (kept in place when present). */
    static JsonObject with(JsonObject m, String key, JsonElement value)
    {
        JsonObject o = m.deepCopy();
        o.add(key, value);
        return o;
    }
}
