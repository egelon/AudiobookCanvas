package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


/**
 * Owns the on-device Supertonic 3 model files: where they live, whether they're installed,
 * and the one-time download → SHA-256 verify → unpack → atomic install.
 *
 * <p><b>Resumable:</b> the partial archive persists in {@code filesDir/tts_models/} across
 * failures and process death; the next attempt asks for the rest with an HTTP
 * {@code Range} request (falling back to a fresh download if the server ignores it). A
 * dropped connection auto-retries a few times with backoff before giving up as
 * {@link Status#ERROR}; tapping again resumes from the same byte. Only a checksum mismatch
 * discards the partial file.</p>
 *
 * <p>Download state is PROCESS-WIDE (static executor + static LiveData) on purpose: a
 * ~130 MB download started from Settings must survive the screen/ViewModel being destroyed,
 * and a second tap while one is running is a no-op.</p>
 *
 * <p>The download uses its OWN plain OkHttp client — never {@code OkHttpSingleton}'s GPT
 * client (body-logging interceptor) or its request builders (they attach the OpenAI key,
 * which must never be sent to a third-party host).</p>
 */
public class SupertonicModelRepository
{
    private static final String TAG = "SupertonicModel";

    /** sherpa-onnx's int8 repack of Supertonic 3; also the unpacked folder's name. */
    public static final String BUNDLE = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11";
    static final String DOWNLOAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" + BUNDLE + ".tar.bz2";
    static final String SHA256 = "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427";
    /** Archive size, for progress when the server sends no Content-Length. */
    public static final long DOWNLOAD_BYTES = 128_774_318L;
    /** Archive + unpacked files must fit side by side during install. */
    private static final long REQUIRED_FREE_BYTES = 300L * 1024 * 1024;
    /** Attempts per tap; transient failures in between wait 2 s, 4 s, 8 s and resume. */
    private static final int MAX_ATTEMPTS = 4;
    private static final String PARTIAL_ARCHIVE = ".download.tar.bz2";

    static final String[] REQUIRED_FILES = {
            "duration_predictor.int8.onnx", "text_encoder.int8.onnx",
            "vector_estimator.int8.onnx", "vocoder.int8.onnx",
            "tts.json", "unicode_indexer.bin", "voice.bin"};

    /**
     * PAUSED = not installed but a partial download exists (resumable); ERROR = the last
     * attempt gave up ({@code percent} is how far the partial file got, 0 = nothing kept).
     */
    public enum Status { MISSING, DOWNLOADING, PAUSED, INSTALLING, INSTALLED, ERROR }

    /**
     * Immutable snapshot of the model's install state. {@code percent} is the downloaded
     * share for DOWNLOADING / PAUSED / ERROR; {@code detail} is the error, or "retrying"
     * while DOWNLOADING waits to auto-resume.
     */
    public static final class State
    {
        public final Status status;
        public final int percent;
        @Nullable
        public final String detail;

        State(Status status, int percent, @Nullable String detail)
        {
            this.status = status;
            this.percent = percent;
            this.detail = detail;
        }
    }

    private static final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor();
    private static final MutableLiveData<State> state = new MutableLiveData<>();
    private static volatile boolean busy;

    private final Context context;

    public SupertonicModelRepository(Context context)
    {
        this.context = context.getApplicationContext();
        if (!busy)
        {
            state.postValue(currentState());
        }
    }

    public LiveData<State> getState()
    {
        return state;
    }

    /**
     * The installed model folder: the app-internal install, else (dev convenience) a bundle
     * pushed by hand to {@code <external files>/tts_models/}; null when neither is complete.
     */
    @Nullable
    public File getModelDir()
    {
        File internal = internalModelDir();
        if (isComplete(internal))
        {
            return internal;
        }
        File ext = context.getExternalFilesDir(null);
        File external = ext == null ? null : new File(new File(ext, "tts_models"), BUNDLE);
        return external != null && isComplete(external) ? external : null;
    }

    public boolean isInstalled()
    {
        return getModelDir() != null;
    }

    /**
     * Starts (or RESUMES, if a partial archive exists) the download + install unless it's
     * already installed or in progress.
     */
    public void download()
    {
        if (busy || isInstalled())
        {
            return;
        }
        busy = true;
        state.postValue(new State(Status.DOWNLOADING, partialPercent(), null));
        downloadExecutor.execute(() -> {
            try
            {
                for (int attempt = 1; ; attempt++)
                {
                    try
                    {
                        downloadAndInstall();
                        break;
                    }
                    catch (ResumableDownload.FatalDownloadException e)
                    {
                        throw e;
                    }
                    catch (IOException e)
                    {
                        if (attempt >= MAX_ATTEMPTS)
                        {
                            throw e;
                        }
                        Log.w(TAG, "download attempt " + attempt + " failed, resuming: " + e);
                        state.postValue(new State(Status.DOWNLOADING, partialPercent(), "retrying"));
                        Thread.sleep(2000L << (attempt - 1));
                    }
                }
                state.postValue(new State(Status.INSTALLED, 100, null));
            }
            catch (Exception e)
            {
                Log.e(TAG, "model install failed", e);
                state.postValue(new State(Status.ERROR, partialPercent(), e.getMessage()));
            }
            finally
            {
                busy = false;
            }
        });
    }

