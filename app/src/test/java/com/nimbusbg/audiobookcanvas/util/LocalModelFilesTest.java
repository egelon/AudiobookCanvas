package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Which file in llm_models is the on-device model, and what a picked document is called there. */
public class LocalModelFilesTest
{
    private static final String PRUNED = "dramaturg-e4b-Q4_0.gguf";
    private static final String QAT = "gemma-4-E4B-it-qat-Q4_0.gguf";
    private static final String OTHER_GEMMA = "gemma-4-E4B-it-Q4_0.gguf";
    private static final String QWEN = "Qwen3.5-4B-Q4_0.gguf";

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private List<File> files(String... names) throws IOException
    {
        for (String n : names) { assertTrue(tmp.newFile(n).isFile()); }
        return LocalModelFiles.list(tmp.getRoot());
    }

    private static String name(File f)
    {
        return f == null ? null : f.getName();
    }

    @Test
    public void list_holdsTheModelsByName_andNothingElse() throws IOException
    {
        List<String> names = new ArrayList<>();
        for (File f : files(QAT, "mmproj-gemma.gguf", "mtp-gemma.gguf", PRUNED + ".part", "notes.txt", PRUNED))
        {
            names.add(f.getName());
        }
        assertEquals(java.util.Arrays.asList(PRUNED, QAT), names);
        assertTrue(LocalModelFiles.list(new File(tmp.getRoot(), "none")).isEmpty());
        assertTrue(LocalModelFiles.list(null).isEmpty());
    }

    @Test
    public void anAddOn_isNeverAModel_howeverItIsCalled() throws IOException
    {
        File model = GgufFixture.model(new File(tmp.getRoot(), QAT), "weights");
        File addOn = GgufFixture.addOn(new File(tmp.getRoot(), "dramaturg-e4b-addon-timing.gguf"), "timing", model);
        assertEquals(java.util.Collections.singletonList(model), LocalModelFiles.list(tmp.getRoot()));
        assertEquals(QAT, name(LocalModelFiles.choose(LocalModelFiles.list(tmp.getRoot()), addOn.getName())));
    }

    @Test
    public void withoutAPick_thePrunedModelWins_thenQat_thenAnyGemma() throws IOException
    {
        assertEquals(OTHER_GEMMA, name(LocalModelFiles.choose(files(OTHER_GEMMA, QWEN), null)));
        assertEquals(QAT, name(LocalModelFiles.choose(files(QAT), null)));
        assertEquals(PRUNED, name(LocalModelFiles.choose(files(PRUNED), "")));
    }

    @Test
    public void aPickWins_untilItsFileIsGone() throws IOException
    {
        List<File> all = files(PRUNED, QAT, QWEN);
        assertEquals(QAT, name(LocalModelFiles.choose(all, QAT)));
        assertEquals(QWEN, name(LocalModelFiles.choose(all, QWEN)));
        assertEquals(PRUNED, name(LocalModelFiles.choose(all, "deleted.gguf")));
    }

    @Test
    public void aFileOfAnotherModel_isUsedOnlyWhenPicked() throws IOException
    {
        assertNull(LocalModelFiles.choose(files(QWEN), null));
    }

    @Test
    public void fileNameFor_isAlwaysAPlainGgufName()
    {
        assertEquals(PRUNED, LocalModelFiles.fileNameFor(PRUNED));
        assertEquals("the browser's own ending goes", PRUNED, LocalModelFiles.fileNameFor(PRUNED + ".bin"));
        assertEquals("dramaturg.gguf", LocalModelFiles.fileNameFor("primary:Download/dramaturg"));
        assertEquals("a second download keeps its number", "dramaturg-e4b-Q4_0 (1).gguf",
                LocalModelFiles.fileNameFor("dramaturg-e4b-Q4_0 (1).gguf"));
        assertEquals("a_b_c.gguf", LocalModelFiles.fileNameFor("a:b\\c.GGUF"));
        assertEquals("model.gguf", LocalModelFiles.fileNameFor(null));
        assertEquals("model.gguf", LocalModelFiles.fileNameFor(".gguf"));
    }
}
