package com.nimbusbg.audiobookcanvas.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * Where the processing notification puts its lines ({@link ProcessingService#notificationText}):
 * [0] is the collapsed line, [1] the expanded text (null when it would say nothing more).
 */
public class ProcessingNotificationTextTest
{
    private static final String CHUNK = "Processing chunk 4 of 37";
    private static final String STEP = "On-device Gemma · step 3 of 6: working out who says each line";
    private static final String HEAT = "Phone: warm · battery 37.6 °C";
    private static final String CREATING = "Creating sounds for scene 12 (2 of 4)";
    private static final String MAKING = "Sound generator · creating 'desert' bed (intense)";
    private static final String WAITING = "Sounds wait for the analysis model (5 scenes queued)";

    // notificationText(chunk, step, heat, sounds, soundsDetail, soundsBusy)

    @Test
    public void withoutTheGenerator_theNotificationIsAsBefore()
    {
        assertEquals(CHUNK, ProcessingService.notificationText(CHUNK, null, null, null, null, false)[0]);
        assertNull(ProcessingService.notificationText(CHUNK, null, null, null, null, false)[1]);

        String[] cloud = ProcessingService.notificationText(CHUNK, STEP, null, null, null, false);
        assertEquals(CHUNK + " · " + STEP, cloud[0]);
        assertEquals(CHUNK + "\n" + STEP, cloud[1]);

        String[] onDevice = ProcessingService.notificationText(CHUNK, STEP, HEAT, null, null, false);
        assertEquals(CHUNK + " · " + HEAT, onDevice[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + HEAT, onDevice[1]);
    }

    @Test
    public void whileTheGeneratorWorks_itsLineTakesTheCollapsedPlace_andItsOwnExpandedLines()
    {
        String[] text = ProcessingService.notificationText(CHUNK, STEP, HEAT, CREATING, MAKING, true);

        assertEquals(CHUNK + " · " + CREATING, text[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + CREATING + "\n" + MAKING + "\n" + HEAT, text[1]);
    }

    @Test
    public void whileTheGeneratorWorks_withNoAnalysisStep_theExpandedTextStillHasItsLines()
    {
        String[] text = ProcessingService.notificationText(CHUNK, null, null, CREATING, MAKING, true);

        assertEquals(CHUNK + " · " + CREATING, text[0]);
        assertEquals(CHUNK + "\n" + CREATING + "\n" + MAKING, text[1]);
    }

    /** A waiting generator does no work: the analysis step (or the heat) keeps the collapsed place. */
    @Test
    public void whileTheGeneratorWaits_itsLineIsOnlyAddedToTheExpandedText()
    {
        String[] cloud = ProcessingService.notificationText(CHUNK, STEP, null, WAITING, null, false);
        assertEquals(CHUNK + " · " + STEP, cloud[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + WAITING, cloud[1]);

        String[] onDevice = ProcessingService.notificationText(CHUNK, STEP, HEAT, WAITING, null, false);
        assertEquals(CHUNK + " · " + HEAT, onDevice[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + WAITING + "\n" + HEAT, onDevice[1]);
    }

    /** With nothing else to show, a waiting generator's line is the only news: show it collapsed too. */
    @Test
    public void whileTheGeneratorWaits_andNothingElseIsShown_itsLineIsTheCollapsedOne()
    {
        String[] text = ProcessingService.notificationText(CHUNK, null, null, WAITING, null, false);

        assertEquals(CHUNK + " · " + WAITING, text[0]);
        assertEquals(CHUNK + "\n" + WAITING, text[1]);
    }
}
