package com.nimbusbg.audiobookcanvas.util;

/**
 * UI feed model describing a single change applied to a project's cast during a
 * cast-update reconciliation. Immutable; build via the static factories.
 */
public final class CastChangeEvent
{
    public enum Kind { ADDED, RENAMED, MERGED, GENDER_SET }

    public final Kind kind;
    /** ADDED: name; RENAMED: from; MERGED: loser; GENDER_SET: name. */
    public final String primary;
    /** RENAMED: to; MERGED: survivor; GENDER_SET: gender; else null. */
    public final String secondary;

    private CastChangeEvent(Kind kind, String primary, String secondary)
    {
        this.kind = kind;
        this.primary = primary;
        this.secondary = secondary;
    }

    public static CastChangeEvent added(String name)
    {
        return new CastChangeEvent(Kind.ADDED, name, null);
    }

    public static CastChangeEvent renamed(String from, String to)
    {
        return new CastChangeEvent(Kind.RENAMED, from, to);
    }

    public static CastChangeEvent merged(String loser, String survivor)
    {
        return new CastChangeEvent(Kind.MERGED, loser, survivor);
    }

    public static CastChangeEvent genderSet(String name, String gender)
    {
        return new CastChangeEvent(Kind.GENDER_SET, name, gender);
    }

    /** Feed text for this change. */
    public String describe()
    {
        switch (kind)
        {
            case ADDED:
                return "+ " + primary;
            case RENAMED:
                return "\"" + primary + "\" → " + secondary;
            case MERGED:
                return "merged \"" + primary + "\" → " + secondary;
            case GENDER_SET:
                return primary + ": " + secondary;
            default:
                return "";
        }
    }
}
