package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class KittenVoiceSplitterTest
{
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File write(String json) throws IOException
    {
        File f = tmp.newFile();
        Files.write(f.toPath(), json.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static JsonObject parse(File f) throws IOException
    {
        return JsonParser.parseString(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    @Test
    public void splitsEachVoiceToItsOwnFile() throws IOException
    {
        String json = "{\"Bella\":{\"a\":[1,2,3],\"n\":\"x\"},\"Jasper\":{\"b\":{\"c\":true}}}";
        File out = tmp.newFolder("voices");

        int count = KittenVoiceSplitter.split(write(json), out);

        assertEquals(2, count);
        JsonObject all = JsonParser.parseString(json).getAsJsonObject();
        assertEquals(all.get("Bella"), parse(new File(out, "Bella.json")));
        assertEquals(all.get("Jasper"), parse(new File(out, "Jasper.json")));
        assertEquals(2, out.list().length);   // no stray .tmp files
    }

    @Test
    public void skipsUnsafeNames() throws IOException
    {
        String json = "{\"../x\":{\"a\":1},\"Ok_1-b\":{\"a\":2},\"a/b\":3}";
        File out = tmp.newFolder("voices");

        int count = KittenVoiceSplitter.split(write(json), out);

        assertEquals(1, count);
        assertFalse(new File(tmp.getRoot(), "x.json").exists());
        assertEquals(1, out.list().length);
        assertEquals(2, parse(new File(out, "Ok_1-b.json")).get("a").getAsInt());
    }
}
