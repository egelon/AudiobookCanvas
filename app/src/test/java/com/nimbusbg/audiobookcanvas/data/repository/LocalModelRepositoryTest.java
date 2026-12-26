package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The copy of a picked model file: complete or not there at all, and never in place of a good file. */
public class LocalModelRepositoryTest
{
    private static final String NAME = "dramaturg-e4b-Q4_0.gguf";

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static byte[] model(int bytes)
    {
        byte[] b = new byte[bytes];
        for (int i = 0; i < bytes; i++) { b[i] = (byte) (i * 31); }
        System.arraycopy("GGUF".getBytes(StandardCharsets.US_ASCII), 0, b, 0, 4);
        return b;
    }

    private File dir()
    {
        return new File(tmp.getRoot(), "llm_models");
    }

    private void copy(byte[] source, long bytes) throws IOException
    {
        LocalModelRepository.copy(new ByteArrayInputStream(source), bytes, dir(), NAME, percent -> { });
    }

    private String failure(byte[] source, long bytes)
    {
        return assertThrows(IOException.class, () -> copy(source, bytes)).getMessage();
    }

    @Test
    public void copiesTheWholeFile_andReportsProgress() throws IOException
    {
        byte[] source = model(5 * 1024 * 1024 + 7);
        List<Integer> percents = new ArrayList<>();
        LocalModelRepository.copy(new ByteArrayInputStream(source), source.length, dir(), NAME, percents::add);
        assertArrayEquals(source, Files.readAllBytes(new File(dir(), NAME).toPath()));
        assertArrayEquals("only the model is left", new String[]{NAME}, dir().list());
        assertEquals(Arrays.asList(19, 39, 59, 79, 99), percents);
    }

    @Test
    public void unknownSize_isCopiedToo() throws IOException
    {
        copy(model(100), -1);
        assertEquals(100, new File(dir(), NAME).length());
    }

    @Test
    public void aNewFileOfTheSameName_replacesTheOld_andClearsAnInterruptedCopy() throws IOException
    {
        copy(model(100), 100);
        Files.write(new File(dir(), "other.gguf.part").toPath(), model(50));
        copy(model(200), 200);
        assertEquals(200, new File(dir(), NAME).length());
        assertArrayEquals(new String[]{NAME}, dir().list());
    }

    @Test
    public void anythingButAWholeModel_isRefused_andTheOldFileStays() throws IOException
    {
        copy(model(100), 100);
        assertTrue(failure("%PDF-1.7 a book".getBytes(StandardCharsets.US_ASCII), 15).contains("not a .gguf"));
        assertTrue(failure(new byte[0], 0).contains("not a .gguf"));
        assertTrue(failure(new byte[]{'G', 'G'}, 2).contains("not a .gguf"));
        assertTrue(failure(model(60), 100).contains("to its end"));
        assertTrue(failure(model(100), Long.MAX_VALUE / 2).contains("not enough free storage"));
        assertEquals(100, new File(dir(), NAME).length());
        assertArrayEquals("no half copy is left", new String[]{NAME}, dir().list());
        assertFalse(new File(dir(), NAME + ".part").exists());
    }
}
