package com.nimbusbg.audiobookcanvas.data.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.room.Room;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * {@code MIGRATION_15_16} on a real v15 file, off the phone: the database is built from Room's exported
 * {@code schemas/.../15.json} (tables, indices and the v15 identity hash), given a layer row, and opened by
 * Room at the current version with ONLY the written migrations (no destructive fallback, so a missing
 * migration or a schema the entities do not match throws). The row must survive with an empty timing. This is the migration
 * the owner's phone will run over its bought ElevenLabs sounds.
 */
@RunWith(RobolectricTestRunner.class)
public class Migration15To16Test
{
    private static final String NAME = "migration-15-16-test";
    private AudiobookProjectDatabase db;

    @After
    public void tearDown()
    {
        if (db != null) { db.close(); }
        ApplicationProvider.getApplicationContext().deleteDatabase(NAME);
    }

    @Test
    public void v15DatabaseMigratesKeepingItsLayers() throws Exception
    {
        Context ctx = ApplicationProvider.getApplicationContext();
        File schema = new File("schemas/com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase/15.json");
        assertTrue("run from the app module: " + schema.getAbsolutePath(), schema.exists());
        JsonObject database = JsonParser.parseString(new String(Files.readAllBytes(schema.toPath()),
                StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("database");

        ctx.deleteDatabase(NAME);
        try (SQLiteDatabase v15 = SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(NAME), null))
        {
            for (JsonElement e : database.getAsJsonArray("entities"))
            {
                JsonObject entity = e.getAsJsonObject();
                String table = entity.get("tableName").getAsString();
                v15.execSQL(entity.get("createSql").getAsString().replace("${TABLE_NAME}", table));
                if (entity.has("indices"))
                {
                    for (JsonElement i : entity.getAsJsonArray("indices"))
                    {
                        v15.execSQL(i.getAsJsonObject().get("createSql").getAsString().replace("${TABLE_NAME}", table));
                    }
                }
            }
            for (JsonElement q : database.getAsJsonArray("setupQueries"))
            {
                v15.execSQL(q.getAsString());
            }
            v15.execSQL("INSERT INTO sceneLayer (scene_id, asset_id, role, volume, oneshot_frequency_per_min, seed)"
                    + " VALUES (3, 7, 'BED', 12, NULL, 42)");
            v15.setVersion(15);
        }

        db = Room.databaseBuilder(ctx, AudiobookProjectDatabase.class, NAME)
                .addMigrations(AudiobookProjectDatabase.MIGRATION_15_16, AudiobookProjectDatabase.MIGRATION_16_17)
                .allowMainThreadQueries()
                .build();
        SupportSQLiteDatabase now = db.getOpenHelper().getWritableDatabase();   // migrates and validates
        assertEquals(17, now.getVersion());
        try (Cursor c = now.query("SELECT asset_id, volume, seed, timing_json FROM sceneLayer"))
        {
            assertEquals("the layer survives", 1, c.getCount());
            c.moveToFirst();
            assertEquals(7, c.getInt(0));
            assertEquals(12, c.getInt(1));
            assertEquals(42, c.getLong(2));
            assertTrue("untimed until the scene is analysed again", c.isNull(3));
        }
    }
}
