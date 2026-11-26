package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.kittentts.KittenEngine;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.OkHttpClient;

/**
 * Owns the on-device KittenTTS 2 model files: where they live, whether they're installed, and
 * the one-time multi-file download (each file {@code .part} to SHA-256 verified to renamed) plus
 * the voices split. Same shape and process-wide static state as {@link SupertonicModelRepository};
 * the generic resumable-download machinery is {@link ResumableDownload}.
 *
 * <p>The download uses its OWN plain OkHttp client; never {@code OkHttpSingleton} (it would
 * attach the OpenAI key to a third-party host).</p>
 */
public class KittenModelRepository
{
    private static final String TAG = "KittenModel";

    /** One downloadable file: {@code url} is the full URL, {@code fileName} the name on disk. */
    static final class ModelFile
    {
        final String url;
        final String fileName;
        final long bytes;
        final String sha256;

        ModelFile(String url, String fileName, long bytes, String sha256)
        {
            this.url = url;
            this.fileName = fileName;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    public static final String MODEL_DIR_NAME = "kitten-tts-2";
    private static final String HF_BASE =
            "https://huggingface.co/KittenML/kitten-tts-2/resolve/c93cb7c271baa51d9ae8204d5277988906f235a2/";

    // Decoder (ruling R2: provisional values until the final task; the URL stays empty until hosted).
    public static final long DECODER_BYTES = 177_192_741L;
    public static final String DECODER_SHA256 = "1742293928cebff9a242be59eb0e3416e923e44a308cc3aac949f56354719d5c";
    public static final String DECODER_URL = "";

    static final String VOICES_JSON = "voices.json";
    static final String VOICES_DIR = "voices";

    static final ModelFile[] FILES = {
            new ModelFile(HF_BASE + "config.json", "config.json", 2_435L,
                    "1b9ec1e0fe936b6233c0f25a984af52b1860f1704a7ad725f1d6aaa114a52599"),
            new ModelFile(HF_BASE + "cpp/model-tq2_1.gguf", "model-tq2_1.gguf", 1_029_076_832L,
                    "c6ad7ee1dbda3fd7a2b3dc3b8b1689f4687f761b7bd6509569b5592f543548f7"),
            new ModelFile(HF_BASE + "cpp/student_w4/voices.json", VOICES_JSON, 41_084_348L,
                    "5aa77686471a5fedfb6452322bce06d8bfdec8af33329aa24f450b9d71918d8b"),
            new ModelFile(HF_BASE + "LICENSE.md", "LICENSE.md", 12_462L,
                    "3be75a42ccf71515b18094f116a2f271ac599334fed980ede7021b4636d01212"),
            new ModelFile(DECODER_URL, "decoder.onnx", DECODER_BYTES, DECODER_SHA256),
    };

    private static final long TOTAL_BYTES = totalBytes();
    private static final long REQUIRED_FREE_BYTES = 2_600L * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 4;
    private static final String NOTICE_ASSET = "kitten/NOTICE.txt";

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

    public KittenModelRepository(Context context)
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

    /** The app-internal install, else (dev) one pushed to {@code <external files>/kitten_models/}; null if neither is complete. */
    @Nullable
    public File getModelDir()
    {
        File internal = internalModelDir();
        if (isComplete(internal))
        {
            return internal;
        }
        File ext = context.getExternalFilesDir(null);
        File external = ext == null ? null : new File(new File(ext, "kitten_models"), MODEL_DIR_NAME);
        return external != null && isComplete(external) ? external : null;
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
        State notConfigured = notConfiguredState(DECODER_URL);
        if (notConfigured != null)
        {
            state.postValue(notConfigured);
            return;
        }
        busy = true;
        state.postValue(new State(Status.DOWNLOADING, progressPercent(0), null));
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
                        state.postValue(new State(Status.DOWNLOADING, progressPercent(0), "retrying"));
                        Thread.sleep(2000L << (attempt - 1));
                    }
                }
                state.postValue(new State(Status.INSTALLED, 100, null));
            }
            catch (Exception e)
            {
                Log.e(TAG, "model install failed", e);
                state.postValue(new State(Status.ERROR, progressPercent(0), e.getMessage()));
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
        KittenTtsRepository.releaseEngine(() -> downloadExecutor.execute(() -> {
            deleteRecursively(internalModelDir());
            state.postValue(currentState());
        }));
    }

    // ---- state ---------------------------------------------------------------------------

    /** Non-null when the decoder URL is empty: the download can't even start. */
    @Nullable
    static State notConfiguredState(String decoderUrl)
    {
        return decoderUrl == null || decoderUrl.isEmpty()
                ? new State(Status.ERROR, 0, "Kitten decoder download is not configured yet")
                : null;
    }

