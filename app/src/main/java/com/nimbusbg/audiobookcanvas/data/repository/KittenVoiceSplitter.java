package com.nimbusbg.audiobookcanvas.data.repository;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Splits Kitten's single {@code voices.json} (one top-level member per voice, ~41 MB in total)
 * into one small file per voice so the engine can load a voice on demand. Streams member by
 * member, so only one voice is ever in memory.
 */
final class KittenVoiceSplitter
{
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9_-]+");

    private KittenVoiceSplitter()
    {
    }

    /**
     * Writes each top-level member to {@code outDir/<Name>.json} (tmp-then-rename, so a file
     * is either absent or whole). Members whose name isn't {@code [A-Za-z0-9_-]+} are skipped.
     *
     * @return the number of voice files written
     */
    static int split(File voicesJson, File outDir) throws IOException
    {
        if (!outDir.isDirectory() && !outDir.mkdirs())
        {
            throw new IOException("cannot create " + outDir);
        }
        int count = 0;
        try (JsonReader reader = new JsonReader(new InputStreamReader(
                new FileInputStream(voicesJson), StandardCharsets.UTF_8)))
        {
            reader.beginObject();
            while (reader.hasNext())
            {
                String name = reader.nextName();
                if (!SAFE_NAME.matcher(name).matches())
                {
                    reader.skipValue();
                    continue;
                }
                JsonElement voice = JsonParser.parseReader(reader);
                File tmp = new File(outDir, name + ".json.tmp");
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp)))
                {
                    out.write(voice.toString().getBytes(StandardCharsets.UTF_8));
                }
                File target = new File(outDir, name + ".json");
                if (target.exists() && !target.delete())
                {
                    throw new IOException("cannot replace " + target);
                }
                if (!tmp.renameTo(target))
                {
                    throw new IOException("cannot move " + tmp + " into place");
                }
                count++;
            }
            reader.endObject();
        }
        return count;
    }
}
