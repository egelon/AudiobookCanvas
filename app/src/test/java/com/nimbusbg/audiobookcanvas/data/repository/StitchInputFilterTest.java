package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * {@link AudioMixingRepository#excludeOutputFile}: the stitch must never feed the mixer
 * an input at the output's own path — constructing the mixer truncates the output file,
 * so a stale copy of the page matched into the input list (a re-bake into the same
 * folder) would become a zero-byte input and destroy the previously-good page.
 */
public class StitchInputFilterTest
{
    private final File folder = new File("someFolder");
    private final File output = new File(folder, "12_textBlock_3.mp3");

    private File clip(int line)
    {
        return new File(folder, "textBlock_7_Line_" + line + ".mp3");
    }

    @Test
    public void keepsAllInputsWhenOutputNotAmongThem()
    {
        List<File> inputs = Arrays.asList(clip(0), clip(14), clip(56));
        List<File> result = AudioMixingRepository.excludeOutputFile(inputs, output);
        assertEquals(inputs, result);
    }

    @Test
    public void dropsInputAtTheOutputPath()
    {
        List<File> inputs = Arrays.asList(clip(0), new File(folder, "12_textBlock_3.mp3"), clip(14));
        List<File> result = AudioMixingRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(0), clip(14)), result);
    }

    @Test
    public void dropsOutputGivenAsAbsolutePathAgainstRelativeInput()
    {
        // Same file spelled relative in the inputs and absolute as the output.
        File absoluteOutput = new File(output.getAbsolutePath());
        List<File> inputs = Arrays.asList(clip(0), new File(folder, "12_textBlock_3.mp3"));
        List<File> result = AudioMixingRepository.excludeOutputFile(inputs, absoluteOutput);
        assertEquals(Arrays.asList(clip(0)), result);
    }

    @Test
    public void emptyWhenTheOnlyInputIsTheOutput()
    {
        List<File> inputs = Arrays.asList(new File(folder, "12_textBlock_3.mp3"));
        List<File> result = AudioMixingRepository.excludeOutputFile(inputs, output);
        assertTrue(result.isEmpty());
    }

    @Test
    public void emptyForNullInputList()
    {
        assertTrue(AudioMixingRepository.excludeOutputFile(null, output).isEmpty());
    }

    @Test
    public void emptyForEmptyInputList()
    {
        assertTrue(AudioMixingRepository.excludeOutputFile(new ArrayList<>(), output).isEmpty());
    }

    @Test
    public void skipsNullEntries()
    {
        List<File> inputs = Arrays.asList(clip(0), null, clip(14));
        List<File> result = AudioMixingRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(0), clip(14)), result);
    }

    @Test
    public void preservesInputOrder()
    {
        List<File> inputs = Arrays.asList(clip(56), clip(0), clip(14));
        List<File> result = AudioMixingRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(56), clip(0), clip(14)), result);
    }

    @Test
    public void keepsSameFilenameInDifferentFolder()
    {
        // Only the output's exact path is excluded — a same-named file elsewhere is a
        // legitimate input.
        File elsewhere = new File(new File("otherFolder"), "12_textBlock_3.mp3");
        List<File> inputs = Arrays.asList(clip(0), elsewhere);
        List<File> result = AudioMixingRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(0), elsewhere), result);
    }
}
