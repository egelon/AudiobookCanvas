package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

import okhttp3.OkHttpClient;

/**
 * Owns the on-device sound-generation model files (Stable Audio 3 small-sfx, run by
 * {@code :soundgen}'s {@code Sa3Engine}): where they live, whether they're installed, and the
 * one-time multi-file download (each file {@code .part} to SHA-256 verified to renamed). Same
 * shape and process-wide static state as {@link KittenModelRepository}; the generic
 * resumable-download machinery is {@link ResumableDownload}.
 *
 * <p>The download uses its OWN plain OkHttp client; never {@code OkHttpSingleton} (it would
 * attach the OpenAI key to a third-party host).</p>
 */
public class SoundGenModelRepository
{
    private static final String TAG = "SoundGenModel";

    /** One downloadable file: {@code url} is the full URL, {@code path} where it goes under the model dir. */
    static final class ModelFile
    {
        final String url;
        final String path;
        final long bytes;
        final String sha256;

        ModelFile(String url, String path, long bytes, String sha256)
        {
            this.url = url;
            this.path = path;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    public static final String MODEL_DIR_NAME = "sa3-sm-sfx-v1";
    private static final String MODELS_DIR = "sound_models";
    private static final String HF_BASE =
            "https://huggingface.co/stabilityai/stable-audio-3-optimized/resolve/30cb2644da54bfa63275d1bc7f1fa67fc718680f/tflite/";
    private static final String GITHUB_BASE =
            "https://raw.githubusercontent.com/Stability-AI/stable-audio-3/06e64184c8a07214453aae489d6d7cb464a8eca1/optimized/tflite/models/";

    /** The paths are {@code Sa3Engine.FILES}, in its order (JVM-tested); a new pin changes URL, bytes and SHA-256 together. */
    static final ModelFile[] FILES = {
            new ModelFile(GITHUB_BASE + "tokenizer.model", "tokenizer.model", 4_241_003L,
                    "61a7b147390c64585d6c3543dd6fc636906c9af3865a5548f27f31aee1d4c8e2"),
            new ModelFile(HF_BASE + "t5gemma/encoder_fp16.tflite", "t5gemma/encoder_fp16.tflite", 563_818_608L,
                    "8530d0b3e6b9b9dcf1239145c2a853fb749708eaddbb472ff8f0802b50059372"),
            new ModelFile(HF_BASE + "sa3-sm-sfx/dit_w8a8.tflite", "sa3-sm-sfx/dit_w8a8.tflite", 539_350_360L,
                    "d3f99409f446eff9a625768ba2ee09a2347ea90c4897c1662fbcd8837fae3045"),
            new ModelFile(HF_BASE + "same-s/dec_w8a8.tflite", "same-s/dec_w8a8.tflite", 94_092_016L,
                    "2fc31cdc42a54342233fb8c6da636565b1191d97002665e21812e981490434a6"),
    };

    /** The whole download, all files (the Settings resume dialog shows what is left of it). */
    public static final long TOTAL_BYTES = totalBytes();
    /** The models plus the XNNPACK weight caches the engine writes next to them on first load (about as large again). */
    static final long REQUIRED_FREE_BYTES = 3_000L * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 4;
    private static final String NOTICE_ASSET = "soundgen/NOTICE.txt";

    /** {@code INSTALLING} is never posted (nothing is unpacked); it keeps the installers' Settings rows alike. */
    public enum Status { MISSING, DOWNLOADING, PAUSED, INSTALLING, INSTALLED, ERROR }

    /** Immutable install-state snapshot; see {@link SupertonicModelRepository.State}. */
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

    public SoundGenModelRepository(Context context)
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
     * The app-internal install ({@code filesDir/sound_models/sa3-sm-sfx-v1}), else (dev) one pushed
     * to {@code <external files>/sound_models/sa3-sm-sfx-v1}; null if neither is complete. Complete
     * means every file at its pinned size, which is cheap enough to ask often (1.2 GB is never
     * re-hashed here; a download is hashed before its file gets its name).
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
        File external = ext == null ? null : new File(new File(ext, MODELS_DIR), MODEL_DIR_NAME);
        return isComplete(external) ? external : null;
    }

    public boolean isInstalled()
    {
        return getModelDir() != null;
    }

    /** Starts (or RESUMES) the download + install unless installed or already in progress. */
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

