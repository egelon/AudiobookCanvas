package com.nimbusbg.audiobookcanvas.util;

/**
 * Names a new project after its book file, so several imports do not sit on the shelf under the
 * same default name. This is the rule for ONE name field; {@link NewProjectAutoFill} applies it
 * to the project name and to the book title, each with its own default. Pure Java (JVM-tested).
 *
 * <p>Two rules:</p>
 * <ul>
 *   <li>{@link #nameFromFile}: the file's display name without its extension, trimmed; the
 *       default name when nothing is left.</li>
 *   <li>{@link #onFilePicked}: that name replaces the field only while the field holds a name
 *       the user did not type: nothing, the default, or the name an earlier pick filled in (so
 *       picking another file updates it). A name the user typed is never replaced.</li>
 * </ul>
 */
public final class ProjectNameAutoFill
{
    /** Longest ending that still counts as a file extension ("epub", "docx"). */
    private static final int MAX_EXTENSION_LENGTH = 5;

    private final String defaultName;
    /** The name the last pick put into the field, or null while no pick has filled it. */
    private String filledName;

    public ProjectNameAutoFill(String defaultName)
    {
        this.defaultName = defaultName == null ? "" : defaultName.trim();
    }

    /**
     * The project name a book file gives. Only a real extension is cut: one short word of letters
     * and digits (at least one letter) after the LAST dot, so "Dr. Jekyll and Mr. Hyde" and
     * "Book Vol.2" stay whole and "My.Book.Vol.1.epub" loses only ".epub".
     */
    public static String nameFromFile(String fileDisplayName, String defaultName)
    {
        String name = fileDisplayName == null ? "" : fileDisplayName.trim();
        int dot = name.lastIndexOf('.');
        if (dot > 0 && isExtension(name.substring(dot + 1)))
        {
            name = name.substring(0, dot).trim();
        }
        return name.isEmpty() ? defaultName : name;
    }

    private static boolean isExtension(String ending)
    {
        if (ending.isEmpty() || ending.length() > MAX_EXTENSION_LENGTH)
        {
            return false;
        }
        boolean hasLetter = false;
        for (int i = 0; i < ending.length(); i++)
        {
            char c = ending.charAt(i);
            boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
            if (!letter && !(c >= '0' && c <= '9'))
            {
                return false;
            }
            hasLetter |= letter;
        }
        return hasLetter;
    }

    /**
     * A book file was picked while the name field holds {@code currentName}.
     *
     * @return the name the field must show now, or null when the user's own name stays
     */
    public String onFilePicked(String currentName, String fileDisplayName)
    {
        String current = currentName == null ? "" : currentName.trim();
        boolean untouched = current.isEmpty() || current.equals(defaultName)
                || current.equals(filledName);
        if (!untouched)
        {
            return null;
        }
        filledName = nameFromFile(fileDisplayName, defaultName);
        return filledName;
    }
}
