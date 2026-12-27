package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.bgtts.BgTtsEngine;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.OkHttpClient;

/**
 * Owns the on-device Bulgarian voice model (bgmtts2 0.4.1, three ONNX graphs): where it lives, whether
 * it is installed, and the one-time multi-file download (each file {@code .part} → SHA-256 verified →
 * renamed; finished files are skipped on resume). Same public surface and process-wide static state as
 * {@link KittenModelRepository}; the resumable-download machinery is {@link ResumableDownload}.
 *
 * <p>The download uses its OWN plain OkHttp client, never {@code OkHttpSingleton} (it would attach the
 * OpenAI key to a third-party host). The frontend's word tables are not downloaded: they ship inside
 * the {@code :bgtts} module.</p>
 */
public class BgTtsModelRepository
{
    private static final String TAG = "BgTtsModel";

    /** One downloadable file, {@code fileName} both upstream and on disk. */
    static final class ModelFile
    {
        /** At the pinned revision. */
        final String url;
        /** At the repo's current revision, for when the pinned one is gone. */
        final String fallbackUrl;
        final String fileName;
        final long bytes;
        final String sha256;

        ModelFile(String fileName, long bytes, String sha256)
        {
            this.url = HF_REPO + HF_REVISION + "/" + fileName;
            this.fallbackUrl = HF_REPO + "main/" + fileName;
            this.fileName = fileName;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    public static final String MODEL_DIR_NAME = "bgmtts2-0.4.1";
    private static final String HF_REPO = "https://huggingface.co/monydochev/bgmtts2/resolve/";
    /**
     * Upstream squashes the repo's history on release, so this revision can vanish (404). The
     * download then takes the same file from {@code main}; its SHA-256 decides either way.
     */
    private static final String HF_REVISION = "b5385e1f0ed732bcff7d3172445de6f0f3650787";

    /** Pins. Their names must stay {@code BgTtsEngine.MODEL_FILES} (JVM-tested). */
    static final ModelFile[] FILES = {
            new ModelFile("text.onnx", 7_832_219L,
                    "b142c5e6d345ea62fd8f7e3773a36f14c9fdfbf58e57679345b3d979cf6e7a2d"),
            new ModelFile("decoder.onnx", 37_139_846L,
                    "4c12ed692698bbd3beec27059e1a59f02a3d9e0f3b53b6cad4d0820da3d57e39"),
            new ModelFile("stress_small.onnx", 18_430_612L,
                    "608529df8a9050bb18e2c2ba586b0d5bc7aa095ad91cf0c470b20d3cfef6f5c8"),
    };

    /** The download size in bytes (about 63 MB), for the Settings row. */
    public static final long DOWNLOAD_BYTES = totalBytes();
    private static final long REQUIRED_FREE_BYTES = 150L * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 4;

    public enum Status { MISSING, DOWNLOADING, PAUSED, INSTALLED, ERROR }

    /** Immutable install-state snapshot. */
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

    public BgTtsModelRepository(Context context)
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

    /** The app-internal install, else (dev) one pushed to {@code <external files>/bg_tts_models/}; null if neither is complete. */
    @Nullable
    public File getModelDir()
    {
        File internal = internalModelDir();
        if (isComplete(internal))
        {
            return internal;
        }
        File ext = context.getExternalFilesDir(null);
        File external = ext == null ? null : new File(new File(ext, "bg_tts_models"), MODEL_DIR_NAME);
        return external != null && isComplete(external) ? external : null;
    }

    public boolean isInstalled()
    {
        return getModelDir() != null;
    }

    /** Starts (or RESUMES) the download unless installed or already in progress. */
    public void download()
    {
        if (busy || isInstalled())
        {
            return;
        }
        busy = true;
        state.postValue(new State(Status.DOWNLOADING, progressPercent(), null));
        downloadExecutor.execute(() -> {
            try
            {
                for (int attempt = 1; ; attempt++)
                {
                    try
                    {
                        downloadAll();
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
                        state.postValue(new State(Status.DOWNLOADING, progressPercent(), "retrying"));
                        Thread.sleep(2000L << (attempt - 1));
                    }
                }
                state.postValue(new State(Status.INSTALLED, 100, null));
            }
            catch (Exception e)
            {
                Log.e(TAG, "model install failed", e);
                state.postValue(new State(Status.ERROR, progressPercent(), e.getMessage()));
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
        BgTtsRepository.releaseEngine(() -> downloadExecutor.execute(() -> {
            deleteRecursively(internalModelDir());
            state.postValue(currentState());
        }));
    }

    // ---- state ---------------------------------------------------------------------------

    private State currentState()
    {
        if (isInstalled())
        {
            return new State(Status.INSTALLED, 100, null);
        }
        return progressBytes() > 0
                ? new State(Status.PAUSED, progressPercent(), null)
                : new State(Status.MISSING, 0, null);
    }

    /** Finished files count in full, a {@code .part} by its length. */
    private long progressBytes()
    {
        File dir = internalModelDir();
        long sum = 0;
        for (ModelFile f : FILES)
        {
            sum += isFileDone(dir, f) ? f.bytes : new File(dir, f.fileName + ".part").length();
        }
        return sum;
    }

    private int progressPercent()
    {
        return (int) Math.min(99, progressBytes() * 100 / DOWNLOAD_BYTES);
    }

    private static boolean isFileDone(File dir, ModelFile f)
    {
        File file = new File(dir, f.fileName);
        return file.isFile() && file.length() == f.bytes;
    }

    private File internalModelDir()
    {
        return new File(new File(context.getFilesDir(), "bg_tts_models"), MODEL_DIR_NAME);
    }

    // ---- download (downloadExecutor) ------------------------------------------------------

    private void downloadAll() throws IOException
    {
        File dir = internalModelDir();
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            throw new IOException("cannot create " + dir);
        }
        if (dir.getUsableSpace() + progressBytes() < REQUIRED_FREE_BYTES)
        {
            throw new ResumableDownload.FatalDownloadException("not enough free storage (need ~150 MB)");
        }
        OkHttpClient client = ResumableDownload.newClient();
        for (ModelFile f : FILES)
        {
            if (isFileDone(dir, f))
            {
                continue;
            }
            File partial = new File(dir, f.fileName + ".part");
            File target = new File(dir, f.fileName);
            final long others = progressBytes() - partial.length();
            final AtomicLong last = new AtomicLong(-1);
            ResumableDownload.fetchWithFallback(client, f.url, f.fallbackUrl, partial, f.bytes, done -> {
                int percent = (int) Math.min(99, (others + done) * 100 / DOWNLOAD_BYTES);
                if (last.getAndSet(percent) != percent)
                {
                    state.postValue(new State(Status.DOWNLOADING, percent, null));
                }
            });
            ResumableDownload.verifySha256(partial, f.sha256);   // deletes on mismatch
            if (target.exists() && !target.delete() || !partial.renameTo(target))
            {
                throw new ResumableDownload.FatalDownloadException("could not move " + f.fileName + " into place");
            }
        }
        if (!isComplete(dir))
        {
            throw new IOException("model files are incomplete after download");
        }
    }

    // ---- pure helpers (JVM-tested) -------------------------------------------------------

    /**
     * Complete = every pinned file at its exact size (no re-hash: asked often; the download verified
     * each file before renaming it into place). Implies {@link BgTtsEngine#looksLikeModelDir}.
     */
    static boolean isComplete(@Nullable File dir)
    {
        if (dir == null || !dir.isDirectory())
        {
            return false;
        }
        for (ModelFile f : FILES)
        {
            if (!isFileDone(dir, f))
            {
                return false;
            }
        }
        return BgTtsEngine.looksLikeModelDir(dir);
    }

    private static long totalBytes()
    {
        long sum = 0;
        for (ModelFile f : FILES)
        {
            sum += f.bytes;
        }
        return sum;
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
