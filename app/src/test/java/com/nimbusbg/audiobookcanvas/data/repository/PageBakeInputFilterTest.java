package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * {@link PageBakeRepository#excludeOutputFile}: the bake must never feed itself an input
 * at the output's own path — constructing the muxer truncates the output file, so a stale
 * copy of the page matched into the input list (a re-bake into the same folder) would
 * become a zero-byte input and destroy the previously-good page.
 *
 * <p>Also covers {@link PageBakeRepository#clampToPcm16}, the bake's saturation clip.</p>
 */
public class PageBakeInputFilterTest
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
        List<File> result = PageBakeRepository.excludeOutputFile(inputs, output);
        assertEquals(inputs, result);
    }

    @Test
    public void dropsInputAtTheOutputPath()
    {
        List<File> inputs = Arrays.asList(clip(0), new File(folder, "12_textBlock_3.mp3"), clip(14));
        List<File> result = PageBakeRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(0), clip(14)), result);
    }

    @Test
    public void dropsOutputGivenAsAbsolutePathAgainstRelativeInput()
    {
        // Same file spelled relative in the inputs and absolute as the output.
        File absoluteOutput = new File(output.getAbsolutePath());
        List<File> inputs = Arrays.asList(clip(0), new File(folder, "12_textBlock_3.mp3"));
        List<File> result = PageBakeRepository.excludeOutputFile(inputs, absoluteOutput);
        assertEquals(Arrays.asList(clip(0)), result);
    }

    @Test
    public void emptyWhenTheOnlyInputIsTheOutput()
    {
        List<File> inputs = Arrays.asList(new File(folder, "12_textBlock_3.mp3"));
        List<File> result = PageBakeRepository.excludeOutputFile(inputs, output);
        assertTrue(result.isEmpty());
    }

    @Test
    public void emptyForNullInputList()
    {
        assertTrue(PageBakeRepository.excludeOutputFile(null, output).isEmpty());
    }

    @Test
    public void emptyForEmptyInputList()
    {
        assertTrue(PageBakeRepository.excludeOutputFile(new ArrayList<>(), output).isEmpty());
    }

    @Test
    public void skipsNullEntries()
    {
        List<File> inputs = Arrays.asList(clip(0), null, clip(14));
        List<File> result = PageBakeRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(0), clip(14)), result);
    }

    @Test
    public void preservesInputOrder()
    {
        List<File> inputs = Arrays.asList(clip(56), clip(0), clip(14));
        List<File> result = PageBakeRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(56), clip(0), clip(14)), result);
    }

    @Test
    public void keepsSameFilenameInDifferentFolder()
    {
        // Only the output's exact path is excluded — a same-named file elsewhere is a
        // legitimate input.
        File elsewhere = new File(new File("otherFolder"), "12_textBlock_3.mp3");
        List<File> inputs = Arrays.asList(clip(0), elsewhere);
        List<File> result = PageBakeRepository.excludeOutputFile(inputs, output);
        assertEquals(Arrays.asList(clip(0), elsewhere), result);
    }

    @Test
    public void clampPassesInRangeValuesThrough()
    {
        assertEquals(0, PageBakeRepository.clampToPcm16(0));
        assertEquals(12345, PageBakeRepository.clampToPcm16(12345));
        assertEquals(-12345, PageBakeRepository.clampToPcm16(-12345));
        assertEquals(32767, PageBakeRepository.clampToPcm16(32767));
        assertEquals(-32768, PageBakeRepository.clampToPcm16(-32768));
    }

    @Test
    public void clampSaturatesInsteadOfWrapping()
    {
        // A bare (short) cast of 32768 would wrap to -32768 and crackle.
        assertEquals(32767, PageBakeRepository.clampToPcm16(32768));
        assertEquals(-32768, PageBakeRepository.clampToPcm16(-32769));
        assertEquals(32767, PageBakeRepository.clampToPcm16(65534));   // two loud layers
        assertEquals(-32768, PageBakeRepository.clampToPcm16(-65536));
        assertEquals(32767, PageBakeRepository.clampToPcm16(Integer.MAX_VALUE));
        assertEquals(-32768, PageBakeRepository.clampToPcm16(Integer.MIN_VALUE));
    }
}
