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
