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
import com.nimbusbg.audiobookcanvas.data.local.dao.BookSourceDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.AmbienceAssetDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SceneLayerDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.SoundBundleDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.ProjectProcessingStateDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterLineDao;
import com.nimbusbg.audiobookcanvas.data.local.dao.LineTranslationDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.AppInfo;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookData;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.BookSource;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;
import com.nimbusbg.audiobookcanvas.data.local.dao.CharacterAliasDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.EditHistory;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneCharacterCrossRef;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;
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
        TextBlock.class,
        BookSource.class,
        Scene.class,
        SceneCharacterCrossRef.class,
        AmbienceAsset.class,
        SceneLayer.class,
        SoundBundle.class,
        ProjectProcessingState.class,
        LineTranslation.class
// v13 (Phase 5, scene-anchored plan): characterLine drops text_block_id/start_index
// (span-anchored, FK -> audiobookProject), textBlock drops background_track_*, and the
// legacy MusicTrack entity is gone. Pre-release: NO migration by design — the
// destructive fallback wipes dev installs (see data/CLAUDE.md).
// v14: characterLine gains nullable mood + performance (Kitten TTS markup). Again NO migration.
// v15: scene.last_error, no migration (pre-release).
}, version = 17, exportSchema = true)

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

    // v5 -> v6: additive immutable-source backing store (soundscape Phase A, task 01).
    // New bookSource table (one row per project) + byte-offset span columns on textBlock.
    // Existing v5 projects MUST survive: explicit CREATE/ALTER, not the destructive fallback.
    static final Migration MIGRATION_5_6 = new Migration(5, 6)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("CREATE TABLE IF NOT EXISTS bookSource ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                    + "project_id INTEGER NOT NULL, "
                    + "file_path TEXT NOT NULL, "
                    + "byte_length INTEGER NOT NULL, "
                    + "encoding TEXT NOT NULL DEFAULT 'UTF-8', "
                    + "created_on INTEGER, "
                    + "FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_bookSource_project_id ON bookSource(project_id)");
            database.execSQL("ALTER TABLE textBlock ADD COLUMN start_offset INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE textBlock ADD COLUMN end_offset INTEGER NOT NULL DEFAULT 0");
        }
    };

    // v6 -> v7: additive scene model (soundscape Phase B, task 07).
    // New scene + sceneCharacterCrossRef tables + genre/musical_world columns on audiobookData.
    // Existing v6 projects MUST survive: explicit CREATE/ALTER, not the destructive fallback.
    static final Migration MIGRATION_6_7 = new Migration(6, 7)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("CREATE TABLE IF NOT EXISTS scene ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                    + "project_id INTEGER NOT NULL, "
                    + "book_source_id INTEGER NOT NULL, "
                    + "start_offset INTEGER NOT NULL, "
                    + "end_offset INTEGER NOT NULL, "
                    + "scene_uid TEXT, "
                    + "description TEXT, "
                    + "primary_atmosphere TEXT, "
                    + "secondary_atmosphere TEXT, "
                    + "valence REAL NOT NULL DEFAULT 0, "
                    + "arousal REAL NOT NULL DEFAULT 0, "
                    + "intensity_level INTEGER NOT NULL DEFAULT 1, "
                    + "analysis_source TEXT, "
                    + "state TEXT NOT NULL DEFAULT 'DETECTED', "
                    + "FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE, "
                    + "FOREIGN KEY(book_source_id) REFERENCES bookSource(id) ON DELETE CASCADE)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_scene_project_id ON scene(project_id)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_scene_book_source_id ON scene(book_source_id)");
            database.execSQL("CREATE TABLE IF NOT EXISTS sceneCharacterCrossRef ("
                    + "scene_id INTEGER NOT NULL, "
                    + "character_id INTEGER NOT NULL, "
                    + "PRIMARY KEY(scene_id, character_id), "
                    + "FOREIGN KEY(scene_id) REFERENCES scene(id) ON DELETE CASCADE, "
                    + "FOREIGN KEY(character_id) REFERENCES storyCharacter(id) ON DELETE CASCADE)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_sceneCharacterCrossRef_scene_id ON sceneCharacterCrossRef(scene_id)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_sceneCharacterCrossRef_character_id ON sceneCharacterCrossRef(character_id)");
            database.execSQL("ALTER TABLE audiobookData ADD COLUMN genre TEXT");
            database.execSQL("ALTER TABLE audiobookData ADD COLUMN musical_world TEXT");
        }
    };

    // v7 -> v8: additive soundscape engine tables (soundscape Phase C, task 11).
    // New ambienceAsset (asset catalog; project_id NULLABLE = global bundled) + sceneLayer
    // (per-scene mix rows) tables. Existing v7 projects MUST survive: explicit CREATE, not
    // the destructive fallback.
    static final Migration MIGRATION_7_8 = new Migration(7, 8)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("CREATE TABLE IF NOT EXISTS ambienceAsset ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                    + "project_id INTEGER, "
                    + "effect_key TEXT NOT NULL, "
                    + "category TEXT NOT NULL, "
                    + "intensity_level INTEGER NOT NULL DEFAULT 1, "
                    + "file_path TEXT NOT NULL, "
                    + "valence REAL NOT NULL DEFAULT 0, "
                    + "arousal REAL NOT NULL DEFAULT 0, "
                    + "source TEXT NOT NULL DEFAULT 'BUNDLED', "
                    + "license TEXT, "
                    + "provenance TEXT, "
                    + "FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_ambienceAsset_project_id ON ambienceAsset(project_id)");
            database.execSQL("CREATE TABLE IF NOT EXISTS sceneLayer ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                    + "scene_id INTEGER NOT NULL, "
                    + "asset_id INTEGER NOT NULL, "
                    + "role TEXT NOT NULL, "
                    + "volume INTEGER NOT NULL DEFAULT 15, "
                    + "oneshot_frequency_per_min INTEGER, "
                    + "seed INTEGER NOT NULL DEFAULT 0, "
                    + "FOREIGN KEY(scene_id) REFERENCES scene(id) ON DELETE CASCADE, "
                    + "FOREIGN KEY(asset_id) REFERENCES ambienceAsset(id) ON DELETE CASCADE)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_sceneLayer_scene_id ON sceneLayer(scene_id)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_sceneLayer_asset_id ON sceneLayer(asset_id)");
        }
    };

    // v8 -> v9: additive cast axes (storyCharacter.role/prominence) + ambienceAsset
    // bundle_id/semantic_key, plus new soundBundle (genre-pack ownership) and
    // projectProcessingState (persisted carry-forward: open scene + genre reasoning).
    // Existing v8 projects MUST survive: explicit ALTER/CREATE, not the destructive fallback.
    // Column names / types / NOT NULL / defaults mirror the entity @ColumnInfo exactly.
    static final Migration MIGRATION_8_9 = new Migration(8, 9)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE storyCharacter ADD COLUMN role TEXT NOT NULL DEFAULT 'other'");
            database.execSQL("ALTER TABLE storyCharacter ADD COLUMN prominence TEXT NOT NULL DEFAULT 'minor'");
            database.execSQL("ALTER TABLE ambienceAsset ADD COLUMN bundle_id TEXT NOT NULL DEFAULT 'core'");
            database.execSQL("ALTER TABLE ambienceAsset ADD COLUMN semantic_key TEXT");
            database.execSQL("CREATE TABLE IF NOT EXISTS soundBundle ("
                    + "bundle_id TEXT PRIMARY KEY NOT NULL, "
                    + "display_name TEXT, "
                    + "genre TEXT, "
                    + "tier TEXT NOT NULL DEFAULT 'FREE_BUILTIN', "
                    + "sku TEXT, "
                    + "version INTEGER NOT NULL DEFAULT 1, "
                    + "owned INTEGER NOT NULL DEFAULT 0, "
                    + "installed INTEGER NOT NULL DEFAULT 0)");
            database.execSQL("CREATE TABLE IF NOT EXISTS projectProcessingState ("
                    + "project_id INTEGER PRIMARY KEY NOT NULL, "
                    + "open_scene_json TEXT, "
                    + "genre_label TEXT, "
                    + "genre_confidence REAL NOT NULL DEFAULT 0, "
                    + "genre_reasoning TEXT, "
                    + "last_processed_chunk_index INTEGER NOT NULL DEFAULT -1, "
                    + "updated_at INTEGER, "
                    + "FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE)");
        }
    };

    // v9 -> v10: additive raw sound-cues storage on scene (the genre-neutral semantic cues
    // the LLM emits per scene; resolved to assets in a later phase). Nullable TEXT, mirrors
    // the entity @ColumnInfo (no NOT NULL, no default).
    static final Migration MIGRATION_9_10 = new Migration(9, 10)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE scene ADD COLUMN sound_cues_json TEXT");
        }
    };

    // v10 -> v11: additive per-line TTS performance direction (characterLine.emotion) —
    // the short voice-acting direction NER emits for dialogue lines, passed to the
    // gpt-4o-mini-tts 'instructions' field. Nullable TEXT, mirrors the entity @ColumnInfo
    // (no NOT NULL, no default); existing rows stay null (no direction).
    static final Migration MIGRATION_10_11 = new Migration(10, 11)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE characterLine ADD COLUMN emotion TEXT");
        }
    };

    // v11 -> v12 (scene-anchored domain model, 2026-07-04 plan): deliberately NO migration.
    // The app is PRE-RELEASE (no users; the sole dev reinstalls), so from v12 onward schema
    // changes ship without new migrations and rely on fallbackToDestructiveMigration().
    // The chain above stays as history (MigrationTest still validates 2->11). Additive
    // migrations become mandatory again at the first published release.

    // v15 -> v16 (scene sound timing, 2026-12-03): additive, nullable sceneLayer.timing_json (where in
    // the text a layer is heard; null = untimed). A WRITTEN migration although the app is pre-release:
    // the owner's phone holds sounds bought from ElevenLabs on their own key, which a destructive wipe
    // would make them buy again. Mirrors the entity @ColumnInfo (no NOT NULL, no default).
    static final Migration MIGRATION_15_16 = new Migration(15, 16)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE sceneLayer ADD COLUMN timing_json TEXT");
        }
    };

    // v16 -> v17 (paragraph breaks for the analysis model, 2026-12-27): additive, nullable
    // textBlock.paragraph_starts (null = not known: every book imported before). Written for the same
    // reason as v16's: a destructive wipe would lose sounds the owner paid for.
    static final Migration MIGRATION_16_17 = new Migration(16, 17)
    {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database)
        {
            database.execSQL("ALTER TABLE textBlock ADD COLUMN paragraph_starts TEXT");
        }
    };

    public abstract ProjectWithMetadataDao projectWithMetadataDao();
    public abstract ProjectWithTextBlocksDao projectWithTextBlocksDao();
    public abstract TextBlockWithDataDao textBlockWithDataDao();
    public abstract CharacterAliasDao characterAliasDao();
    public abstract BookSourceDao bookSourceDao();
    public abstract SceneDao sceneDao();
    public abstract AmbienceAssetDao ambienceAssetDao();
    public abstract SceneLayerDao sceneLayerDao();
    public abstract SoundBundleDao soundBundleDao();
    public abstract ProjectProcessingStateDao projectProcessingStateDao();
    public abstract CharacterLineDao characterLineDao();
    public abstract LineTranslationDao lineTranslationDao();
    //TODO: add the other DAOs here!
    
    public static synchronized AudiobookProjectDatabase getInstance(Context context)
    {
        if (instance == null)
        {
            instance = Room.databaseBuilder(context.getApplicationContext(), AudiobookProjectDatabase.class, "Audiobook_Projects")
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_15_16, MIGRATION_16_17)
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