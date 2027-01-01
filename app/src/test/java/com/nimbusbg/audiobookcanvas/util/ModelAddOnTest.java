package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

/** What makes a file an add-on, which pass it serves, and that it is used with its own model only. */
public class ModelAddOnTest
{
    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private File model;

    @Before
    public void aModel() throws IOException
    {
        model = GgufFixture.model(file("dramaturg-e4b-Q4_0.gguf"), "the trained weights");
    }

    private File file(String name)
    {
        return new File(tmp.getRoot(), name);
    }

    @Test
    public void theFileItselfSaysWhatItIs_notItsName() throws IOException
    {
        ModelAddOn addOn = ModelAddOn.read(GgufFixture.addOn(file("download (1).gguf"), "timing", model));
        assertNotNull(addOn);
        assertEquals("timing", addOn.pass);
        assertNull(ModelAddOn.read(model));
        assertNull("a name proves nothing", ModelAddOn.read(GgufFixture.model(file("addon-timing.gguf"), "w")));
    }

    @Test
    public void aModelsLongListsAreNotRead() throws IOException
    {
        assertNull(ModelAddOn.read(new GgufFixture().text("general.architecture", "gemma4")
                .list("tokenizer.ggml.tokens", "a", "b").text("general.type", "adapter").write(file("odd.gguf"), "w")));
        assertNotNull("an entry of numbers before the type is passed over", ModelAddOn.read(new GgufFixture()
                .decimal("general.sampling.temp", 1f).text("general.type", "adapter").write(file("late.gguf"), "w")));
    }

    @Test
    public void anythingUnreadable_isNoAddOn() throws IOException
    {
        assertNull(ModelAddOn.read(file("gone.gguf")));
        byte[] good = Files.readAllBytes(GgufFixture.addOn(file("a.gguf"), "sound", model).toPath());
        for (int length : new int[]{0, 3, 4, 20, 30})
        {
            Files.write(file("cut.gguf").toPath(), Arrays.copyOf(good, length));
            assertNull("cut after " + length, ModelAddOn.read(file("cut.gguf")));
        }
        byte[] garbage = "GGUF and then something else, long enough for a header".getBytes(StandardCharsets.US_ASCII);
        Files.write(file("garbage.gguf").toPath(), garbage);
        assertNull(ModelAddOn.read(file("garbage.gguf")));
    }

    @Test
    public void anAddOnServesItsOwnModelOnly() throws IOException
    {
        File sound = GgufFixture.addOn(file("s.gguf"), "sound", model);
        File timing = GgufFixture.addOn(file("t.gguf"), "timing", model);
        File other = GgufFixture.model(file("other.gguf"), "other trained weights");
        File foreign = GgufFixture.addOn(file("f.gguf"), "cast", other);
        java.util.List<File> all = Arrays.asList(model, sound, timing, other, foreign);

        java.util.Map<String, File> expected = new java.util.HashMap<>();
        expected.put("sound", sound);
        expected.put("timing", timing);
        assertEquals(expected, ModelAddOn.forModel(all, model));
        assertEquals(Collections.singletonMap("cast", foreign), ModelAddOn.forModel(all, other));
        assertTrue(ModelAddOn.forModel(all, null).isEmpty());
        assertTrue(ModelAddOn.forModel(all, file("gone.gguf")).isEmpty());
    }

    @Test
    public void ofTwoForOnePass_theOneAddedLastIsUsed() throws IOException
    {
        File first = GgufFixture.addOn(file("a.gguf"), "timing", model);
        File second = GgufFixture.addOn(file("b.gguf"), "timing", model);
        assertTrue(first.setLastModified(2_000_000L) && second.setLastModified(1_000_000L));
        assertEquals(first, ModelAddOn.forModel(Arrays.asList(first, second), model).get("timing"));
        assertEquals(first, ModelAddOn.forModel(Arrays.asList(second, first), model).get("timing"));
    }

    @Test
    public void anAddOnThatNamesNoPassOrNoModel_isNeverUsed() throws IOException
    {
        File noPass = GgufFixture.addOn(file("n.gguf"), "", model);
        File noModel = new GgufFixture().text("general.type", "adapter").text("adapter.lora.task_name", "sound")
                .write(file("m.gguf"), "w");
        assertNotNull(ModelAddOn.read(noPass));
        assertNotNull(ModelAddOn.read(noModel));
        assertTrue(ModelAddOn.forModel(Arrays.asList(noPass, noModel), model).isEmpty());
    }

    @Test
    public void theFingerprint_isTheLastMegabyte() throws IOException
    {
        byte[] big = new byte[3 * 1024 * 1024];
        Files.write(file("big").toPath(), big);
        String before = ModelAddOn.fingerprint(file("big"));
        big[0] = 1;
        Files.write(file("big").toPath(), big);
        assertEquals("the start does not count", before, ModelAddOn.fingerprint(file("big")));
        big[big.length - 1024 * 1024] = 1;
        Files.write(file("big").toPath(), big);
        assertNotEquals(before, ModelAddOn.fingerprint(file("big")));
        Files.write(file("abc").toPath(), "abc".getBytes(StandardCharsets.US_ASCII));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ModelAddOn.fingerprint(file("abc")));
    }
}
