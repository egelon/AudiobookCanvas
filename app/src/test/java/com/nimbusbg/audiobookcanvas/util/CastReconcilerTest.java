package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.network.CastMember;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdate;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Pure-Java unit tests for {@link CastReconciler#plan}. */
public class CastReconcilerTest {

    private static final int PROJECT_ID = 7;

    // ----- builders ---------------------------------------------------------

    private static StoryCharacter character(int id, String name, String gender, String age) {
        StoryCharacter c = new StoryCharacter(name, gender, "voice", PROJECT_ID);
        c.setId(id);
        c.setGender(gender);
        c.setAge(age);
        return c;
    }

    private static CastMember member(String canonical, List<String> aliases, String gender, String age) {
        CastMember m = new CastMember();
        m.setCanonical_name(canonical);
        m.setAliases(aliases);
        m.setGender(gender);
        m.setAge(age);
        return m;
    }

    private static CastUpdate update(CastMember... members) {
        CastUpdate u = new CastUpdate();
        u.setCharacters(new ArrayList<>(Arrays.asList(members)));
        return u;
    }

    // ----- tests ------------------------------------------------------------

    @Test
    public void newInsert_emptyRoster_singleInsert() {
        List<CastOp> ops = CastReconciler.plan(
                Collections.emptyList(),
                update(member("Jaina", null, "female", "adult")));

        assertEquals(1, ops.size());
        CastOp op = ops.get(0);
        assertEquals(CastOp.Kind.INSERT, op.kind);
        assertEquals("Jaina", op.name);
        assertEquals("female", op.gender);
        assertEquals("adult", op.age);
    }

    @Test
    public void renameSurvivor_viaAlias_withAttrs() {
        List<StoryCharacter> roster = Collections.singletonList(
                character(1, "the sorceress", "unknown", "unknown"));

        List<CastOp> ops = CastReconciler.plan(
                roster,
                update(member("Jaina", Collections.singletonList("the sorceress"), "female", "adult")));

        // Expect RENAME then SET_ATTRS.
        assertEquals(2, ops.size());

        CastOp rename = ops.get(0);
        assertEquals(CastOp.Kind.RENAME, rename.kind);
        assertEquals(1, rename.characterId);
        assertEquals("the sorceress", rename.fromName);
        assertEquals("Jaina", rename.toName);

        CastOp attrs = ops.get(1);
        assertEquals(CastOp.Kind.SET_ATTRS, attrs.kind);
        assertEquals(1, attrs.characterId);
        assertEquals("female", attrs.gender);
        assertEquals("adult", attrs.age);
    }

    @Test
    public void multiMemberMerge_lowestIdSurvivesAndIsRenamed() {
        List<StoryCharacter> roster = Arrays.asList(
                character(1, "Jaina", "unknown", "unknown"),
                character(2, "Jaina Proudmoore", "unknown", "unknown"));

        List<CastOp> ops = CastReconciler.plan(
                roster,
                update(member("Jaina Proudmoore",
                        Arrays.asList("Jaina", "Jaina Proudmoore"), null, null)));

        // MERGE(1<-2) then RENAME(1: "Jaina" -> "Jaina Proudmoore"). No attrs (both null).
        assertEquals(2, ops.size());

        CastOp merge = ops.get(0);
        assertEquals(CastOp.Kind.MERGE, merge.kind);
        assertEquals(1, merge.survivorId);
        assertEquals("Jaina", merge.survivorName);
        assertEquals(2, merge.loserId);
        assertEquals("Jaina Proudmoore", merge.loserName);

        CastOp rename = ops.get(1);
        assertEquals(CastOp.Kind.RENAME, rename.kind);
        assertEquals(1, rename.characterId);
        assertEquals("Jaina", rename.fromName);
        assertEquals("Jaina Proudmoore", rename.toName);
    }

    @Test
    public void genderUpgradeOnly_ageUnchanged() {
        List<StoryCharacter> roster = Collections.singletonList(
                character(1, "Arthas", "unknown", "adult"));

        List<CastOp> ops = CastReconciler.plan(
                roster,
                update(member("Arthas", null, "male", "adult")));

        assertEquals(1, ops.size());
        CastOp attrs = ops.get(0);
        assertEquals(CastOp.Kind.SET_ATTRS, attrs.kind);
        assertEquals(1, attrs.characterId);
        assertEquals("male", attrs.gender);
        assertNull("age must stay unchanged", attrs.age);
    }

    @Test
    public void noDowngrade_knownGenderStaysAndNoOps() {
        List<StoryCharacter> roster = Collections.singletonList(
                character(1, "Arthas", "male", "adult"));

        List<CastOp> ops = CastReconciler.plan(
                roster,
                update(member("Arthas", null, "unknown", "adult")));

        assertTrue("no ops expected", ops.isEmpty());
    }

    @Test
    public void droppedName_producesNoOpsForUnmentionedCharacter() {
        List<StoryCharacter> roster = Arrays.asList(
                character(1, "Arthas", "male", "adult"),
                character(2, "Jaina", "female", "adult"));

        List<CastOp> ops = CastReconciler.plan(
                roster,
                update(member("Arthas", null, "male", "adult")));

        // Arthas is fully up to date -> no ops at all; nothing references id 2.
        for (CastOp op : ops) {
            assertTrue("no op may reference dropped id 2",
                    op.characterId != 2 && op.survivorId != 2 && op.loserId != 2);
        }
        assertTrue(ops.isEmpty());
    }

    @Test
    public void nameUsedByTwoEntries_rosterCharacterConsumedByFirstOnly() {
        List<StoryCharacter> roster = Collections.singletonList(
                character(1, "Jaina", "unknown", "unknown"));

        List<CastOp> ops = CastReconciler.plan(
                roster,
                update(
                        member("Jaina", null, "female", "adult"),
                        // Second entry also references "Jaina" but the roster row is
                        // already consumed -> it must be treated as a brand new insert.
                        member("Jaina the Second", Collections.singletonList("Jaina"), "female", "young")));

        // First entry: SET_ATTRS on id 1. Second entry: INSERT (no merge/rename to id 1).
        assertEquals(2, ops.size());

        CastOp first = ops.get(0);
        assertEquals(CastOp.Kind.SET_ATTRS, first.kind);
        assertEquals(1, first.characterId);
        assertEquals("female", first.gender);
        assertEquals("adult", first.age);

        CastOp second = ops.get(1);
        assertEquals(CastOp.Kind.INSERT, second.kind);
        assertEquals("Jaina the Second", second.name);
        assertEquals("female", second.gender);
        assertEquals("young", second.age);
    }

    @Test
    public void narratorEntry_isIgnored() {
        List<CastOp> ops = CastReconciler.plan(
                Collections.emptyList(),
                update(member("Narrator", null, "unknown", "unknown")));

        assertTrue(ops.isEmpty());
    }
}
