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

    /**
     * v7 -> v8 (soundscape task 11): additive soundscape engine tables. Creates the
     * {@code ambienceAsset} (asset catalog; {@code project_id} NULLABLE = global bundled)
     * and {@code sceneLayer} (per-scene mix rows) tables without destroying existing data.
     * Validated against the auto-exported 8.json by
     * {@link MigrationTestHelper#runMigrationsAndValidate}.
     */
    @Test
    public void migrate7To8_addsAmbienceAssetAndSceneLayerTables() throws IOException {
        // Create the DB at v7 (schema 7.json) and close it.
        SupportSQLiteDatabase db = helper.createDatabase(TEST_DB, 7);
        db.close();

        // Run MIGRATION_7_8 and validate the resulting schema matches 8.json.
        db = helper.runMigrationsAndValidate(
                TEST_DB, 8, true, AudiobookProjectDatabase.MIGRATION_7_8);

        // New tables exist.
        assertTrue("ambienceAsset table should exist after migration",
                tableExists(db, "ambienceAsset"));
        assertTrue("sceneLayer table should exist after migration",
                tableExists(db, "sceneLayer"));

        // ambienceAsset has the catalog columns (project_id is the nullable global/per-project key).
        Set<String> assetColumns = columnNames(db, "ambienceAsset");
        assertTrue("ambienceAsset.project_id should exist", assetColumns.contains("project_id"));
        assertTrue("ambienceAsset.effect_key should exist", assetColumns.contains("effect_key"));
        assertTrue("ambienceAsset.category should exist", assetColumns.contains("category"));
        assertTrue("ambienceAsset.intensity_level should exist", assetColumns.contains("intensity_level"));
        assertTrue("ambienceAsset.file_path should exist", assetColumns.contains("file_path"));
        assertTrue("ambienceAsset.valence should exist", assetColumns.contains("valence"));
        assertTrue("ambienceAsset.arousal should exist", assetColumns.contains("arousal"));
        assertTrue("ambienceAsset.source should exist", assetColumns.contains("source"));
        assertTrue("ambienceAsset.license should exist", assetColumns.contains("license"));
        assertTrue("ambienceAsset.provenance should exist", assetColumns.contains("provenance"));

        // ambienceAsset.project_id must be NULLABLE (notnull == 0).
        assertTrue("ambienceAsset.project_id should be nullable",
                isColumnNullable(db, "ambienceAsset", "project_id"));

        // sceneLayer has the mix columns.
        Set<String> layerColumns = columnNames(db, "sceneLayer");
        assertTrue("sceneLayer.scene_id should exist", layerColumns.contains("scene_id"));
        assertTrue("sceneLayer.asset_id should exist", layerColumns.contains("asset_id"));
        assertTrue("sceneLayer.role should exist", layerColumns.contains("role"));
        assertTrue("sceneLayer.volume should exist", layerColumns.contains("volume"));
        assertTrue("sceneLayer.oneshot_frequency_per_min should exist",
                layerColumns.contains("oneshot_frequency_per_min"));
        assertTrue("sceneLayer.seed should exist", layerColumns.contains("seed"));

        db.close();
    }

    /**
     * v10 -> v11: additive per-line TTS performance direction. Adds the nullable
     * {@code emotion} column to {@code characterLine} without destroying existing data.
     * Validated against the auto-exported 11.json by
     * {@link MigrationTestHelper#runMigrationsAndValidate}.
     */
    @Test
    public void migrate10To11_addsCharacterLineEmotionColumn() throws IOException {
        // Create the DB at v10 (schema 10.json) and close it.
        SupportSQLiteDatabase db = helper.createDatabase(TEST_DB, 10);
        db.close();

        // Run MIGRATION_10_11 and validate the resulting schema matches 11.json.
        db = helper.runMigrationsAndValidate(
                TEST_DB, 11, true, AudiobookProjectDatabase.MIGRATION_10_11);

        Set<String> lineColumns = columnNames(db, "characterLine");
        assertTrue("characterLine.emotion should exist", lineColumns.contains("emotion"));
        assertTrue("characterLine.emotion should be nullable",
                isColumnNullable(db, "characterLine", "emotion"));

        db.close();
    }

    private static boolean tableExists(SupportSQLiteDatabase db, String tableName) {
        try (Cursor cursor = db.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='" + tableName + "'")) {
            return cursor.getCount() > 0;
        }
    }

    private static boolean isColumnNullable(SupportSQLiteDatabase db, String tableName, String column) {
        try (Cursor cursor = db.query("PRAGMA table_info(" + tableName + ")")) {
            int nameIndex = cursor.getColumnIndex("name");
            int notNullIndex = cursor.getColumnIndex("notnull");
            while (cursor.moveToNext()) {
                if (column.equals(cursor.getString(nameIndex))) {
                    return cursor.getInt(notNullIndex) == 0;
                }
            }
        }
        return false;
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
