package com.nimbusbg.audiobookcanvas.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A small add-on (LoRA, about 30 MB) for the on-device analysis model: it changes the model for ONE pass of the
 * extraction chain and is switched on only for that pass's requests. It is a {@code .gguf} like the model and lives
 * in the same folder ({@link LocalModelFiles}); what it is stands in the file itself, never in its name:
 * <ul>
 *   <li>{@code general.type = "adapter"}: an add-on, not a model;</li>
 *   <li>{@code adapter.lora.task_name}: the pass it is for, exactly as the chain names it (e.g. {@code timing});</li>
 *   <li>{@code adapter.base.tail_sha256}: the model file it was trained on ({@link #fingerprint}). An add-on loads
 *       on any model whose layers have the same shapes and then only does harm, so this must match.</li>
 * </ul>
 * So a new add-on needs no change in the app. Pure file reading, JVM-tested.
 */
public final class ModelAddOn
{
    private static final String KEY_TYPE = "general.type";
    private static final String KEY_PASS = "adapter.lora.task_name";
    private static final String KEY_BASE = "adapter.base.tail_sha256";
    private static final int TAIL_BYTES = 1024 * 1024;
    private static final int MAX_STRING = 64 * 1024;
    private static final int GGUF_STRING = 8;
    /** Bytes of each GGUF value type by its number; 0 = string or array. */
    private static final int[] SIZES = {1, 1, 2, 2, 4, 4, 4, 1, 0, 0, 8, 8, 8};

    public final File file;
    /** The chain's name of the pass, empty when the file does not say (the add-on is then never used). */
    public final String pass;
    private final String base;

    private ModelAddOn(File file, String pass, String base)
    {
        this.file = file;
        this.pass = pass;
        this.base = base;
    }

    /** The add-on in {@code gguf}, or null when it is a model (or no GGUF, or cannot be read). */
    @Nullable
    public static ModelAddOn read(@NonNull File gguf)
    {
        String type = null, pass = "", base = "";
        try (RandomAccessFile in = new RandomAccessFile(gguf, "r"))
        {
            if (in.readInt() != 0x47475546) { return null; }   // "GGUF"
            in.skipBytes(4 + 8);   // version, number of tensors
            long entries = number(in, 8);
            for (long i = 0; i < entries; i++)
            {
                String key = string(in);
                // What a file is stands first; a model's long lists (its vocabulary) come after and are not read.
                if (!key.startsWith("general.") && !key.startsWith("adapter.")) { break; }
                int kind = (int) number(in, 4);
                if (kind == GGUF_STRING)
                {
                    String value = string(in);
                    if (KEY_TYPE.equals(key)) { type = value; }
                    else if (KEY_PASS.equals(key)) { pass = value; }
                    else if (KEY_BASE.equals(key)) { base = value; }
                }
                else if (kind >= 0 && kind < SIZES.length && SIZES[kind] > 0)
                {
                    in.skipBytes(SIZES[kind]);
                }
                else
                {
                    break;   // a list
                }
            }
        }
        catch (IOException e)
        {
            return null;
        }
        return "adapter".equals(type) ? new ModelAddOn(gguf, pass, base) : null;
    }

    /** SHA-256 of the file's last 1 MB: its last layer's weights, which differ between any two trainings. */
    @NonNull
    public static String fingerprint(@NonNull File model) throws IOException
    {
        try (RandomAccessFile in = new RandomAccessFile(model, "r"))
        {
            byte[] tail = new byte[(int) Math.min(TAIL_BYTES, in.length())];
            in.seek(in.length() - tail.length);
            in.readFully(tail);
            StringBuilder hex = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(tail)) { hex.append(String.format("%02x", b)); }
            return hex.toString();
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IOException(e);
        }
    }

    /**
     * The add-ons among {@code files} that belong to {@code model}, by pass. Of two for the same pass the one added
     * last is used. Empty when the model cannot be read.
     */
    @NonNull
    public static Map<String, File> forModel(@NonNull List<File> files, @Nullable File model)
    {
        Map<String, File> byPass = new TreeMap<>();
        String fingerprint = null;
        for (File f : files)
        {
            ModelAddOn addOn = model == null ? null : read(f);
            if (addOn == null || addOn.pass.isEmpty()) { continue; }
            try
            {
                if (fingerprint == null) { fingerprint = fingerprint(model); }
            }
            catch (IOException e)
            {
                return byPass;
            }
            File other = byPass.get(addOn.pass);
            if (fingerprint.equals(addOn.base) && (other == null || f.lastModified() > other.lastModified()))
            {
                byPass.put(addOn.pass, f);
            }
        }
        return byPass;
    }

    private static String string(RandomAccessFile in) throws IOException
    {
        long length = number(in, 8);
        if (length < 0 || length > MAX_STRING) { throw new IOException("not a GGUF string"); }
        byte[] bytes = new byte[(int) length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** GGUF numbers are little-endian. */
    private static long number(RandomAccessFile in, int bytes) throws IOException
    {
        long value = 0;
        for (int i = 0; i < bytes; i++) { value |= (long) in.readUnsignedByte() << (8 * i); }
        return value;
    }
}
