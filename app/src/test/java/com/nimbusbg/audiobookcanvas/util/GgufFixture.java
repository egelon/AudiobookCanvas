package com.nimbusbg.audiobookcanvas.util;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Writes small GGUF files with a real header, for the tests of the on-device model's files. */
public final class GgufFixture
{
    private final ByteArrayOutputStream entries = new ByteArrayOutputStream();
    private int count;

    public static File model(File file, String weights) throws IOException
    {
        return new GgufFixture().text("general.architecture", "gemma4").text("general.type", "model")
                .decimal("general.sampling.temp", 1f).write(file, weights);
    }

    /** An add-on for {@code pass}, made for the model file {@code base}. */
    public static File addOn(File file, String pass, File base) throws IOException
    {
        return new GgufFixture().text("general.architecture", "gemma4").text("general.type", "adapter")
                .text("adapter.type", "lora").decimal("adapter.lora.alpha", 32f)
                .text("adapter.lora.task_name", pass)
                .text("adapter.base.tail_sha256", ModelAddOn.fingerprint(base)).write(file, "low-rank tables");
    }

    public GgufFixture text(String key, String value)
    {
        entry(key, 8);
        string(value);
        return this;
    }

    public GgufFixture decimal(String key, float value)
    {
        entry(key, 6);
        bytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array());
        return this;
    }

    /** A list of texts, like a model's vocabulary. */
    public GgufFixture list(String key, String... values)
    {
        entry(key, 9);
        number(8, 4);
        number(values.length, 8);
        for (String v : values) { string(v); }
        return this;
    }

    public File write(File file, String weights) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("GGUF".getBytes(StandardCharsets.US_ASCII));
        out.write(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).putInt(3).putLong(0).putLong(count).array());
        entries.writeTo(out);
        out.write(weights.getBytes(StandardCharsets.UTF_8));
        Files.write(file.toPath(), out.toByteArray());
        return file;
    }

    private void entry(String key, int kind)
    {
        count++;
        string(key);
        number(kind, 4);
    }

    private void string(String s)
    {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        number(b.length, 8);
        bytes(b);
    }

    private void number(long value, int size)
    {
        for (int i = 0; i < size; i++) { entries.write((int) (value >> (8 * i))); }
    }

    private void bytes(byte[] b)
    {
        entries.write(b, 0, b.length);
    }
}
