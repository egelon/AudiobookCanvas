package com.nimbusbg.npuspike;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The report on disk. The test's process adds a line and the screen's process reads the file, so nothing
 * measured is lost when the test's process dies.
 */
final class Report
{
    /** Its last line, when the test ended by itself. */
    static final String END = "(end)";

    private Report() { }

    private static File file(Context ctx) { return new File(ctx.getFilesDir(), "report.txt"); }

    private static File stopFile(Context ctx) { return new File(ctx.getFilesDir(), "stop"); }

    static void clear(Context ctx)
    {
        file(ctx).delete();
        stopFile(ctx).delete();
    }

    static synchronized void add(Context ctx, String line)
    {
        try (FileOutputStream out = new FileOutputStream(file(ctx), true))
        {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        catch (IOException e) { throw new IllegalStateException("the report could not be written", e); }
    }

    static String read(Context ctx)
    {
        try { return new String(Files.readAllBytes(file(ctx).toPath()), StandardCharsets.UTF_8); }
        catch (IOException e) { return ""; }
    }

    static void askToStop(Context ctx)
    {
        try { stopFile(ctx).createNewFile(); }
        catch (IOException e) { throw new IllegalStateException("the test could not be stopped", e); }
    }

    static boolean stopAsked(Context ctx) { return stopFile(ctx).exists(); }
}
