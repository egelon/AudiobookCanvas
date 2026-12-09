package com.nimbusbg.bgtts;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/** Loads the module's own asset tables from the source tree (JVM tests run from the module dir). */
final class TestData
{
    private static BgData cached;

    private TestData()
    {
    }

    static synchronized BgData load() throws IOException
    {
        if (cached == null)
        {
            File dir = new File("src/main/assets/" + BgData.ASSET_DIR);
            if (!dir.isDirectory())
            {
                dir = new File("bgtts/src/main/assets/" + BgData.ASSET_DIR);
            }
            final File base = dir;
            cached = BgData.load(name -> new FileInputStream(new File(base, name)));
        }
        return cached;
    }
}
