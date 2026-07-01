package com.nimbusbg.audiobookcanvas.util;

import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.network.CastMember;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure, deterministic core of the per-chunk cast update. Given the project's
 * current active roster and the consolidated {@link CastUpdate} returned by the
 * model, it produces an ordered list of {@link CastOp}s describing how to
 * reconcile the two. No Android / Room / persistence concerns — fully
 * unit-testable.
 */
public final class CastReconciler {

    private static final String UNKNOWN = "unknown";
    private static final String NARRATOR = "narrator";
    private static final String OTHER = "other";
    private static final String MINOR = "minor";

    private CastReconciler() {
    }

    public static List<CastOp> plan(List<StoryCharacter> activeRoster, CastUpdate update) {
        List<CastOp> ops = new ArrayList<>();
        if (update == null || update.getCharacters() == null) {
            return ops;
        }

        // Case-insensitive name -> StoryCharacter lookup. On duplicate names keep
        // the lowest id (the canonical survivor).
        Map<String, StoryCharacter> byName = new HashMap<>();
        if (activeRoster != null) {
            for (StoryCharacter c : activeRoster) {
                if (c == null || c.getName() == null) {
                    continue;
                }
                String key = c.getName().trim().toLowerCase(Locale.ROOT);
                if (key.isEmpty()) {
                    continue;
                }
                StoryCharacter existing = byName.get(key);
                if (existing == null || c.getId() < existing.getId()) {
                    byName.put(key, c);
                }
            }
        }

        // Roster ids already claimed by some entry — each is used at most once.
        Set<Integer> consumed = new HashSet<>();

        for (CastMember entry : update.getCharacters()) {
            if (entry == null) {
                continue;
            }
            String canonical = entry.getCanonical_name();
            if (canonical == null) {
                continue;
            }
            canonical = canonical.trim();
            if (canonical.isEmpty()) {
                continue;
            }
            if (canonical.toLowerCase(Locale.ROOT).equals(NARRATOR)) {
                continue;
            }

            // Candidate names = canonical_name UNION aliases (trimmed, non-blank).
            Set<String> candidateNames = new LinkedHashSet<>();
            candidateNames.add(canonical);
            if (entry.getAliases() != null) {
                for (String alias : entry.getAliases()) {
                    if (alias == null) {
                        continue;
                    }
                    String a = alias.trim();
                    if (!a.isEmpty()) {
                        candidateNames.add(a);
                    }
                }
            }

            // Distinct, not-yet-consumed roster matches for those names.
            List<StoryCharacter> matched = new ArrayList<>();
            Set<Integer> matchedIds = new HashSet<>();
            for (String candidate : candidateNames) {
                StoryCharacter hit = byName.get(candidate.toLowerCase(Locale.ROOT));
                if (hit == null) {
                    continue;
                }
                if (consumed.contains(hit.getId())) {
                    continue;
                }
                if (matchedIds.add(hit.getId())) {
                    matched.add(hit);
                }
            }

            if (matched.isEmpty()) {
                // Brand new character. Nothing consumed.
                ops.add(CastOp.insert(canonical, normGender(entry.getGender()), normAge(entry.getAge()),
                        normRole(entry.getRole()), normProminence(entry.getProminence())));
                continue;
            }

            // Sort matches by id ascending; lowest id is the survivor.
            matched.sort((a, b) -> Integer.compare(a.getId(), b.getId()));
            for (StoryCharacter c : matched) {
                consumed.add(c.getId());
            }

            StoryCharacter survivor = matched.get(0);

            // Fold the rest into the survivor.
            for (int i = 1; i < matched.size(); i++) {
                StoryCharacter other = matched.get(i);
                ops.add(CastOp.merge(survivor.getId(), survivor.getName(), other.getId(), other.getName()));
            }

            // Rename survivor to the canonical spelling (case-sensitive compare).
            if (!survivor.getName().equals(canonical)) {
                ops.add(CastOp.rename(survivor.getId(), survivor.getName(), canonical));
            }

            // Attribute upgrades. Never downgrade a known gender to unknown; only
            // change age when the entry carries a known, different value.
            String newGender = null;
            String survivorGender = survivor.getGender();
            String entryGender = normGender(entry.getGender());
            if (isUnknownGender(survivorGender) && !UNKNOWN.equals(entryGender)) {
                newGender = entryGender;
            }

            String newAge = null;
            String entryAge = normAge(entry.getAge());
            if (!UNKNOWN.equals(entryAge) && !entryAge.equals(survivor.getAge())) {
                newAge = entryAge;
            }

            // Role: only adopt a SPECIFIC (non-"other") role that differs from the
            // survivor's. Never overwrite a known specific role with "other".
            String newRole = null;
            String entryRole = normRole(entry.getRole());
            if (!OTHER.equals(entryRole) && !entryRole.equals(survivor.getRole())) {
                newRole = entryRole;
            }

            // Prominence legitimately evolves — adopt the latest assessment whenever
            // it differs from the survivor's current tier.
            String newProminence = null;
            String entryProminence = normProminence(entry.getProminence());
            if (!entryProminence.equals(survivor.getProminence())) {
                newProminence = entryProminence;
            }

            if (newGender != null || newAge != null || newRole != null || newProminence != null) {
                ops.add(CastOp.setAttrs(survivor.getId(), newGender, newAge, newRole, newProminence));
            }
        }

        return ops;
    }

    private static boolean isUnknownGender(String gender) {
        if (gender == null) {
            return true;
        }
        String g = gender.trim().toLowerCase(Locale.ROOT);
        return g.isEmpty() || g.equals(UNKNOWN);
    }

    /** Normalizes a gender to one of {"male","female"}, else "unknown". */
    static String normGender(String gender) {
        if (gender == null) {
            return UNKNOWN;
        }
        String g = gender.trim().toLowerCase(Locale.ROOT);
        if (g.equals("male") || g.equals("female")) {
            return g;
        }
        return UNKNOWN;
    }

    /** Normalizes an age to one of {"child","young","adult","old"}, else "unknown". */
    static String normAge(String age) {
        if (age == null) {
            return UNKNOWN;
        }
        String a = age.trim().toLowerCase(Locale.ROOT);
        if (a.equals("child") || a.equals("young") || a.equals("adult") || a.equals("old")) {
            return a;
        }
        return UNKNOWN;
    }

    /**
     * Normalizes a narrative role to one of {"protagonist","antagonist","deuteragonist",
     * "mentor","love_interest","ally","foil","comic_relief","other"}, else "other".
     */
    static String normRole(String role) {
        if (role == null) {
            return OTHER;
        }
        String r = role.trim().toLowerCase(Locale.ROOT);
        if (r.equals("protagonist") || r.equals("antagonist") || r.equals("deuteragonist")
                || r.equals("mentor") || r.equals("love_interest") || r.equals("ally")
                || r.equals("foil") || r.equals("comic_relief") || r.equals("other")) {
            return r;
        }
        return OTHER;
    }

    /** Normalizes a prominence tier to one of {"major","secondary","minor","background"}, else "minor". */
    static String normProminence(String p) {
        if (p == null) {
            return MINOR;
        }
        String v = p.trim().toLowerCase(Locale.ROOT);
        if (v.equals("major") || v.equals("secondary") || v.equals("minor") || v.equals("background")) {
            return v;
        }
        return MINOR;
    }
}