    /** Releases the loaded engine, then deletes the app-internal install (and any partial download). */
    public void delete()
    {
        if (busy)
        {
            return;
        }
        LocalTtsRepository.releaseEngine(() -> downloadExecutor.execute(() -> {
            deleteRecursively(internalModelDir());
            //noinspection ResultOfMethodCallIgnored
            partialArchive().delete();
            state.postValue(currentState());
        }));
    }

    private State currentState()
    {
        if (isInstalled())
        {
            return new State(Status.INSTALLED, 100, null);
        }
        return partialArchive().length() > 0
                ? new State(Status.PAUSED, partialPercent(), null)
                : new State(Status.MISSING, 0, null);
    }

    private File partialArchive()
    {
        return new File(modelsRoot(), PARTIAL_ARCHIVE);
    }

    private int partialPercent()
    {
        return (int) Math.min(99, partialArchive().length() * 100 / DOWNLOAD_BYTES);
    }

    private File modelsRoot()
    {
        return new File(context.getFilesDir(), "tts_models");
    }

    private File internalModelDir()
    {
        return new File(modelsRoot(), BUNDLE);
    }

    // ---- download + install (downloadExecutor) ------------------------------------------

    private void downloadAndInstall() throws IOException
    {
        File root = modelsRoot();
        if (!root.isDirectory() && !root.mkdirs())
        {
            throw new IOException("cannot create " + root);
        }
        File archive = partialArchive();
        if (root.getUsableSpace() + archive.length() < REQUIRED_FREE_BYTES)
        {
            throw new ResumableDownload.FatalDownloadException("not enough free storage (need ~300 MB)");
        }
        File staging = new File(root, ".staging");
        deleteRecursively(staging);
        try
        {
            ResumableDownload.fetch(ResumableDownload.newClient(), DOWNLOAD_URL, archive, DOWNLOAD_BYTES,
                    new java.util.function.LongConsumer()
                    {
                        private int lastPercent = -1;

                        @Override
                        public void accept(long done)
                        {
                            int percent = (int) Math.min(99, done * 100 / DOWNLOAD_BYTES);
                            if (percent != lastPercent)
                            {
                                lastPercent = percent;
                                state.postValue(new State(Status.DOWNLOADING, percent, null));
                            }
                        }
                    });
            ResumableDownload.verifySha256(archive, SHA256);
            state.postValue(new State(Status.INSTALLING, 100, null));
            try (InputStream in = new FileInputStream(archive))
            {
                extractTarBz2(in, staging);
            }
            File unpacked = new File(staging, BUNDLE);
            if (!isComplete(unpacked))
            {
                throw new IOException("archive is missing model files");
            }
            File target = internalModelDir();
            deleteRecursively(target);
            if (!unpacked.renameTo(target))
            {
                throw new ResumableDownload.FatalDownloadException("could not move model into place");
            }
            // Installed: the archive has served its purpose. On ANY earlier failure it is
            // kept so the next attempt resumes instead of starting over.
            //noinspection ResultOfMethodCallIgnored
            archive.delete();
        }
        finally
        {
            deleteRecursively(staging);
        }
    }

    // ---- pure helpers (JVM-tested) -------------------------------------------------------

    /**
     * Unpacks a {@code .tar.bz2} stream into {@code destDir}. Only regular files and folders
     * are written; any entry that would land outside {@code destDir} ({@code ..}, absolute
     * paths) or is a link/device fails the whole unpack.
     */
    static void extractTarBz2(InputStream raw, File destDir) throws IOException
    {
        if (!destDir.isDirectory() && !destDir.mkdirs())
        {
            throw new IOException("cannot create " + destDir);
        }
        String destPath = destDir.getCanonicalPath() + File.separator;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new BZip2CompressorInputStream(new BufferedInputStream(raw))))
        {
            TarArchiveEntry entry;
            byte[] buf = new byte[64 * 1024];
            while ((entry = tar.getNextEntry()) != null)
            {
                File out = new File(destDir, entry.getName());
                if (!out.getCanonicalPath().startsWith(destPath))
                {
                    throw new IOException("unsafe archive entry: " + entry.getName());
                }
                if (entry.isDirectory())
                {
                    if (!out.isDirectory() && !out.mkdirs())
                    {
                        throw new IOException("cannot create " + out);
                    }
                    continue;
                }
                // isFile() alone is lenient (true for symlink entries too) — reject explicitly.
                if (entry.isSymbolicLink() || entry.isLink() || entry.isCharacterDevice()
                        || entry.isBlockDevice() || entry.isFIFO() || !entry.isFile())
                {
                    throw new IOException("unsupported archive entry: " + entry.getName());
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                {
                    throw new IOException("cannot create " + parent);
                }
                try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out)))
                {
                    int n;
                    while ((n = tar.read(buf)) > 0)
                    {
                        os.write(buf, 0, n);
                    }
                }
            }
        }
    }

    static boolean isComplete(@Nullable File dir)
    {
        if (dir == null || !dir.isDirectory())
        {
            return false;
        }
        for (String name : REQUIRED_FILES)
        {
            File f = new File(dir, name);
            if (!f.isFile() || f.length() == 0)
            {
                return false;
            }
        }
        return true;
    }

    private static void deleteRecursively(@NonNull File f)
    {
        File[] children = f.listFiles();
        if (children != null)
        {
            for (File c : children)
            {
                deleteRecursively(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
