package com.nimbusbg.audiobookcanvas.data.local;

import static org.junit.Assert.assertTrue;

import android.database.Cursor;

import androidx.room.testing.MigrationTestHelper;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * Instrumented-only migration test for {@code MIGRATION_5_6} (soundscape task 01).
 *
 * Requires exported Room schemas (exportSchema=true + room.schemaLocation) and the
 * androidTestImplementation "androidx.room:room-testing" dependency. Runs only on a
 * device/emulator (CI may gate it). Verifies the additive v5 -> v6 migration creates
 * the {@code bookSource} table and adds the {@code start_offset}/{@code end_offset}
 * byte-offset columns to {@code textBlock} without destroying existing data.
 */
@RunWith(AndroidJUnit4.class)
public class MigrationTest {

    private static final String TEST_DB = "migration-test";

    @Rule
    public MigrationTestHelper helper = new MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            AudiobookProjectDatabase.class,
            new java.util.ArrayList<>(),
            new FrameworkSQLiteOpenHelperFactory());

    @Test
    public void migrate5To6_addsBookSourceTableAndTextBlockOffsetColumns() throws IOException {
        // Create the DB at v5 (schema 5.json) and close it.
        SupportSQLiteDatabase db = helper.createDatabase(TEST_DB, 5);
        db.close();

        // Run MIGRATION_5_6 and validate the resulting schema matches 6.json.
        db = helper.runMigrationsAndValidate(
                TEST_DB, 6, true, AudiobookProjectDatabase.MIGRATION_5_6);

        // bookSource table exists.
        assertTrue("bookSource table should exist after migration", tableExists(db, "bookSource"));

        // textBlock has the new byte-offset columns.
        Set<String> textBlockColumns = columnNames(db, "textBlock");
        assertTrue("textBlock.start_offset should exist", textBlockColumns.contains("start_offset"));
        assertTrue("textBlock.end_offset should exist", textBlockColumns.contains("end_offset"));

        db.close();
    }

    /**
     * v6 -> v7 (soundscape task 07): additive scene model. Creates the {@code scene} and
     * {@code sceneCharacterCrossRef} tables and adds {@code genre}/{@code musical_world}
     * columns to {@code audiobookData} without destroying existing data. Validated against
     * the auto-exported 7.json by {@link MigrationTestHelper#runMigrationsAndValidate}.
     */
    @Test
    public void migrate6To7_addsSceneTablesAndAudiobookDataColumns() throws IOException {
        // Create the DB at v6 (schema 6.json) and close it.
        SupportSQLiteDatabase db = helper.createDatabase(TEST_DB, 6);
        db.close();

        // Run MIGRATION_6_7 and validate the resulting schema matches 7.json.
        db = helper.runMigrationsAndValidate(
                TEST_DB, 7, true, AudiobookProjectDatabase.MIGRATION_6_7);

        // New tables exist.
        assertTrue("scene table should exist after migration", tableExists(db, "scene"));
        assertTrue("sceneCharacterCrossRef table should exist after migration",
                tableExists(db, "sceneCharacterCrossRef"));

        // scene has the expected mood/offset columns.
        Set<String> sceneColumns = columnNames(db, "scene");
        assertTrue("scene.book_source_id should exist", sceneColumns.contains("book_source_id"));
        assertTrue("scene.start_offset should exist", sceneColumns.contains("start_offset"));
        assertTrue("scene.end_offset should exist", sceneColumns.contains("end_offset"));
        assertTrue("scene.primary_atmosphere should exist", sceneColumns.contains("primary_atmosphere"));
        assertTrue("scene.valence should exist", sceneColumns.contains("valence"));
        assertTrue("scene.arousal should exist", sceneColumns.contains("arousal"));
        assertTrue("scene.intensity_level should exist", sceneColumns.contains("intensity_level"));
        assertTrue("scene.state should exist", sceneColumns.contains("state"));

        // crossref has the composite-key columns.
        Set<String> crossRefColumns = columnNames(db, "sceneCharacterCrossRef");
        assertTrue("sceneCharacterCrossRef.scene_id should exist", crossRefColumns.contains("scene_id"));
        assertTrue("sceneCharacterCrossRef.character_id should exist", crossRefColumns.contains("character_id"));

        // audiobookData gained genre + musical_world.
        Set<String> audiobookDataColumns = columnNames(db, "audiobookData");
        assertTrue("audiobookData.genre should exist", audiobookDataColumns.contains("genre"));
        assertTrue("audiobookData.musical_world should exist", audiobookDataColumns.contains("musical_world"));

        db.close();
    }

    private static boolean tableExists(SupportSQLiteDatabase db, String tableName) {
        try (Cursor cursor = db.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='" + tableName + "'")) {
            return cursor.getCount() > 0;
        }
    }

    private static Set<String> columnNames(SupportSQLiteDatabase db, String tableName) {
        Set<String> columns = new HashSet<>();
        try (Cursor cursor = db.query("PRAGMA table_info(" + tableName + ")")) {
            int nameIndex = cursor.getColumnIndex("name");
            while (cursor.moveToNext()) {
                columns.add(cursor.getString(nameIndex));
            }
        }
        return columns;
    }
}