    /**
     * Deletes the app-internal install: the models, any partial download and the engine's
     * {@code *.xnnwc} weight caches next to them. A dev side-load is left alone. The generator is
     * asked to unload first ({@link SoundGenRepository#unloadBlocking}).
     */
    public void delete()
    {
        if (busy)
        {
            return;
        }
        downloadExecutor.execute(() -> {
            SoundGenRepository.unloadBlocking();
            deleteRecursively(internalModelDir());
            state.postValue(currentState());
        });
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

    /** Finished files count in full, the in-flight {@code .part} by its length. */
    private long progressBytes()
    {
        File dir = internalModelDir();
        long sum = 0;
        for (ModelFile f : FILES)
        {
            sum += isFileDone(dir, f) ? f.bytes : partialOf(dir, f).length();
        }
        return sum;
    }

    private int progressPercent()
    {
        return (int) Math.min(99, progressBytes() * 100 / TOTAL_BYTES);
    }

    private File internalModelDir()
    {
        return new File(new File(context.getFilesDir(), MODELS_DIR), MODEL_DIR_NAME);
    }

    // ---- download + install (downloadExecutor) ------------------------------------------

    private void downloadAndInstall() throws IOException
    {
        File dir = internalModelDir();
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            throw new IOException("cannot create " + dir);
        }
        if (dir.getUsableSpace() + progressBytes() < REQUIRED_FREE_BYTES)
        {
            throw new ResumableDownload.FatalDownloadException("not enough free storage (need ~3 GB)");
        }
        OkHttpClient client = ResumableDownload.newClient();
        for (ModelFile f : FILES)
        {
            if (isFileDone(dir, f))
            {
                continue;
            }
            // Everything else's bytes are constant while this one streams.
            final long others = progressBytes() - partialOf(dir, f).length();
            final AtomicLong last = new AtomicLong(-1);
            fetchInto(client, dir, f, done -> {
                int percent = (int) Math.min(99, (others + done) * 100 / TOTAL_BYTES);
                if (last.getAndSet(percent) != percent)
                {
                    state.postValue(new State(Status.DOWNLOADING, percent, null));
                }
            });
        }
        copyNotice(dir);
        if (!isComplete(dir))
        {
            throw new IOException("model files are incomplete after download");
        }
    }

    /**
     * Downloads (or resumes) one file to {@code <path>.part} under {@code dir}, verifies its
     * SHA-256 (a mismatch deletes the partial file and is fatal) and renames it into place.
     */
    static void fetchInto(OkHttpClient client, File dir, ModelFile f, @Nullable LongConsumer progress)
            throws IOException
    {
        File partial = partialOf(dir, f);
        File target = new File(dir, f.path);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
        {
            throw new IOException("cannot create " + parent);
        }
        ResumableDownload.fetch(client, f.url, partial, f.bytes, progress);
        ResumableDownload.verifySha256(partial, f.sha256);
        if (target.exists() && !target.delete() || !partial.renameTo(target))
        {
            throw new ResumableDownload.FatalDownloadException("could not move " + f.path + " into place");
        }
    }

    /** Best effort: the model is already complete, so a missing notice must not fail (or retry) the install. */
    private void copyNotice(File dir)
    {
        try (InputStream in = context.getAssets().open(NOTICE_ASSET);
             OutputStream out = new FileOutputStream(new File(dir, "NOTICE.txt")))
        {
            byte[] buf = new byte[8 * 1024];
            int n;
            while ((n = in.read(buf)) > 0)
            {
                out.write(buf, 0, n);
            }
        }
        catch (IOException e)
        {
            Log.w(TAG, "could not copy " + NOTICE_ASSET + "; continuing", e);
        }
    }

    // ---- pure helpers (JVM-tested) -------------------------------------------------------

    /** Complete = every pinned file present at its exact size. */
    static boolean isComplete(@Nullable File dir)
    {
        return isComplete(dir, FILES);
    }

    static boolean isComplete(@Nullable File dir, ModelFile[] files)
    {
        if (dir == null || !dir.isDirectory())
        {
            return false;
        }
        for (ModelFile f : files)
        {
            if (!isFileDone(dir, f))
            {
                return false;
            }
        }
        return true;
    }

    private static boolean isFileDone(File dir, ModelFile f)
    {
        File file = new File(dir, f.path);
        return file.isFile() && file.length() == f.bytes;
    }

    private static File partialOf(File dir, ModelFile f)
    {
        return new File(dir, f.path + ".part");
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

    static void deleteRecursively(@NonNull File f)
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
