package com.nimbusbg.audiobookcanvas.util;

/**
 * A single, immutable change to apply to a project's cast roster, produced by
 * {@link CastReconciler#plan}. Pure data — no persistence concerns. The
 * {@link Kind} determines which fields are meaningful; unused fields hold
 * 0 / null.
 */
public final class CastOp {
    public enum Kind { INSERT, MERGE, RENAME, SET_ATTRS }

    public final Kind kind;
    public final String name;        // INSERT: new character name
    public final String gender;      // INSERT: gender; SET_ATTRS: new gender or null = no change
    public final String age;         // INSERT: age;    SET_ATTRS: new age or null = no change
    public final String role;        // INSERT: role;   SET_ATTRS: new role or null = no change
    public final String prominence;  // INSERT: prominence; SET_ATTRS: new prominence or null = no change
    public final int survivorId;     // MERGE
    public final String survivorName;// MERGE
    public final int loserId;        // MERGE
    public final String loserName;   // MERGE
    public final int characterId;    // RENAME / SET_ATTRS target
    public final String fromName;    // RENAME old name
    public final String toName;      // RENAME new name

    private CastOp(Kind kind, String name, String gender, String age, String role, String prominence,
                   int survivorId, String survivorName, int loserId, String loserName,
                   int characterId, String fromName, String toName) {
        this.kind = kind;
        this.name = name;
        this.gender = gender;
        this.age = age;
        this.role = role;
        this.prominence = prominence;
        this.survivorId = survivorId;
        this.survivorName = survivorName;
        this.loserId = loserId;
        this.loserName = loserName;
        this.characterId = characterId;
        this.fromName = fromName;
        this.toName = toName;
    }

    public static CastOp insert(String name, String gender, String age, String role, String prominence) {
        return new CastOp(Kind.INSERT, name, gender, age, role, prominence, 0, null, 0, null, 0, null, null);
    }

    public static CastOp merge(int survivorId, String survivorName, int loserId, String loserName) {
        return new CastOp(Kind.MERGE, null, null, null, null, null, survivorId, survivorName, loserId, loserName, 0, null, null);
    }

    public static CastOp rename(int characterId, String fromName, String toName) {
        return new CastOp(Kind.RENAME, null, null, null, null, null, 0, null, 0, null, characterId, fromName, toName);
    }

    public static CastOp setAttrs(int characterId, String genderOrNull, String ageOrNull,
                                  String roleOrNull, String prominenceOrNull) {
        return new CastOp(Kind.SET_ATTRS, null, genderOrNull, ageOrNull, roleOrNull, prominenceOrNull,
                0, null, 0, null, characterId, null, null);
    }

    @Override
    public String toString() {
        switch (kind) {
            case INSERT:
                return "INSERT(name=" + name + ", gender=" + gender + ", age=" + age
                        + ", role=" + role + ", prominence=" + prominence + ")";
            case MERGE:
                return "MERGE(survivor=" + survivorId + "/" + survivorName
                        + ", loser=" + loserId + "/" + loserName + ")";
            case RENAME:
                return "RENAME(id=" + characterId + ", from=" + fromName + ", to=" + toName + ")";
            case SET_ATTRS:
                return "SET_ATTRS(id=" + characterId + ", gender=" + gender + ", age=" + age
                        + ", role=" + role + ", prominence=" + prominence + ")";
            default:
                return "CastOp(" + kind + ")";
        }
    }
}