    private State currentState()
    {
        if (isInstalled())
        {
            return new State(Status.INSTALLED, 100, null);
        }
        return progressBytes(0) > 0
                ? new State(Status.PAUSED, progressPercent(0), null)
                : new State(Status.MISSING, 0, null);
    }

    /** Finished files count in full, the in-flight {@code .part} by its length (+ {@code inFlight} override). */
    private long progressBytes(long inFlight)
    {
        File dir = internalModelDir();
        long sum = 0;
        for (ModelFile f : FILES)
        {
            if (isFileDone(dir, f))
            {
                sum += f.bytes;
            }
            else
            {
                sum += new File(dir, f.fileName + ".part").length();
            }
        }
        return sum + inFlight;
    }

    private int progressPercent(long extra)
    {
        return (int) Math.min(99, progressBytes(extra) * 100 / TOTAL_BYTES);
    }

    private static boolean isFileDone(File dir, ModelFile f)
    {
        if (VOICES_JSON.equals(f.fileName))
        {
            return voicesPresent(dir);   // voices.json itself is deleted once split
        }
        File file = new File(dir, f.fileName);
        return file.isFile() && file.length() == f.bytes;
    }

    private File internalModelDir()
    {
        return new File(new File(context.getFilesDir(), "kitten_models"), MODEL_DIR_NAME);
    }

    // ---- download + install (downloadExecutor) ------------------------------------------

    private void downloadAndInstall() throws IOException
    {
        File dir = internalModelDir();
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            throw new IOException("cannot create " + dir);
        }
        if (dir.getUsableSpace() + progressBytes(0) < REQUIRED_FREE_BYTES)
        {
            throw new ResumableDownload.FatalDownloadException("not enough free storage (need ~2.6 GB)");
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
            if (!isDownloadedUnsplit(dir, f))
            {
                // Everything else's bytes are constant while this one streams.
                final long others = progressBytes(0) - partial.length();
                final AtomicLong last = new AtomicLong(-1);
                ResumableDownload.fetch(client, f.url, partial, f.bytes, done -> {
                    int percent = (int) Math.min(99, (others + done) * 100 / TOTAL_BYTES);
                    if (last.getAndSet(percent) != percent)
                    {
                        state.postValue(new State(Status.DOWNLOADING, percent, null));
                    }
                });
                ResumableDownload.verifySha256(partial, f.sha256);
                if (target.exists() && !target.delete() || !partial.renameTo(target))
                {
                    throw new ResumableDownload.FatalDownloadException("could not move " + f.fileName + " into place");
                }
            }
            else
            {
                ResumableDownload.verifySha256(target, f.sha256);   // deletes on mismatch
            }
            if (VOICES_JSON.equals(f.fileName))
            {
                state.postValue(new State(Status.INSTALLING, 99, null));
                splitVoices(dir, target);
            }
        }
        copyNotice(dir);
        if (!isComplete(dir))
        {
            throw new IOException("model files are incomplete after download");
        }
    }

    /** Splits into {@code voices.tmp/}, renames to {@code voices/} (so a half-split dir never looks complete), drops the source. */
    private static void splitVoices(File dir, File voicesJson) throws IOException
    {
        File tmp = new File(dir, "voices.tmp");
        deleteRecursively(tmp);
        File voices = new File(dir, VOICES_DIR);
        deleteRecursively(voices);
        if (KittenVoiceSplitter.split(voicesJson, tmp) == 0)
        {
            deleteRecursively(tmp);
            throw new ResumableDownload.FatalDownloadException("voices file contained no voices");
        }
        if (!tmp.renameTo(voices))
        {
            throw new ResumableDownload.FatalDownloadException("could not move voices into place");
        }
        //noinspection ResultOfMethodCallIgnored
        voicesJson.delete();
    }

    /** voices.json fully downloaded (exact size) but not yet split: resume at verify + split. */
    static boolean isDownloadedUnsplit(File dir, ModelFile f)
    {
        if (!VOICES_JSON.equals(f.fileName))
        {
            return false;
        }
        File file = new File(dir, f.fileName);
        return file.isFile() && file.length() == f.bytes && !voicesPresent(dir);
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

    private static boolean voicesPresent(@Nullable File dir)
    {
        if (dir == null)
        {
            return false;
        }
        String[] names = new File(dir, VOICES_DIR).list();
        return names != null && names.length > 0;
    }

    /** Complete = {@link KittenEngine#looksLikeModelDir} plus at least one split voice file. */
    static boolean isComplete(@Nullable File dir)
    {
        return dir != null && dir.isDirectory() && KittenEngine.looksLikeModelDir(dir) && voicesPresent(dir);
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
