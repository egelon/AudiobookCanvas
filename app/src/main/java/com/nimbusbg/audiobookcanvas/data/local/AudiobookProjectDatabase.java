package com.nimbusbg.audiobookcanvas.data.local;

import android.content.Context;
import android.os.AsyncTask;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.migration.Migration;
import androidx.room.RoomDatabase;
import androidx.room.TypeConverters;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithMetadataDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectWithTextBlocksDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.TextBlockWithDataDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AppInfo;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterAliasDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.EditHistory;
import com.nimbusbg.audiobookcanvas.data.local.entities.MusicTrack;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.data.repository.Converters;

import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Database(entities = {
        AppInfo.class,
        AudiobookData.class,
        AudiobookProject.class,
        StoryCharacter.class,
        CharacterAlias.class,
        CharacterLine.class,
        EditHistory.class,
        MusicTrack.class,
        TextBlock.class
}, version = 5, exportSchema = false)

@TypeConverters({Converters.class})

public abstract class AudiobookProjectDatabase extends RoomDatabase
{
    private static AudiobookProjectDatabase instance;
    
    private static final int NUMBER_OF_THREADS = 8;
    public static final ExecutorService databaseWriteExecutor = Executors.newFixedThreadPool(NUMBER_OF_THREADS);

    // v2 -> v3: additive soft-merge tombstone column on storyCharacter (Phase 2 U1).
    // Existing projects MUST survive: explicit ALTER, not the destructive fallback.
    static final Migration MIGRATION_2_3 = new Migration(2, 3)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE storyCharacter ADD COLUMN merged_into_id INTEGER");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_storyCharacter_merged_into_id ON storyCharacter (merged_into_id)");
        }
    };

    // v3 -> v4: additive roster-freeze flag on audiobookProject (Phase 2 U2).
    // Existing v3 projects MUST survive: explicit ALTER, not the destructive fallback.
    static final Migration MIGRATION_3_4 = new Migration(3, 4)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE audiobookProject ADD COLUMN roster_frozen INTEGER NOT NULL DEFAULT 0");
        }
    };

    // v4 -> v5: additive age column on storyCharacter.
    // Existing v4 projects MUST survive: explicit ALTER, not the destructive fallback.
    static final Migration MIGRATION_4_5 = new Migration(4, 5)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE storyCharacter ADD COLUMN age TEXT NOT NULL DEFAULT 'unknown'");
        }
    };

    public abstract ProjectWithMetadataDao projectWithMetadataDao();
    public abstract ProjectWithTextBlocksDao projectWithTextBlocksDao();
    public abstract TextBlockWithDataDao textBlockWithDataDao();
    public abstract CharacterAliasDao characterAliasDao();
    //TODO: add the other DAOs here!
    
    public static synchronized AudiobookProjectDatabase getInstance(Context context)
    {
        if (instance == null)
        {
            instance = Room.databaseBuilder(context.getApplicationContext(), AudiobookProjectDatabase.class, "Audiobook_Projects")
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigration()
                    .addCallback(roomCallback)
                    .build();
        }
        return instance;
    }
    
    private static final RoomDatabase.Callback roomCallback = new RoomDatabase.Callback()
    {
        @Override
        public void onCreate(@NonNull SupportSQLiteDatabase db)
        {
            super.onCreate(db);
        }
    };
}