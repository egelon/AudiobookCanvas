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
 * {@code MIGRATION_16_17} on a real v16 file, off the phone: the database is built from Room's exported
 * {@code schemas/.../16.json} (tables, indices and the v16 identity hash), given a chunk row, and opened by
 * Room at the current version with ONLY the written migrations (no destructive fallback, so a missing
 * migration or a schema the entities do not match throws). The row must survive with its text, and its
 * paragraphs not known. This is the migration the owner's phone will run over its bought ElevenLabs sounds.
 */
@RunWith(RobolectricTestRunner.class)
public class Migration16To17Test
{
    private static final String NAME = "migration-16-17-test";
    private AudiobookProjectDatabase db;

    @After
    public void tearDown()
    {
        if (db != null) { db.close(); }
        ApplicationProvider.getApplicationContext().deleteDatabase(NAME);
    }

    @Test
    public void v16DatabaseMigratesKeepingItsChunks() throws Exception
    {
        Context ctx = ApplicationProvider.getApplicationContext();
        File schema = new File("schemas/com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase/16.json");
        assertTrue("run from the app module: " + schema.getAbsolutePath(), schema.exists());
        JsonObject database = JsonParser.parseString(new String(Files.readAllBytes(schema.toPath()),
                StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("database");

        ctx.deleteDatabase(NAME);
        try (SQLiteDatabase v16 = SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(NAME), null))
        {
            for (JsonElement e : database.getAsJsonArray("entities"))
            {
                JsonObject entity = e.getAsJsonObject();
                String table = entity.get("tableName").getAsString();
                v16.execSQL(entity.get("createSql").getAsString().replace("${TABLE_NAME}", table));
                if (entity.has("indices"))
                {
                    for (JsonElement i : entity.getAsJsonArray("indices"))
                    {
                        v16.execSQL(i.getAsJsonObject().get("createSql").getAsString().replace("${TABLE_NAME}", table));
                    }
                }
            }
            for (JsonElement q : database.getAsJsonArray("setupQueries"))
            {
                v16.execSQL(q.getAsString());
            }
            v16.execSQL("INSERT INTO textBlock (project_id, generated_audio_path, text, state, start_offset, end_offset)"
                    + " VALUES (1, 'a.mp3', 'She sat down.', 'NOT_REQUESTED', 0, 13)");
            v16.setVersion(16);
        }

        db = Room.databaseBuilder(ctx, AudiobookProjectDatabase.class, NAME)
                .addMigrations(AudiobookProjectDatabase.MIGRATION_16_17)
                .allowMainThreadQueries()
                .build();
        SupportSQLiteDatabase now = db.getOpenHelper().getWritableDatabase();   // migrates and validates
        assertEquals(17, now.getVersion());
        try (Cursor c = now.query("SELECT text, end_offset, paragraph_starts FROM textBlock"))
        {
            assertEquals("the chunk survives", 1, c.getCount());
            c.moveToFirst();
            assertEquals("She sat down.", c.getString(0));
            assertEquals(13, c.getLong(1));
            assertTrue("a book imported before does not know its paragraphs", c.isNull(2));
        }
    }
}
