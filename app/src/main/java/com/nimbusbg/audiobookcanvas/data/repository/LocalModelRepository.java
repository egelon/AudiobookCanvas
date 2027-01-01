package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LocalModelCheck;
import com.nimbusbg.audiobookcanvas.util.LocalModelFiles;
import com.nimbusbg.audiobookcanvas.util.ModelAddOn;
import com.nimbusbg.audiobookcanvas.util.UriDisplayName;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/**
 * Adds an on-device analysis model from a file on the phone (Settings → "On-device model file"): copies the
 * picked document into {@link LocalModelFiles#dir} and makes it the model in use. It must be a copy: the engine
 * maps the file by its path, and a picked document has none. An add-on ({@link ModelAddOn}) is added the same way
 * and leaves the model in use as it is.
 *
 * <p>Process-wide state like the model downloaders ({@link KittenModelRepository}), so a copy goes on and stays
 * visible when the screen is left or rebuilt. A copy is written as {@code .part} and renamed when complete, so
 * an interrupted one is never taken for a model; the next copy removes it.</p>
 */
public class LocalModelRepository
{
    private static final String TAG = "LocalModel";
    private static final String PART = ".part";
    private static final byte[] MAGIC = {'G', 'G', 'U', 'F'};
    /** Left free on the phone beside the copy. */
    private static final long SPARE_BYTES = 300L * 1024 * 1024;

    public enum Status { IDLE, COPYING, ADDED, ADD_ON_ADDED, ERROR }

    /** Immutable snapshot of the copy. */
    public static final class State
    {
        public final Status status;
        public final int percent;
        /** ADDED, ADD_ON_ADDED: the file's name. ERROR: what went wrong. */
        @Nullable
        public final String detail;

        State(Status status, int percent, @Nullable String detail)
        {
            this.status = status;
            this.percent = percent;
            this.detail = detail;
        }
    }

    private static final ExecutorService copyExecutor = Executors.newSingleThreadExecutor();
    private static final MutableLiveData<State> state = new MutableLiveData<>(new State(Status.IDLE, 0, null));
    private static volatile boolean busy;

    private final Context context;

    public LocalModelRepository(Context context)
    {
        this.context = context.getApplicationContext();
    }

    public LiveData<State> getState()
    {
        return state;
    }

    /** Uses a file that is already there ({@code null} = the default rule) and forgets the last copy's outcome. Main thread. */
    public void choose(@Nullable String fileName)
    {
        LlmProviderPreferences.setLocalModel(context, fileName);
        if (!busy) { state.setValue(new State(Status.IDLE, 0, null)); }
    }

    /** Copies the picked document (a model or an add-on) and uses it from the next chunk on. Ignored while a copy runs. Main thread. */
    public void add(@NonNull Uri document)
    {
        if (busy) { return; }
        busy = true;
        state.setValue(new State(Status.COPYING, 0, null));   // set, not posted: a fast copy's result must not swallow it
        copyExecutor.execute(() ->
        {
            State result;
            try
            {
                String name = LocalModelFiles.fileNameFor(
                        UriDisplayName.query(context.getContentResolver(), document));
                File dir = LocalModelFiles.dir(context);
                if (dir == null) { throw new IOException("the phone's storage is not available"); }
                ParcelFileDescriptor source = context.getContentResolver().openFileDescriptor(document, "r");
                if (source == null) { throw new IOException("the file cannot be opened"); }
                long bytes = source.getStatSize();   // -1 when the provider does not know it
                try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(source))
                {
                    copy(in, bytes, dir, name, percent -> state.postValue(new State(Status.COPYING, percent, null)));
                }
                boolean addOn = ModelAddOn.read(new File(dir, name)) != null;
                if (!addOn) { LlmProviderPreferences.setLocalModel(context, name); }
                result = new State(addOn ? Status.ADD_ON_ADDED : Status.ADDED, 100, name);
            }
            catch (IOException | RuntimeException e)   // SecurityException: the document may no longer be read
            {
                Log.e(TAG, "adding a model failed", e);
                result = new State(Status.ERROR, 0, e.getMessage());
            }
            busy = false;
            state.postValue(result);
        });
    }

    /**
     * Writes {@code in} to {@code dir/name}, replacing a file of that name only once the copy is complete.
     * Refuses anything but a GGUF, a source that ends before {@code bytes} (when known, i.e. above 0), and a
     * phone without the space.
     */
    static void copy(InputStream in, long bytes, File dir, String name, IntConsumer onPercent) throws IOException
    {
        if (!dir.isDirectory() && !dir.mkdirs()) { throw new IOException("cannot create " + dir); }
        File[] unfinished = dir.listFiles((d, n) -> n.endsWith(".gguf" + PART));
        if (unfinished != null)
        {
            for (File f : unfinished)
            {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        if (bytes > 0 && dir.getUsableSpace() < bytes + SPARE_BYTES)
        {
            throw new IOException("not enough free storage (need " + LocalModelCheck.gb(bytes + SPARE_BYTES) + ")");
        }
        File part = new File(dir, name + PART);
        boolean complete = false;
        try
        {
            try (FileOutputStream out = new FileOutputStream(part))
            {
                byte[] buffer = new byte[1024 * 1024];
                long done = 0;
                int percent = -1;
                int magic = 0;
                for (int n; (n = in.read(buffer)) > 0; )
                {
                    for (int i = 0; i < n && magic < MAGIC.length; i++, magic++)
                    {
                        if (buffer[i] != MAGIC[magic]) { throw new IOException("this is not a .gguf model file"); }
                    }
                    out.write(buffer, 0, n);
                    done += n;
                    int now = bytes > 0 ? (int) Math.min(99, done * 100 / bytes) : 0;
                    if (now != percent)
                    {
                        percent = now;
                        onPercent.accept(now);
                    }
                }
                if (magic < MAGIC.length) { throw new IOException("this is not a .gguf model file"); }
                if (bytes > 0 && done != bytes) { throw new IOException("the file could not be read to its end"); }
                out.getFD().sync();
            }
            if (!part.renameTo(new File(dir, name))) { throw new IOException("could not move " + name + " into place"); }
            complete = true;
        }
        finally
        {
            if (!complete)
            {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }
}
