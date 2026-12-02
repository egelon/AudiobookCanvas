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
    private static final String PAUSED = "ElevenLabs is paused: out of credits. Fix it, then validate the key again or press Generate.";

    // notificationText(chunk, step, heat, sounds, soundsDetail, soundsBusy, premiumPaused)

    @Test
    public void withoutTheGenerator_theNotificationIsAsBefore()
    {
        assertEquals(CHUNK, ProcessingService.notificationText(CHUNK, null, null, null, null, false, null)[0]);
        assertNull(ProcessingService.notificationText(CHUNK, null, null, null, null, false, null)[1]);

        String[] cloud = ProcessingService.notificationText(CHUNK, STEP, null, null, null, false, null);
        assertEquals(CHUNK + " · " + STEP, cloud[0]);
        assertEquals(CHUNK + "\n" + STEP, cloud[1]);

        String[] onDevice = ProcessingService.notificationText(CHUNK, STEP, HEAT, null, null, false, null);
        assertEquals(CHUNK + " · " + HEAT, onDevice[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + HEAT, onDevice[1]);
    }

    @Test
    public void whileTheGeneratorWorks_itsLineTakesTheCollapsedPlace_andItsOwnExpandedLines()
    {
        String[] text = ProcessingService.notificationText(CHUNK, STEP, HEAT, CREATING, MAKING, true, null);

        assertEquals(CHUNK + " · " + CREATING, text[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + CREATING + "\n" + MAKING + "\n" + HEAT, text[1]);
    }

    @Test
    public void whileTheGeneratorWorks_withNoAnalysisStep_theExpandedTextStillHasItsLines()
    {
        String[] text = ProcessingService.notificationText(CHUNK, null, null, CREATING, MAKING, true, null);

        assertEquals(CHUNK + " · " + CREATING, text[0]);
        assertEquals(CHUNK + "\n" + CREATING + "\n" + MAKING, text[1]);
    }

    /** A waiting generator does no work: the analysis step (or the heat) keeps the collapsed place. */
    @Test
    public void whileTheGeneratorWaits_itsLineIsOnlyAddedToTheExpandedText()
    {
        String[] cloud = ProcessingService.notificationText(CHUNK, STEP, null, WAITING, null, false, null);
        assertEquals(CHUNK + " · " + STEP, cloud[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + WAITING, cloud[1]);

        String[] onDevice = ProcessingService.notificationText(CHUNK, STEP, HEAT, WAITING, null, false, null);
        assertEquals(CHUNK + " · " + HEAT, onDevice[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + WAITING + "\n" + HEAT, onDevice[1]);
    }

    /** With nothing else to show, a waiting generator's line is the only news: show it collapsed too. */
    @Test
    public void whileTheGeneratorWaits_andNothingElseIsShown_itsLineIsTheCollapsedOne()
    {
        String[] text = ProcessingService.notificationText(CHUNK, null, null, WAITING, null, false, null);

        assertEquals(CHUNK + " · " + WAITING, text[0]);
        assertEquals(CHUNK + "\n" + WAITING, text[1]);
    }

    /** A paused premium provider is one more line of the expanded text; the collapsed line stays as it was. */
    @Test
    public void notificationText_premiumPausedIsExpandedLine()
    {
        String[] alone = ProcessingService.notificationText(CHUNK, null, null, null, null, false, PAUSED);
        assertEquals(CHUNK, alone[0]);
        assertEquals(CHUNK + "\n" + PAUSED, alone[1]);

        String[] busy = ProcessingService.notificationText(CHUNK, STEP, HEAT, CREATING, MAKING, true, PAUSED);
        assertEquals(CHUNK + " · " + CREATING, busy[0]);
        assertEquals(CHUNK + "\n" + STEP + "\n" + CREATING + "\n" + MAKING + "\n" + HEAT + "\n" + PAUSED, busy[1]);
    }
}
