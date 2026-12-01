package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.content.Context;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.Date;

/**
 * The {@code projectProcessingState} row has TWO writers: the chunk driver's carry-forward state
 * ({@link ProcessingStateRepository}: open scene, genre, chunk cursor) and the scene jobs'
 * translation glossary ({@link TranslationRepository}). Each must store its own columns and leave
 * the other's alone. Over an in-memory Room database.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ProcessingStateRepositoryTest
{
    private static final String BG = "bg_BG";

    private AudiobookProjectDatabase db;
    private ProcessingStateRepository carry;
    private TranslationRepository translations;
    private int projectId;

    @Before
    public void setUp()
    {
        Context context = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(context, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        long rowId = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", "book", new Date(), new Date()));
        projectId = db.projectWithMetadataDao().getProjectIdByRowId(rowId);
        carry = new ProcessingStateRepository(db);
        translations = new TranslationRepository(db);
    }

    @After
    public void tearDown()
    {
        db.close();
    }

    @Test
    public void savingTheCarryStateKeepsTheTranslationGlossary()
    {
        translations.mergeGlossarySync(projectId, BG, Collections.singletonMap("Elena", "Елена"));

        saveCarryState("{\"id\":\"s1\"}", "fantasy", 0.8, "dragons", 3);

        assertEquals("the glossary is the scene jobs' column: a chunk's carry state must not wipe it",
                "{\"Elena\":\"Елена\"}", translations.getGlossaryJsonSync(projectId, BG));
        assertEquals(3, carry.getByProjectIdSync(projectId).getLastProcessedChunkIndex());
    }

    @Test
    public void savingTheCarryStateCreatesTheRow()
    {
        assertNull(carry.getByProjectIdSync(projectId));

        saveCarryState("{\"id\":\"s1\"}", "fantasy", 0.8, "dragons", 0);

        ProjectProcessingState stored = carry.getByProjectIdSync(projectId);
        assertNotNull(stored);
        assertEquals("{\"id\":\"s1\"}", stored.getOpenSceneJson());
        assertEquals("fantasy", stored.getGenreLabel());
        assertEquals(0.8, stored.getGenreConfidence(), 1e-9);
        assertEquals("dragons", stored.getGenreReasoning());
        assertEquals(0, stored.getLastProcessedChunkIndex());
        assertNotNull(stored.getUpdatedAt());
        assertNull(stored.getTranslationGlossaryJson());
    }

    @Test
    public void savingTheCarryStateAgainReplacesItsOwnColumns()
    {
        saveCarryState("{\"id\":\"s1\"}", "fantasy", 0.8, "dragons", 0);

        saveCarryState(null, "science fiction", 0.6, "", 1);

        ProjectProcessingState stored = carry.getByProjectIdSync(projectId);
        assertNull("a closed scene clears the open one", stored.getOpenSceneJson());
        assertEquals("science fiction", stored.getGenreLabel());
        assertEquals(0.6, stored.getGenreConfidence(), 1e-9);
        assertEquals("", stored.getGenreReasoning());
        assertEquals(1, stored.getLastProcessedChunkIndex());
    }

    @Test
    public void mergingTheGlossaryKeepsTheCarryState()
    {
        saveCarryState("{\"id\":\"s1\"}", "fantasy", 0.8, "dragons", 4);

        translations.mergeGlossarySync(projectId, BG, Collections.singletonMap("Elena", "Елена"));

        ProjectProcessingState stored = carry.getByProjectIdSync(projectId);
        assertEquals("{\"id\":\"s1\"}", stored.getOpenSceneJson());
        assertEquals("fantasy", stored.getGenreLabel());
        assertEquals(0.8, stored.getGenreConfidence(), 1e-9);
        assertEquals("dragons", stored.getGenreReasoning());
        assertEquals(4, stored.getLastProcessedChunkIndex());
        assertEquals("{\"Elena\":\"Елена\"}", translations.getGlossaryJsonSync(projectId, BG));
    }

    @Test
    public void mergingTheGlossaryCreatesTheRowWithTheCarryDefaults()
    {
        translations.mergeGlossarySync(projectId, BG, Collections.singletonMap("Elena", "Елена"));

        ProjectProcessingState stored = carry.getByProjectIdSync(projectId);
        assertNotNull(stored);
        assertEquals("no chunk processed yet", -1, stored.getLastProcessedChunkIndex());
        assertNull(stored.getOpenSceneJson());
        assertNull(stored.getGenreLabel());
        assertEquals(0.0, stored.getGenreConfidence(), 1e-9);
    }

    @Test
    public void laterGlossaryMergesAddToTheEarlierOnes()
    {
        translations.mergeGlossarySync(projectId, BG, Collections.singletonMap("Elena", "Елена"));
        saveCarryState(null, "fantasy", 0.8, "dragons", 1);

        translations.mergeGlossarySync(projectId, BG, Collections.singletonMap("Stefan", "Стефан"));

        assertEquals("{\"Elena\":\"Елена\",\"Stefan\":\"Стефан\"}",
                translations.getGlossaryJsonSync(projectId, BG));
    }

    /** What {@code ProcessTextFileViewModel.saveCarryState} stores after each chunk. */
    private void saveCarryState(String openSceneJson, String genreLabel, double genreConfidence,
                                String genreReasoning, int chunkIndex)
    {
        carry.saveCarryStateSync(projectId, openSceneJson, genreLabel, genreConfidence,
                genreReasoning, chunkIndex);
    }
}
